import { test } from 'node:test'
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { join, delimiter } from 'node:path'
import { readdir } from 'node:fs/promises'
import { randomUUID } from 'node:crypto'
import { BridgeClient, readSession, active } from '../bridge-client.mjs'
import { createRunner, runService, composeBrief } from '../pi-runner.mjs'
import { publish, readJson } from '../files.mjs'
import { openDocuments } from '../documents.mjs'
import { temp, work, root, fixture, until, replay } from './fixtures.mjs'

test('mock CLI, one wake only, no host key, requires_setup waits, per-turn tool limit', async () => {
  const { world, dir } = await fixture()
  const secret = randomUUID()
  async function cli() {
    const child = spawn(process.execPath, [join(root, 'agent', 'main.mjs'), '--world', world, '--mode', 'mock', '--once',
      '--provider', 'opencode-go', '--model', 'deepseekv4.1-flash'], {
      windowsHide: true, env: { ...process.env, MW_API_KEY: secret }, cwd: work })
    let log = ''
    for (const s of [child.stdout, child.stderr]) s.on('data', chunk => { log += chunk })
    assert.equal((await once(child, 'exit'))[0], 0)
    assert(!log.includes(secret))
    return log
  }
  const { respond } = await import('./fixtures.mjs')
  const run = cli()
  assert.equal((await respond(dir)).op, 'balance')
  assert.equal((await respond(dir)).op, 'catalog')
  await run
  const rows = (await replay(dir)).trim().split('\n').map(JSON.parse)
  assert.deepEqual(rows.map(r => r.op), ['balance', 'catalog', 'doc_list'])
  assert(rows.every(r => r.ok))
  assert(!(await replay(dir)).includes(secret))
  await cli()
  assert.deepEqual(await readdir(join(dir, 'inbox')), [])
  await fixture(world, { session_epoch: 'setup', requires_setup: true })
  assert.match(await cli(), /matriarchwill setup/)
  const waiting = await fixture(world, { session_epoch: 'wait', reign_mode: 'waiting_matriarch' })
  assert((await runService({ worldDir: world }, { once: true })).waiting)
  assert.deepEqual(await readdir(join(waiting.dir, 'inbox')), [])
  const next = await fixture(world, { session_epoch: 'next' })
  const runner = await createRunner(next.bridge, { mode: 'mock', limits: { maxToolCallsPerTurn: 1 },
    mockTurns: [[{ op: 'doc_list' }, { op: 'balance' }]] })
  assert.equal((await runner.prompt(next.wake)).stopped, 'tool_limit')
  assert.deepEqual(await readdir(join(next.dir, 'inbox')), [])
  assert.match(await replay(next.dir), /tool_limit/)
})

