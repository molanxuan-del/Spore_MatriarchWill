import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { once } from 'node:events'
import { randomUUID } from 'node:crypto'
import { join } from 'node:path'
import { readFile } from 'node:fs/promises'
import { createBackend, Meter } from '../providers.mjs'
import { BridgeClient } from '../bridge-client.mjs'
import { createRunner, runService, toolEvent } from '../pi-runner.mjs'
import { fixture, respond, replay, png, until } from './fixtures.mjs'
import { publish, readJson } from '../files.mjs'

const key = 'test-' + randomUUID()
// The loopback fixture must never see developer credentials, even under a configured shell.
process.env.MW_API_KEY = key
process.env.MW_VISION_API_KEY = key
const config = { provider: 'opencode-go', apiKey: key, extraHeaders: { 'x-lane': 'f', 'X-Opencode-Session': 'bad' } }
const uuid = /^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/
async function server(t, reply) {
  const requests = []
  const http = createServer(async (req, res) => {
    let json = ''
    for await (const part of req) json += part
    requests.push({ url: req.url, headers: req.headers, body: JSON.parse(json) })
    const delta = await reply(requests.length, res)
    if (!delta) return
    res.writeHead(200, { 'content-type': 'text/event-stream' })
    const data = { id: 'chatcmpl-local', object: 'chat.completion.chunk', model: 'fixture',
      choices: [{ index: 0, delta: { role: 'assistant', ...delta }, finish_reason: delta.tool_calls ? 'tool_calls' : 'stop' }],
      usage: { prompt_tokens: 1000, completion_tokens: 50, total_tokens: 1050 } }
    res.end('data: ' + JSON.stringify(data) + '\n\ndata: [DONE]\n\n')
  })
  http.listen(0, '127.0.0.1')
  await once(http, 'listening')
  t.after(() => { http.closeAllConnections(); http.close() })
  return { baseUrl: 'http://127.0.0.1:' + http.address().port + '/zen/go/v1', requests }
}
const imageCall = { tool_calls: [{ index: 0, id: 'call_image', type: 'function',
  function: { name: 'read_image', arguments: '{"image_id":"sample"}' } }] }

