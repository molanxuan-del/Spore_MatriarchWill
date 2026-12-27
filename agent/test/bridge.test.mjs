import { test } from 'node:test'
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { join, delimiter } from 'node:path'
import { readdir } from 'node:fs/promises'
import { randomUUID } from 'node:crypto'
import { BridgeClient, readSession, active } from '../bridge-client.mjs'
import { createRunner, runService } from '../pi-runner.mjs'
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
  assert.equal(noImage.error, 'renderer_unavailable')
  assert.equal(noImage.charged_e, '0')
  const tool = name => runner.agent.state.tools.find(t => t.name === name)
  const repeated = await tool('balance').execute('mock_0', {})
  assert.equal(repeated.details.replay, true)
  assert.equal((await readdir(join(bridge.dir, 'received'))).length, 3)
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
  assert.equal(log.trim().split('\n').length, 8)
  await find(h => h.reign_mode === 'waiting_matriarch')
  assert.equal((await tool('doc_list').execute('old', {})).details.error, 'not_available')
  const reborn = await find(h => active(h) && h.queen_epoch !== session.queen_epoch)
  const inherited = await openDocuments(new BridgeClient(world, reborn))
  assert.equal((await inherited.listSkillTitles())[0].doc_id, skill.doc_id)
  assert.equal((await exit)[0], 0)
  t.diagnostic('CoreDriver evidence ' + world)
})
