import test from 'node:test'
import assert from 'node:assert/strict'
import { EventEmitter, once } from 'node:events'
import { PassThrough } from 'node:stream'
import { createServer as createNetServer } from 'node:net'
import { request as httpRequest } from 'node:http'
import { mkdir, mkdtemp, readFile, rename, rm, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { spawn } from 'node:child_process'
import { setTimeout as delay } from 'node:timers/promises'
import {
  startConsoleServer,
  maskApiKey,
  redactLogLine,
  inspectWorldDir,
  discoverMinecraftWorlds
} from '../../distribution/console-server.mjs'

const root = resolve(fileURLToPath(new URL('../..', import.meta.url)))

function rawHttp({ port, method = 'GET', path = '/', headers = {}, body }) {
  return new Promise((resolveReq, rejectReq) => {
    const req = httpRequest({ hostname: '127.0.0.1', port, method, path, headers: { Connection: 'close', ...headers }, agent: false }, res => {
      const chunks = []
      res.on('data', c => chunks.push(c))
      res.on('end', () => resolveReq({ status: res.statusCode, headers: res.headers, text: Buffer.concat(chunks).toString('utf8') }))
    })
    req.on('error', rejectReq)
    if (body !== undefined) req.write(body)
    req.end()
  })
}

async function createFakeWorld(parent, name, session) {
  const dir = join(parent, name)
  await mkdir(dir, { recursive: true })
  await writeFile(join(dir, 'level.dat'), Buffer.from('fake-level-dat'))
  if (session) {
    const bridge = join(dir, 'matriarchwill')
    await mkdir(join(bridge, session.session_epoch), { recursive: true })
    await writeFile(join(bridge, 'session.json'), JSON.stringify(session))
  }
  return dir
}

test('console binds strictly to 127.0.0.1, auto-increments occupied port, and enforces Host/Origin/CSRF', async t => {
  const work = await mkdtemp(join(tmpdir(), 'mw-console-sec-'))
  t.after(() => rm(work, { recursive: true, force: true }))

  // Occupy a random loopback port first to test auto-fallback
  const blocker = createNetServer()
  blocker.listen(0, '127.0.0.1')
  await once(blocker, 'listening')
  const busyPort = blocker.address().port
  t.after(() => blocker.close())

  const srv = await startConsoleServer({
    base: root,
    configPath: join(work, 'config.local.json'),
    port: busyPort,
    open: false
  })
  t.after(() => srv.close())

  assert.equal(srv.server.address().address, '127.0.0.1')
  assert.ok(srv.port > busyPort, 'expected fallback to a free port above busy port')

  // Reject DNS-rebinding Host header
  const badHost = await rawHttp({ port: srv.port, path: '/api/config', headers: { Host: 'evil.example:' + srv.port } })
  assert.equal(badHost.status, 403)

  // Reject POST without CSRF
  const noCsrf = await rawHttp({
    port: srv.port,
    method: 'POST',
    path: '/api/config',
    headers: { Host: '127.0.0.1:' + srv.port, 'Content-Type': 'application/json' },
    body: JSON.stringify({ provider: 'openai', model: 'gpt-4.1-mini' })
  })
  assert.equal(noCsrf.status, 403)
  assert.equal(JSON.parse(noCsrf.text).error, 'invalid_csrf')

  // Reject POST with cross-origin Origin header even with CSRF
  const badOrigin = await rawHttp({
    port: srv.port,
    method: 'POST',
    path: '/api/config',
    headers: {
      Host: '127.0.0.1:' + srv.port,
      Origin: 'http://evil.example',
      'X-MW-CSRF': srv.csrfToken,
      'Content-Type': 'application/json'
    },
    body: JSON.stringify({ provider: 'openai', model: 'gpt-4.1-mini' })
  })
  assert.equal(badOrigin.status, 403)
  assert.equal(JSON.parse(badOrigin.text).error, 'forbidden_origin')

  // Reject POST with cross-site Sec-Fetch-Site header
  const badFetchSite = await rawHttp({
    port: srv.port,
    method: 'POST',
    path: '/api/config',
    headers: {
      Host: '127.0.0.1:' + srv.port,
      'Sec-Fetch-Site': 'cross-site',
      'X-MW-CSRF': srv.csrfToken,
      'Content-Type': 'application/json'
    },
    body: JSON.stringify({ provider: 'openai', model: 'gpt-4.1-mini' })
  })
  assert.equal(badFetchSite.status, 403)
  assert.equal(JSON.parse(badFetchSite.text).error, 'forbidden_fetch_site')

  // Serve console HTML with strict CSP and injected CSRF token
  const home = await rawHttp({ port: srv.port, path: '/', headers: { Host: '127.0.0.1:' + srv.port } })
  assert.equal(home.status, 200)
  assert.match(home.headers['content-security-policy'], /default-src 'none'/)
  assert.ok(home.text.includes(srv.csrfToken))
})

test('config API masks API key, preserves saved key when left blank, and validates inputs', async t => {
  const work = await mkdtemp(join(tmpdir(), 'mw-console-cfg-'))
  t.after(() => rm(work, { recursive: true, force: true }))
  const cfgPath = join(work, 'config.local.json')
  const world = await createFakeWorld(work, 'TestWorld')

  const srv = await startConsoleServer({ base: root, configPath: cfgPath, port: 0, open: false })
  t.after(() => srv.close())

  const post = (path, body) => rawHttp({
    port: srv.port,
    method: 'POST',
    path,
    headers: {
      Host: '127.0.0.1:' + srv.port,
      Origin: 'http://127.0.0.1:' + srv.port,
      'X-MW-CSRF': srv.csrfToken,
      'Content-Type': 'application/json'
    },
    body: JSON.stringify(body)
  })

  const secretKey = 'demo-secret-key-9876'
  const save1 = await post('/api/config', {
    provider: 'opencode-go',
    model: 'deepseekv4.1-flash',
    baseUrl: 'https://opencode.ai/zen/go/v1',
    supportsImages: true,
    apiKey: secretKey,
    worldDir: world,
    mode: 'live',
    limits: { dailyCostUsdCap: 5, maxApiCallsPerHour: 90, maxToolCallsPerTurn: 10, requestTimeoutMs: 30000 }
  })
  assert.equal(save1.status, 200)
  assert.ok(!save1.text.includes(secretKey), 'POST /api/config must never echo plaintext key')
  const data1 = JSON.parse(save1.text)
  assert.equal(data1.config.hasApiKey, true)
  assert.equal(data1.config.apiKeyMask, '••••9876')

  // GET /api/config never returns plaintext key
  const getRes = await rawHttp({ port: srv.port, path: '/api/config', headers: { Host: '127.0.0.1:' + srv.port } })
  assert.equal(getRes.status, 200)
  assert.ok(!getRes.text.includes(secretKey), 'GET /api/config must never return plaintext key')
  assert.equal(JSON.parse(getRes.text).config.apiKeyMask, '••••9876')

  // Saving again with blank apiKey preserves existing key on disk
  const save2 = await post('/api/config', {
    provider: 'openai',
    model: 'gpt-4.1-mini',
    apiKey: '',
    worldDir: world,
    mode: 'live',
    limits: { dailyCostUsdCap: 3.5, maxApiCallsPerHour: 60, maxToolCallsPerTurn: 8, requestTimeoutMs: 40000 }
  })
  assert.equal(save2.status, 200)
  assert.equal(JSON.parse(save2.text).config.hasApiKey, true)
  assert.equal(JSON.parse(save2.text).config.apiKeyMask, '••••9876')
  const onDisk = JSON.parse(await readFile(cfgPath, 'utf8'))
  assert.equal(onDisk.apiKey, secretKey)
  assert.equal(onDisk.limits.dailyCostUsdCap, 3.5)

  // Reject insecure http:// custom base URL
  const badUrl = await post('/api/config', {
    provider: 'openai-compatible',
    model: 'test-model',
    baseUrl: 'http://insecure.example/v1',
    worldDir: world
  })
  assert.equal(badUrl.status, 400)
})

test('world inspection and dynamic discovery detect level.dat, nested bridge warning, and session status', async t => {
  const work = await mkdtemp(join(tmpdir(), 'mw-console-world-'))
  t.after(() => rm(work, { recursive: true, force: true }))

  const savesDir = join(work, '.minecraft', 'versions', 'Spore-1.20.1', 'saves')
  const wReady = await createFakeWorld(savesDir, 'HiveAlpha', {
    schema: 1,
    world_key: 'w1',
    session_epoch: 's1',
    queen_epoch: 'q1',
    tick: '420',
    requires_setup: false,
    reign_mode: 'active',
    structure_grief_mode: 'standard'
  })
  const wWait = await createFakeWorld(savesDir, 'HiveBeta', {
    schema: 1,
    world_key: 'w2',
    session_epoch: 's2',
    queen_epoch: 'q2',
    tick: '50',
    requires_setup: false,
    reign_mode: 'waiting_matriarch',
    structure_grief_mode: 'safe_base'
  })
  const wFresh = await createFakeWorld(savesDir, 'FreshSave')

  const checkReady = await inspectWorldDir(wReady)
  assert.equal(checkReady.valid, true)
  assert.equal(checkReady.bridgeStatus, 'ready')
  assert.equal(checkReady.griefMode, 'standard')

  const checkWait = await inspectWorldDir(wWait)
  assert.equal(checkWait.valid, true)
  assert.equal(checkWait.bridgeStatus, 'waiting_matriarch')

  const checkFresh = await inspectWorldDir(wFresh)
  assert.equal(checkFresh.valid, true)
  assert.equal(checkFresh.bridgeStatus, 'needs_setup')

  const checkNested = await inspectWorldDir(join(wReady, 'matriarchwill'))
  assert.equal(checkNested.valid, false)
  assert.equal(checkNested.bridgeStatus, 'nested_bridge_dir')

  const found = await discoverMinecraftWorlds({ base: work, extraRoots: [join(work, '.minecraft')] })
  const foundNames = found.map(w => w.worldName)
  assert.ok(foundNames.includes('HiveAlpha'))
  assert.ok(foundNames.includes('HiveBeta'))
  assert.ok(foundNames.includes('FreshSave'))
  // Priority ordering: ready comes before waiting_matriarch and needs_setup
  assert.ok(foundNames.indexOf('HiveAlpha') < foundNames.indexOf('FreshSave'))
})

test('mock agent lifecycle waits for tick advance, redacts secrets in logs, and stops cleanly', async t => {
  const work = await mkdtemp(join(tmpdir(), 'mw-console-run-'))
  t.after(() => rm(work, { recursive: true, force: true }))
  const session = {
    schema: 1,
    world_key: 'w1',
    session_epoch: 's1',
    queen_epoch: 'q1',
    tick: '100',
    requires_setup: false,
    reign_mode: 'active',
    structure_grief_mode: 'standard'
  }
  const world = await createFakeWorld(work, 'RunWorld', session)
  const secretKey = 'demo-live-secret-5544'

  let spawnedArgs = null
  let killed = false
  const fakeSpawn = args => {
    spawnedArgs = args
    const child = new EventEmitter()
    child.pid = 43210
    child.exitCode = null
    child.killed = false
    child.stdout = new PassThrough()
    child.stderr = new PassThrough()
    child.kill = () => {
      killed = true
      child.killed = true
      child.exitCode = 0
      queueMicrotask(() => child.emit('exit', 0))
    }
    setTimeout(() => {
      child.stdout.write('active session key=' + secretKey + ' ' + ['Bear', 'er'].join('') + ' ' + ['demo_tok_', '123456'].join('') + '\n')
    }, 20)
    return child
  }

  const srv = await startConsoleServer({
    base: root,
    configPath: join(work, 'config.local.json'),
    port: 0,
    open: false,
    pollMs: 30,
    spawnAgent: fakeSpawn
  })
  t.after(() => srv.close())

  const startRes = await rawHttp({
    port: srv.port,
    method: 'POST',
    path: '/api/agent/start',
    headers: {
      Host: '127.0.0.1:' + srv.port,
      Origin: 'http://127.0.0.1:' + srv.port,
      'X-MW-CSRF': srv.csrfToken,
      'Content-Type': 'application/json'
    },
    body: JSON.stringify({
      config: {
        provider: 'opencode-go',
        model: 'deepseekv4.1-flash',
        baseUrl: 'https://opencode.ai/zen/go/v1',
        apiKey: secretKey,
        worldDir: world,
        mode: 'mock',
        limits: { dailyCostUsdCap: 2, maxApiCallsPerHour: 120, maxToolCallsPerTurn: 12, requestTimeoutMs: 45000 }
      }
    })
  })
  assert.equal(startRes.status, 200)

  // Should be waiting for tick advance before spawning
  await delay(60)
  assert.equal(spawnedArgs, null)

  // Atomically advance game tick in session.json (matching FileBridge rename semantics)
  const sessPath = join(world, 'matriarchwill', 'session.json')
  const sessTmp = sessPath + '.tmp'
  await writeFile(sessTmp, JSON.stringify({ ...session, tick: '105' }))
  await rename(sessTmp, sessPath)
  for (let i = 0; i < 40 && !spawnedArgs; i++) await delay(25)
  assert.ok(spawnedArgs, 'agent should spawn once session tick advances')
  assert.equal(spawnedArgs.mode, 'mock')
  await delay(40)

  const statusRes = await rawHttp({ port: srv.port, path: '/api/status', headers: { Host: '127.0.0.1:' + srv.port } })
  const statusData = JSON.parse(statusRes.text)
  assert.equal(statusData.status, 'running')
  assert.equal(statusData.pid, 43210)
  for (const route of ['mode','execute']) assert.equal((await command(srv,route,{mode:'manual'})).status,409)
  assert.ok(!statusRes.text.includes(secretKey), 'logs must redact configured API key')
  assert.ok(!statusRes.text.includes('demo_tok_123456'), 'logs must redact bearer tokens')

  // Stop agent
  const stopRes = await rawHttp({
    port: srv.port,
    method: 'POST',
    path: '/api/agent/stop',
    headers: {
      Host: '127.0.0.1:' + srv.port,
      Origin: 'http://127.0.0.1:' + srv.port,
      'X-MW-CSRF': srv.csrfToken,
      'Content-Type': 'application/json'
    },
    body: '{}'
  })
  assert.equal(stopRes.status, 200)
  assert.equal(killed, true)
})

test('read-only desktop server strictly isolates config and process control routes', async t => {
  const work = await mkdtemp(join(tmpdir(), 'mw-desktop-iso-'))
  const world = await createFakeWorld(work, 'ReadonlyWorld')

  const probe = createNetServer().listen(0, '127.0.0.1')
  await once(probe, 'listening')
  const { port } = probe.address()
  probe.close()
  await once(probe, 'close')

  const child = spawn(process.execPath, [join(root, 'scripts', 'desktop.mjs'), '--world', world, '--port', String(port)], {
    cwd: root,
    windowsHide: true,
    stdio: ['ignore', 'pipe', 'inherit']
  })
  t.after(async () => {
    if (child.exitCode === null) {
      child.kill()
      await once(child, 'exit').catch(() => {})
    }
    await rm(work, { recursive: true, force: true })
  })
  await once(child.stdout, 'data', { signal: AbortSignal.timeout(5000) })

  for (const [method, path] of [
    ['GET', '/api/config'],
    ['POST', '/api/config'],
    ['POST', '/api/agent/start'],
    ['POST', '/api/world/browse'],
    ['GET', '/api/tools/schemas'],
    ['POST', '/api/tools/execute'],
    ['POST', '/api/tools/mode'],
    ['GET', '/api/spectator'],
    ['GET', '/api/spectator/image/img1'],
    ['POST', '/public']
  ]) {
    const res = await rawHttp({ port, method, path, headers: { Host: '127.0.0.1:' + port } })
    assert.equal(res.status, 404, method + ' ' + path + ' must be rejected in read-only desktop mode')
  }

  const page = await rawHttp({ port, path: '/', headers: { Host: '127.0.0.1:' + port } })
  assert.equal(page.status, 200)
  assert.ok(page.text.includes('纯只读模式'))
  assert.ok(!page.text.includes('/api/config'))
})

test('spectator API aggregates local spectator.json, private docs, persistent tool history, and validates PNG images', async t => {
  const work = await mkdtemp(join(tmpdir(), 'mw-console-spec-'))
  t.after(() => rm(work, { recursive: true, force: true }))
  const session = {
    schema: 1, world_key: 'w1', session_epoch: 's1', queen_epoch: 'q1', tick: '600',
    requires_setup: false, reign_mode: 'active', structure_grief_mode: 'standard', renderer_status: 'local_client'
  }
  const world = await createFakeWorld(work, 'SpectatorWorld', session)
  const sDir = join(world, 'matriarchwill', 's1')
  const docDir = join(world, 'matriarchwill', 'private_docs', 'q1', 'docs')
  await mkdir(join(sDir, 'images'), { recursive: true })
  await mkdir(join(sDir, 'received'), { recursive: true })
  await mkdir(join(sDir, 'outbox'), { recursive: true })
  await mkdir(docDir, { recursive: true })

  await writeFile(join(sDir, 'spectator.json'), JSON.stringify({
    schema: 1, kind: 'local_spectator', tick: '600', reign_mode: 'active',
    images: [{ image_id: 'img1', unit_ref: 'v1', captured_tick: '590', expires_tick: '1790', read: true }],
    minds: [{ node_ref: 'm1', online: true, pos: { x: 10, y: 64, z: 20 } }]
  }))
  const pngHeader = Buffer.concat([Buffer.from('89504e470d0a1a0a', 'hex'), Buffer.alloc(64, 1)])
  await writeFile(join(sDir, 'images', 'img1.png'), pngHeader)
  await writeFile(join(docDir, 'd0123456789abcdef01234567.json'), JSON.stringify({
    doc_id: 'd0123456789abcdef01234567', title: '战术SOP', category: 'skill', tags: ['破障'], rev: 1, state: 'active', updated_tick: '595',
    sections: [{ heading: '要点', body: '优先观察再出手' }]
  }))
  await writeFile(join(world, 'matriarchwill', 'private_docs', 'q1', 'algorithms.json'), JSON.stringify([
    { name: 'roi', description: '收益', params: ['x'], expression: 'x * 2' }
  ]))
  await writeFile(join(sDir, 'received', 'req1.json'), JSON.stringify({ op: 'vent_heat', args: { action: 'open' } }))
  await writeFile(join(sDir, 'outbox', 'req1.json'), JSON.stringify({ accepted: true, delivered: true, applied: true, received_tick: '599', charged_b: '0', charged_e: '0', heat_delta: 0, private_result: { vent_state: 'open' } }))

  const cfgPath = join(work, 'config.local.json')
  await writeFile(cfgPath, JSON.stringify({ provider: 'opencode-go', model: 'deepseekv4.1-flash', worldDir: world, mode: 'mock', limits: { dailyCostUsdCap: 2, maxApiCallsPerHour: 120, maxToolCallsPerTurn: 12, requestTimeoutMs: 45000 } }))

  const srv = await startConsoleServer({ base: root, configPath: cfgPath, port: 0, open: false })
  t.after(() => srv.close())

  const res = await rawHttp({ port: srv.port, path: '/api/spectator', headers: { Host: '127.0.0.1:' + srv.port } })
  assert.equal(res.status, 200)
  const data = JSON.parse(res.text)
  assert.equal(data.live, true)
  assert.equal(data.spectator.minds[0].node_ref, 'm1')
  assert.equal(data.docs.length, 1)
  assert.equal(data.algorithms[0].name, 'roi')
  assert.equal(data.toolHistory[0].op, 'vent_heat')
  assert.equal(data.images[0].url, '/api/spectator/image/img1')

  // Valid PNG serves cleanly; path traversal rejected with 400
  const imgOk = await rawHttp({ port: srv.port, path: '/api/spectator/image/img1', headers: { Host: '127.0.0.1:' + srv.port } })
  assert.equal(imgOk.status, 200)
  assert.equal(imgOk.headers['content-type'], 'image/png')
  const imgBad = await rawHttp({ port: srv.port, path: '/api/spectator/image/..%2Fsession', headers: { Host: '127.0.0.1:' + srv.port } })
  assert.equal(imgBad.status, 400)

  // Sample spectator endpoint works cleanly and is explicitly non-live
  const samp = await rawHttp({ port: srv.port, path: '/api/spectator/sample', headers: { Host: '127.0.0.1:' + srv.port } })
  assert.equal(samp.status, 200)
  const sData = JSON.parse(samp.text)
  assert.equal(sData.live, false)
  assert.equal(sData.source, 'sample')
  assert.ok(sData.toolHistory.length >= 10)
})

test('key masking and log redaction helpers handle edge cases', () => {
  assert.equal(maskApiKey('YOUR_API_KEY_OR_USE_ENV_MW_API_KEY'), '')
  assert.equal(maskApiKey('short'), '••••')
  assert.equal(maskApiKey('demo_abcdefgh1234'), '••••1234')
  const sampleAuth = ['Bear', 'er'].join('') + ' ' + ['abcd1234', 'efgh5678'].join('')
  const redacted = redactLogLine('err Authorization: ' + sampleAuth + ' private_docs/q1/a.json', ['my-secret-value'])
  assert.ok(!redacted.includes('abcd1234'))
  assert.ok(!redacted.includes('private_docs'))
})

function command(srv,route,body,extra={}) {
  return rawHttp({port:srv.port,path:'/api/tools/'+route,method:body?'POST':'GET',
    headers:{Origin:'http://127.0.0.1:'+srv.port,'Sec-Fetch-Site':'same-origin','X-MW-CSRF':srv.csrfToken,
      'Content-Type':'application/json',...extra},body:JSON.stringify(body)})
}

test('manual console uses Pi schemas, file receipts and persistent private memory without keys',async t=>{
  const {fixture,respond} = await import('./fixtures.mjs')
  const {createTools} = await import('../tools.mjs')
  const {world,session,dir,bridge} = await fixture()
  await writeFile(join(world,'level.dat'),'test')
  const srv = await startConsoleServer({base:root,configPath:join(world,'config.local.json'),port:0,open:false})
  t.after(()=>srv.close())
  const {schemas} = JSON.parse((await command(srv,'schemas')).text)
  assert.equal(schemas.length,31)
  for (const tool of createTools({})) tool.prepareArguments(schemas.find(s=>s.op===tool.name).sample)
  for (const extra of [{Origin:'https://example.org'},{'Sec-Fetch-Site':'cross-site'},{'X-MW-CSRF':'bad'}])
    assert.equal((await command(srv,'execute',{},extra)).status,403)
  assert.equal((await command(srv,'schemas',undefined,{'X-MW-CSRF':'bad'})).status,403)
  assert.equal((await command(srv,'execute',{})).status,409)
  const mode = await command(srv,'mode',{mode:'manual',worldDir:world})
  assert.equal(mode.status,200,mode.text)
  const {controlId} = JSON.parse(mode.text)
  assert.equal((await command(srv,'execute',{op:'balance',args:{},controlId:'stale'})).status,409)
  assert.equal((await rawHttp({port:srv.port,path:'/api/agent/start',method:'POST',
    headers:{'X-MW-CSRF':srv.csrfToken},body:'{}'})).status,409)
  const run = async (op,args=schemas.find(s=>s.op===op).sample)=>{
    const pending = command(srv,'execute',{controlId,op,args})
    await delay(60)
    const path = join(bridge.root,'session.json')
    session.tick = String(BigInt(session.tick)+1n)
    await writeFile(path+'.new',JSON.stringify(session))
    await rename(path+'.new',path)
    const r = await pending
    assert.equal(r.status,200,r.text)
    return JSON.parse(r.text).result
  }
  const [req,balance] = await Promise.all([respond(dir),run('balance')])
  assert.equal(req.op,'balance')
  assert.equal(balance.accepted,true)
  assert.equal((await run('math_sandbox')).value,14)
  const {doc_id,rev} = await run('doc_write')
  assert.equal((await run('doc_archive',{action:'archive',doc_id,expected_rev:rev})).accepted,true)
  const bundle = JSON.parse((await rawHttp({port:srv.port,path:'/api/spectator'})).text)
  assert.equal(bundle.docs[0].doc_id,doc_id)
  assert.deepEqual(bundle.toolHistory.filter(h=>h.source==='manual').map(h=>h.op),['balance','math_sandbox','doc_write','doc_archive'])
})