const java = process.env.MW_TEST_JAVA
const gson = process.env.MW_TEST_GSON
test('real Java CoreDriver + Pi mock: birth, A/B, schedule, replay, death, inherit', {
  skip: !(java && gson) && 'Set MW_TEST_JAVA and MW_TEST_GSON for the full CoreDriver', timeout: 30000
}, async t => {
  const world = await temp()
  const classpath = [process.env.MW_TEST_CLASSES ?? join(root, 'build-work/lane-i/classes'), gson, root].join(delimiter)
  const child = spawn(java, ['-XX:-UsePerfData', '-ea', '-cp', classpath,
    'dev.matriarchwill.forge.CoreDriver', '--world', world, '--birth-tick', '30', '--death-tick', '300',
    '--rebirth-tick', '335', '--inherit', '--tick-ms', '20', '--ticks', '365'],
    { cwd: work, windowsHide: true, stdio: ['ignore', 'inherit', 'inherit'] })
  const exit = once(child, 'exit')
  t.after(() => { if (child.exitCode === null) child.kill() })
  const find = condition => until(async () => {
    const h = await readSession(world).catch(() => null)
    return h && condition(h) && h
  }, 16000)
  await find(h => h.reign_mode === 'waiting_matriarch')
  const session = await find(active)
  const bridge = new BridgeClient(world, session, { timeoutMs: 3000 })
  const wake = await bridge.snapshot('wake')
  assert.equal(wake.wake, true)
  const secret = randomUUID()
  const cfg = { mode: 'mock', apiKey: secret, mockTurns: [
    [{ op: 'balance' }, { op: 'catalog' },
      { op: 'schedule_wakeup', args: { action: 'set', wake_tick: '165', reason: 'PRIVATE_REASON', hypotheses: [{ text: 'PRIVATE_HYPOTHESIS' }] } },
      { op: 'doc_write', args: { mode: 'create', category: 'skill', title: 'PRIVATE_TITLE', body: 'PRIVATE_BODY',
        section: 'review', evidence_grade: 'sop' } }, { op: 'read_image', args: { image_id: 'img' } }],
    [{ op: 'doc_list' }, { op: 'schedule_wakeup', args: { action: 'read' } }, { op: 'balance' }]
  ] }
  const runner = await createRunner(bridge, cfg)
  const results = () => runner.agent.state.messages.filter(m => m.role === 'toolResult').map(m => m.details)
  assert.equal((await runner.prompt(wake)).stopped, undefined)
  const [balance, catalog, plan, skill, noImage] = results()
  // Real regeneration starts on birth. Two online minds contribute 0.05 each per second.
  assert.equal(balance.public_result.online_minds, 2)
  assert.equal(BigInt(balance.public_result.energy), 2160000n + (BigInt(balance.received_tick) - 29n) * 1800n)
  assert.equal(balance.public_result.cooling_breakdown.mind_bonus_per_sec, 3)
  assert.equal(catalog.public_result.total, 0)
  assert.equal(plan.private_result.hypotheses[0].text, 'PRIVATE_HYPOTHESIS')
  assert.equal(skill.rev, 1)
  // Unknown image IDs stay unavailable even when the renderer is offline. Java owns both decisions.
  assert.equal(noImage.error, 'not_available')
  assert.equal(noImage.charged_e, '0')
  assert.equal(noImage.heat_delta, 0)
  const tool = name => runner.agent.state.tools.find(t => t.name === name)
  const repeated = await tool('balance').execute('mock_0', {})
  assert.equal(repeated.details.replay, true)
  assert.equal((await readdir(join(bridge.dir, 'received'))).length, 4)
  const scheduled = await until(async () => {
    const w = await bridge.snapshot('wake')
    return w.wake_id !== wake.wake_id && w
  })
  assert(scheduled.reasons.includes('scheduled'))
  assert.equal((await runner.prompt(scheduled)).stopped, undefined)
  assert(JSON.stringify(runner.agent.state.messages[0]).includes('PRIVATE_TITLE'))
  assert(!JSON.stringify(runner.agent.state.messages[0]).includes('PRIVATE_BODY'))
  assert.equal(results()[1].private_result.reason, 'PRIVATE_REASON')
  const log = await replay(bridge.dir)
  assert(!log.includes(secret))
  assert.doesNotMatch(log, /PRIVATE_|private_result|image_path_token|images|[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}/i)
  const timeline = log.trim().split('\n').map(JSON.parse)
  assert.equal(timeline.length,8)
  assert(timeline.some(row=>row.op==='doc_list' && row.balance && row.tools.some(x=>x.op==='balance')))
  const {readDeskPanels} = await import('../../dashboard/panels.mjs')
  const merged = readDeskPanels(log)
  assert(merged.tools.some(x=>x.op==='doc_write') && merged.tools.some(x=>x.op==='schedule_wakeup'))
  await find(h => h.reign_mode === 'waiting_matriarch')
  assert.equal((await tool('doc_list').execute('old', {})).details.error, 'not_available')
  const reborn = await find(h => active(h) && h.queen_epoch !== session.queen_epoch)
  const inherited = await openDocuments(new BridgeClient(world, reborn))
  assert.equal((await inherited.listSkillTitles())[0].doc_id, skill.doc_id)
  assert.equal((await exit)[0], 0)
  t.diagnostic('CoreDriver evidence ' + world)
})