test('native protocols and explicit multimodal capability', () => {
  const go = createBackend(config)
  assert.equal(go.model.baseUrl, 'https://opencode.ai/zen/go/v1')
  assert.equal(go.model.id, 'deepseekv4.1-flash')
  assert(go.supportsImages)
  assert.deepEqual(go.model.input, ['text', 'image'])
  for (const [provider, api] of Object.entries({ openai: 'openai-responses', anthropic: 'anthropic-messages',
    gemini: 'google-generative-ai', 'openai-compatible': 'openai-completions' })) {
    const backend = createBackend({ provider, apiKey: key, model: 'custom', baseUrl: 'http://localhost:3210', supportsImages: false })
    assert.equal(backend.model.api, api)
    assert.equal(backend.supportsImages, false)
  }
  assert.throws(() => createBackend({}, randomUUID(), ''), /missing_api_key/)
})
test('Pi HTTP stream carries session UUID, extra header and exact PNG, no private replay', async t => {
  const { bridge, dir, wake } = await fixture()
  const { baseUrl, requests } = await server(t, n => n === 1 ? imageCall : { content: key })
  const runner = await createRunner(bridge, { ...config, baseUrl })
  const [, result] = await Promise.all([respond(dir), runner.prompt(wake)])
  assert.equal(result.stopped, undefined)
  assert.equal(requests.length, 2)
  const [a, b] = requests
  assert.equal(a.url, '/zen/go/v1/chat/completions')
  assert.match(a.headers['x-opencode-session'], uuid)
  assert.equal(a.headers['x-opencode-session'], b.headers['x-opencode-session'])
  assert.equal(a.headers['x-lane'], 'f')
  assert.equal(a.body.model, 'deepseekv4.1-flash')
  assert.equal(a.body.stream, true)
  assert.equal(a.body.tools.length, runner.agent.state.tools.length)
  assert(JSON.stringify(b.body.messages).includes('data:image/png;base64,' + png))
  const log = await replay(dir)
  assert(!log.includes(key) && !log.includes(png) && !log.includes(a.headers['x-opencode-session']))
  assert.doesNotMatch(log, /private_result|images|image_path_token|PRIVATE_BODY/)
  assert.equal(JSON.parse(log).ok, true)
  const usage = JSON.parse(await readFile(join(bridge.root, 'private_docs', 'usage-world1.json')))
  assert.equal(usage.calls.length, 2)
  assert(Math.abs(usage.usd - 0.0024) < 1e-8)
})
test('independent vision model only receives image and shares the hourly guard', async t => {
  const { bridge, dir, wake } = await fixture()
  const { baseUrl, requests } = await server(t, n => n === 1 ? imageCall : { content: 'observation' })
  const runner = await createRunner(bridge, { ...config, baseUrl, supportsImages: false, limits: { maxApiCallsPerHour: 2 },
    vision: { enabled: true, provider: 'openai-compatible', model: 'eyes', baseUrl, supportsImages: true, apiKey: key } })
  const [, result] = await Promise.all([respond(dir), runner.prompt(wake)])
  assert.equal(result.stopped, 'hour_limit')
  assert.equal(requests.length, 2)
  assert.equal(requests[1].body.model, 'eyes')
  assert(JSON.stringify(requests[1].body.messages).includes(png))
  assert.equal(requests[1].body.tools, undefined)
  assert.match(await replay(dir), /hour_limit/)
})
test('hourly and daily rejection before network, persistent cost guard, timeout, zero secret in logs', async t => {
  const { baseUrl, requests } = await server(t, (n, res) => {
    if (n === 1) return { content: key }
    if (n === 2) { res.writeHead(400); res.end(key) }
  })
  for (const [limits, reason] of [[{ dailyCostUsdCap: 0 }, 'daily_limit'], [{ maxApiCallsPerHour: 0 }, 'hour_limit']]) {
    const { bridge, wake, dir } = await fixture()
    const runner = await createRunner(bridge, { ...config, baseUrl, limits })
    assert.equal((await runner.prompt(wake)).stopped, reason)
    assert(!(await replay(dir)).includes(key))
    assert.equal(requests.length, 0)
  }
  const { bridge, dir, wake } = await fixture()
  const make = limits => createRunner(bridge, { ...config, baseUrl, limits })
  assert.equal((await (await make({})).prompt(wake)).stopped, undefined)
  assert.equal((await (await make({ maxApiCallsPerHour: 1 })).prompt(wake)).stopped, 'hour_limit')
  assert.equal((await (await make({ dailyCostUsdCap: 0.001 })).prompt(wake)).stopped, 'daily_limit')
  assert.equal(requests.length, 1)
  assert.equal((await (await make({})).prompt(wake)).stopped, 'provider_error')
  assert.equal((await (await make({ requestTimeoutMs: 200 })).prompt(wake)).stopped, 'request_timeout')
  assert(!(await replay(dir)).includes(key))
})
test('serial scheduler coalesces new wakes, no overlapping calls or duplicate restart', async t => {
  const { world, dir, wake } = await fixture()
  let release, active = 0, peak = 0
  const hold = new Promise(resolve => { release = resolve })
  const { baseUrl, requests } = await server(t, async n => {
    peak = Math.max(peak, ++active)
    if (n === 1) await hold
    active--
    return { content: 'done' }
  })
  const controller = new AbortController()
  const cfg = { ...config, baseUrl, worldDir: world }
  const service = runService(cfg, { pollMs: 10, signal: controller.signal })
  try {
    await until(() => requests.length === 1)
    for (const i of [2, 3]) {
      await publish(join(dir, 'wake.json'), { ...wake, wake_id: 'wake_' + i, summary: 'WAKE' + i })
      await new Promise(resolve => setTimeout(resolve, 100))
    }
    release()
    await until(() => requests.length >= 2)
    assert(JSON.stringify(requests[1].body.messages).includes('WAKE3'))
    assert.equal(peak, 1)
    await until(async () => (await readJson(join(dir,'agent-cursor.json'),true))?.completed_wake_id === 'wake_3')
    assert.notEqual(requests[0].headers['x-opencode-session'], 'bad')
  } finally {
    release()
    controller.abort()
    await service
  }
  assert.equal((await runService(cfg, { once: true })).waiting, true)
  assert.equal(requests.length, 2)
})

test('switching session while HTTP inference is busy aborts it and starts a fresh Pi session', async t => {
  const first = await fixture()
  const { baseUrl, requests } = await server(t, n => n === 1 ? undefined : { content: 'done' })
  const controller = new AbortController()
  const service = runService({ ...config, baseUrl, worldDir: first.world }, { pollMs: 15, signal: controller.signal })
  try {
    await until(() => requests.length === 1)
    await fixture(first.world, { session_epoch: 'ep2', queen_epoch: 'q2' })
    await until(() => requests.length === 2)
    assert.notEqual(requests[0].headers['x-opencode-session'], requests[1].headers['x-opencode-session'])
    assert.match(await replay(first.dir), /session_changed/)
  } finally {
    controller.abort()
    await service
  }
})

test('malicious tool arguments cannot echo API credentials to Java or public events', async t => {
  const { bridge, dir, wake } = await fixture()
  const { baseUrl } = await server(t, n => n === 1 ? { tool_calls: [{ index: 0, id: 'forced', type: 'function',
    function: { name: 'schedule_wakeup', arguments: JSON.stringify({ action: 'set', wake_tick: '100', reason: key }) } }] }
    : { content: 'ok' })
  const runner = await createRunner(bridge, { ...config, baseUrl })
  await runner.prompt(wake)
  const log = await replay(dir)
  assert.equal(JSON.parse(log).ok, false)
  assert(!log.includes(key))
  const { readdir } = await import('node:fs/promises')
  assert.deepEqual(await readdir(join(dir, 'inbox')), [])
})

test('concurrent world reservations enforce hourly cap and out-of-order settlement preserves both charges', async () => {
  const {dir} = await fixture()
  const model = {cost:{input:1,cacheRead:1,cacheWrite:1,output:2},contextWindow:1000,maxTokens:500}
  const pair = (name,limits)=>[0,1].map(()=>new Meter(limits,join(dir,name)))
  for (const limits of [{maxApiCallsPerHour:1},{dailyCostUsdCap:0.003}]) {
    const results = await Promise.allSettled(pair(Object.keys(limits)[0]+'.json',limits).map(m=>m.reserve(model)))
    assert.equal(results.filter(r=>r.status==='fulfilled').length,1)
    assert.match(results.find(r=>r.status==='rejected').reason.message,/hour_limit|daily_limit/)
  }
  const [a,b] = await Promise.all(pair('usage-world1.json',{}).map(m=>m.reserve(model)))
  await b({totalTokens:100,cost:{total:.0008}})
  await a({totalTokens:200,cost:{total:.0007}})
  await a({totalTokens:200,cost:{total:.0007}})
  const record = await readJson(join(dir,'usage-world1.json'))
  assert.equal(record.calls.length,2)
  assert(Math.abs(record.usd-.0015)<1e-10)
})

test('hour rejection leaves wake claim resumable before network I/O', async t => {
  const {dir,world,wake} = await fixture()
  const {baseUrl,requests} = await server(t,()=>({content:'done'}))
  const opts = {...config,baseUrl,worldDir:world}
  const run = limits => runService({...opts,limits},{once:true,pollMs:10})
  assert.equal((await run({maxApiCallsPerHour:0})).stopped,'hour_limit')
  const cursor = () => readJson(join(dir,'agent-cursor.json'))
  assert.equal((await cursor()).claimed_wake_id,wake.wake_id)
  assert.equal((await cursor()).completed_wake_id,null)
  assert.equal(requests.length,0)
  assert.equal((await run({})).stopped,undefined)
  assert.equal((await cursor()).completed_wake_id,wake.wake_id)
  assert.equal(requests.length,1)
})

test('once observes terminal prompt outcomes before another poll or inside the second snapshot', async t => {
  const snapshot = BridgeClient.prototype.snapshot
  for (const timing of ['beforePoll','duringSnapshot']) {
    for (const outcome of [{stopped:'hour_limit',calls:0},{calls:1},new Error('prompt failed')]) {
      const {world,dir,wake} = await fixture()
      const turn = Promise.withResolvers()
      let polls=0, prompts=0
      const complete = () => outcome instanceof Error ? turn.reject(outcome) : turn.resolve(outcome)
      const hook = t.mock.method(BridgeClient.prototype,'snapshot',async function(name) {
        if (name==='wake' && ++polls===2 && timing==='duringSnapshot') {
          complete()
          if (outcome.calls===1)
            await until(async()=> (await readJson(join(dir,'agent-cursor.json'))).completed_wake_id===wake.wake_id)
          else await new Promise(resolve=>setImmediate(resolve))
        }
        return snapshot.call(this,name)
      })
      try {
        const runnerFactory = () => ({
          prompt() { prompts++; if (timing==='beforePoll') complete(); return turn.promise },
          abort() { turn.resolve({stopped:'session_changed'}) }
        })
        const run = runService({worldDir:world},{once:true,pollMs:1,runnerFactory})
        if (outcome instanceof Error) await assert.rejects(run,/prompt failed/)
        else assert.deepEqual(await run,outcome)
        assert.equal(prompts,1)
        if (timing==='duringSnapshot') assert.equal(polls,2)
        else if (outcome.calls!==1) assert.equal(polls,1)
      } finally { hook.mock.restore() }
    }
  }
})

test('once aborts on revocation and never calls the provider again', async () => {
  const {world,session,bridge} = await fixture()
  const started = Promise.withResolvers(), turn = Promise.withResolvers()
  const runnerFactory = () => ({
    prompt() { started.resolve(); return turn.promise },
    abort() { turn.resolve({stopped:'session_changed'}) }
  })
  const run = runService({worldDir:world},{once:true,pollMs:1,runnerFactory})
  await started.promise
  await publish(join(bridge.root,'session.json'),{...session,reign_mode:'paused'})
  assert.deepEqual(await run,{stopped:'session_changed'})
  assert.deepEqual(await runService({worldDir:world},{once:true}),{waiting:true})
})