test('bounded wake and crash recovery distinguish claim, completed turn and prior dispatch', async () => {
  const {world,wake,dir} = await fixture()
  const cursor = join(dir,'agent-cursor.json')
  const brief = composeBrief({...wake,balance:{...wake.balance,transfers:Array(90).fill('PRIVATE')}},
    Array(32).fill({title:'词'.repeat(1000)}))
  assert(brief.truncated && brief.gap && Buffer.byteLength(JSON.stringify(brief))<=4096)
  assert.equal(brief.balance.transfer_count,90)
  assert(!JSON.stringify(brief).includes('PRIVATE'))
  const cfg = {worldDir:world,mode:'mock',mockTurns:[[{op:'doc_list'}]]}
  const claimed = {claimed_wake_id:wake.wake_id,completed_wake_id:null,wake,requests:[]}
  await publish(cursor,claimed)
  const stopped = await runService({...cfg,limits:{maxToolCallsPerTurn:0}},{once:true})
  assert.equal(stopped.stopped,'tool_limit')
  assert.equal((await readJson(cursor)).completed_wake_id,null)
  await runService(cfg,{once:true})
  assert.equal((await readJson(cursor)).completed_wake_id,wake.wake_id)
  assert((await runService(cfg,{once:true})).waiting)
  await publish(cursor,{...claimed,requests:['r123']})
  await publish(join(dir,'received','r123.json'),{op:'order_force'})
  assert.equal((await runService(cfg,{once:true})).stopped,'pending_review')
  assert.equal((await readJson(cursor)).completed_wake_id,null)
})

test('real Pi replay includes only projected desk fields and local event, preserves prior panels on a stop', async () => {
  const {bridge,dir,wake,session} = await fixture()
  await publish(join(dir,'desk.json'),{...session,panels:{
    forces:[{team_ref:'team1',snapshot_id:'s2'}],
    orders:[{order_id:'order1',order_type:'bombard_point',state:'applied',rounds_fired:3}],
    tools:[{op:'balance',tick:'12',ok:true}],private_result:{body:'PRIVATE'}}})
  const runner = await createRunner(bridge,{mode:'mock',mockTurns:[[
    {op:'math_sandbox',args:{action:'save',name:'SECRET',expression:'123456+1'}},{op:'doc_list'}]]})
  assert.equal((await runner.prompt(wake)).stopped,undefined)
  const raw = await replay(dir)
  assert.doesNotMatch(raw,/PRIVATE|SECRET|123456|queen_epoch|session_epoch|body|expression|world_key/)
  const {readDeskPanels,describe} = await import('../../dashboard/panels.mjs')
  const panel = readDeskPanels(raw+JSON.stringify({event:'hour_limit',tick:session.tick}))
  assert.deepEqual(panel.tools.map(t=>t.op).filter(Boolean),['balance','math_sandbox','doc_list'])
  assert.equal(panel.forces[0].snapshot_id,'s2')
  assert.match(describe(panel).flat().join(' '),/阶段 applied.*已发轮次 3/)
  await publish(join(dir,'desk.json'),{...session,panels:{orders:[{order_type:'bombard_point',rounds_fired:4}]}})
  await runner.sampleProgress()
  assert.equal(readDeskPanels(await replay(dir)).orders[0].rounds_fired,4)
})

test('loopback desktop combines desk and redacted local replay in tick order', async t => {
  const {createServer} = await import('node:net')
  const {world,dir,session} = await fixture()
  const probe = createServer().listen(0,'127.0.0.1')
  await once(probe,'listening')
  const {port} = probe.address()
  probe.close()
  await once(probe,'close')
  const hidden = randomUUID()
  await publish(join(dir,'desk.json'),{...session,panels:{
    orders:[{order_type:'bombard_point',rounds_fired:4,order_id:'order3'}],
    tools:[{op:'balance',tick:'7',stage:'accepted'}],uuid:hidden}})
  const {writeFile} = await import('node:fs/promises')
  await writeFile(join(dir,'replay.jsonl'), JSON.stringify({tick:'6',op:'doc_read',stage:'accepted',body:hidden})+'\n')
  const child = spawn(process.execPath,[join(root,'scripts','desktop.mjs'),'--world',world,'--port',String(port)],
    {cwd:work,windowsHide:true,stdio:['ignore','pipe','inherit']})
  t.after(()=>{if(child.exitCode===null)child.kill()})
  await once(child.stdout,'data',{signal:AbortSignal.timeout(5000)})
  const response = await fetch('http://127.0.0.1:'+port+'/public')
  assert.equal(response.status,200)
  const data = await response.json()
  assert.deepEqual(data.tools.map(t=>t.op),['doc_read','balance'])
  assert.equal(data.current.orders[0].rounds_fired,4)
  assert.equal(data.history.length,1)
  assert(!JSON.stringify(data).includes(hidden))
})