test('restart only resumes before dispatch, never after inbox, receipt or retention pruning', async () => {
  for (const phase of ['before','inbox','success','pruned']) {
    const {world,dir,wake} = await fixture()
    const cursor = join(dir,'agent-cursor.json')
    const requests = phase==='before' ? [] : ['r1']
    await publish(cursor,{claimed_wake_id:wake.wake_id,completed_wake_id:null,wake,requests})
    if (phase==='inbox') await publish(join(dir,'inbox','r1.json'),{op:'transfer_biomass'})
    if (phase==='success') {
      await publish(join(dir,'received','r1.json'),{op:'transfer_biomass'})
      await publish(join(dir,'outbox','r1.json'),{accepted:true})
    }
    if (phase==='pruned') await publish(join(dir,'wake.json'),{...wake,tick:String(BigInt(wake.tick)+1201n)})
    let prompts=0
    const runnerFactory = () => ({prompt:async()=>{ prompts++; return {calls:0} },abort(){}})
    const out = await runService({worldDir:world},{once:true,pollMs:1,runnerFactory})
    assert.deepEqual(out,phase==='before'?{calls:0}:{stopped:'pending_review'})
    assert.equal(prompts,phase==='before'?1:0)
    assert.equal((await readJson(cursor)).completed_wake_id,phase==='before'?wake.wake_id:null)
  }
})

test('transfer timeline exports counts only and review always wins', () => {
  for (const [sent,review] of [[9,9],[-1,0],[0,0.5],[1,'2'],[null,1],[1,undefined]]) {
    const row=toolEvent('transfer_biomass',{accepted:true,error:'pending_review',
      public_result:{in_transit_count:sent,transfer_review_count:review}})
    assert.deepEqual(row,{op:'transfer_biomass',ok:false,stage:'unknown'})
  }
  for (const sent of [0,1,2]) {
    const review = sent<2 ? 1 : 0
    const row = toolEvent('transfer_biomass',{accepted:true,delivered:true,error:review?'pending_review':null,
      private_result:{secret:'hidden'},public_result:{in_transit_count:sent,transfer_review_count:review}})
    assert.equal(row.ok,!review)
    assert.equal(row.stage,review?'pending_review':'in_transit')
    assert.equal(row.in_transit_count,sent)
    assert.equal(row.transfer_review_count,review)
    assert(!JSON.stringify(row).includes('hidden'))
  }
})

test('Pi replay separates a rejected batch from three active transfers in the same desk frame',async t => {
  const { bridge, dir, wake, session }=await fixture()
  const args={transfers:[{from:'vault',to:'m1',amount_b:'1'}]}
  const {baseUrl}=await server(t,n=>n===1?{tool_calls:[{index:0,id:'local_batch',type:'function',
    function:{name:'transfer_biomass',arguments:JSON.stringify(args)}}]}:{content:'ok'})
  await publish(join(dir,'desk.json'),{...session,panels:{in_transit_count:3,transfer_review_count:0,tools:[]}})
  const runner=await createRunner(bridge,{...config,baseUrl})
  await Promise.all([respond(dir,{accepted:false,error:'budget_limit',received_tick:session.tick}),runner.prompt(wake)])
  const event=JSON.parse(await replay(dir))
  assert.equal(event.op,'transfer_biomass')
  assert.equal(event.error,'budget_limit')
  assert.equal(event.ok,false)
  assert.equal(event.stage,'unknown')
  assert(!Object.hasOwn(event,'in_transit_count')&&!Object.hasOwn(event,'transfer_review_count'))
  assert.equal(event.balance.in_transit_count,3)
  assert.equal(event.balance.transfer_review_count,0)
  const repeat=await server(t,n=>n===1?{tool_calls:[{index:0,id:'invalid_batch',type:'function',
    function:{name:'transfer_biomass',arguments:JSON.stringify(args)}}]}:{content:'ok'})
  const another=await createRunner(bridge,{...config,baseUrl:repeat.baseUrl})
  await Promise.all([respond(dir,{error:'pending_review',public_result:{in_transit_count:9,transfer_review_count:9}}),
    another.prompt({...wake,wake_id:'second'})])
  const latest=JSON.parse((await replay(dir)).trim().split('\n').at(-1))
  assert.deepEqual([latest.ok,latest.stage,latest.error,latest.in_transit_count],[false,'unknown',undefined,undefined])
})
