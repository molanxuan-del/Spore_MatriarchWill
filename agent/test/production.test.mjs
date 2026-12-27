import { test } from 'node:test'
import assert from 'node:assert/strict'
import { once } from 'node:events'
import { spawn } from 'node:child_process'
import { join, delimiter } from 'node:path'
import { readFile } from 'node:fs/promises'
import { active, BridgeClient, readSession } from '../bridge-client.mjs'
import { createTools, loadManifest } from '../tools.mjs'
import { readDeskPanels, describe } from '../../dashboard/panels.mjs'
import { root, work, temp, until } from './fixtures.mjs'

const placement = { mode: 'program' }
const produce = { action: 'produce', species: 'spore:inf_human', placement }
const recycle = { action: 'recycle_organ', unit_ref: 'v1' }
const java = process.env.MW_TEST_JAVA, gson = process.env.MW_TEST_GSON

test('deployment schema accepts 1–32, placement-free management and only program for legacy management', () => {
  const tool = createTools({}).find(t => t.name === 'deploy_and_produce')
  const valid = args => assert.deepEqual(tool.prepareArguments(args), args)
  for (const count of [1, 20, 32]) valid({ ...produce, count })
  for (const kind of ['cradle', 'spore:cradle']) valid({ action: 'deploy_organ', kind, placement })
  for (const args of [recycle, { action: 'queue_list' }, { action: 'queue_cancel', queue_id: 'q1' },
    { action: 'queue_reorder', queue_id: 'q1', new_priority: 0 }]) {
    valid(args)
    valid({ ...args, placement })
    assert.throws(() => tool.prepareArguments({ ...args, placement: { mode: 'exact', pos: { x: 0, y: 0, z: 0 } } }))
  }
  for (const args of [{ action: 'recycle_organ' }, { ...recycle, count: 1 }, { ...recycle, queue_id: 'q1' },
    { action: 'queue_list', unit_ref: 'a' }, { action: 'produce', species: 'spore:knight' },
    { ...produce, unit_ref: 'a' }, { ...produce, count: 0 }, { ...produce, count: 33 }, { ...produce, count: 2.5 }])
    assert.throws(() => tool.prepareArguments(args))
})

async function openDriver(t, delay, ticks) {
  const world = await temp()
  const classes = process.env.MW_TEST_CLASSES ?? join(root, 'build-work/lane-i/classes')
  const child = spawn(java, ['-XX:-UsePerfData', '-ea', '-cp', [classes, gson, root].join(delimiter),
    'dev.matriarchwill.forge.CoreDriver', '--world', world, '--tick-ms', String(delay), '--ticks', String(ticks)],
  { cwd: work, windowsHide: true, stdio: ['ignore', 'inherit', 'inherit'] })
  const exit = once(child, 'exit')
  t.after(() => { if (child.exitCode === null) child.kill() })
  const session = await until(async () => {
    const h = await readSession(world).catch(() => undefined)
    return active(h) && h
  })
  const manifest = loadManifest()
  const bridge = new BridgeClient(world, session, { manifestHash: manifest.sha256, timeoutMs: 5000 })
  const spec = manifest.tools.find(x => x.op === 'deploy_and_produce')
  const call = (id, args) => bridge.request(spec, args, 'hatch', id)
  const balance = async id => (await bridge.request(manifest.tools.find(x => x.op === 'balance'), {}, 'hatch', id)).public_result
  return { call, balance, bridge, exit }
}

test('CoreDriver: concurrent physical hatching, cradle construction, shrink, free recycle, replay, desk', {
  skip: !(java && gson) && 'Set MW_TEST_JAVA and MW_TEST_GSON', timeout: 60000
}, async t => {
  const { call, balance, bridge, exit } = await openDriver(t, 12, 430)
  const start = await balance('before')
  assert.equal(start.max_hatch_slots, 7)
  for (const [name, ticks] of [['inf_human', 200], ['knight', 400], ['worker', 500], ['wendigo', 800], ['sieger', 2400]]) {
    const r = await call(name, { ...produce, species: 'spore:' + name, action: 'quote' })
    assert.equal(r.charged_b, '0')
    assert.equal(r.private_result.quote.hatch_ticks, ticks)
    assert.equal(r.private_result.quote.carrier_kind, ticks === 2400 ? 'spore:reconstructor' : 'spore:verva')
  }
  const built = await call('plant', { action: 'deploy_organ', kind: 'cradle', placement })
  assert.equal(built.charged_b, '9600000')
  assert.equal(built.charged_e, '1200000')
  assert.equal(built.heat_delta, 5)
  const order = await call('twenty', { ...produce, count: 20 })
  assert.equal(order.accepted, true)
  const queue_id = order.private_result.queue_id
  const queued = (await call('list', { action: 'queue_list' })).private_result
  assert.equal(queued.active_hatch_slots, 8)
  assert.equal(queued.max_hatch_slots, 8)
  assert.equal(queued.cradle_energy_upkeep_per_min, '120000')
  assert.equal(queued.queue.filter(q => q.locked).length, 8)
  assert.equal(queued.queue.filter(q => !q.locked).length, 12)
  assert(queued.queue.every(q => q.hatch_ticks === 200 && q.carrier_kind === 'spore:verva'))
  assert((await call('promote', { action: 'queue_reorder', queue_id, new_priority: 1 })).accepted)
  const cancel = await call('cancel', { action: 'queue_cancel', queue_id })
  assert.equal(cancel.private_result.cancelled_lines, 12)
  assert.equal(cancel.private_result.running_locked, true)
  const locked = await balance('locked')
  assert.equal(locked.vault_reserved_b, '1920000')
  const args = { ...recycle, unit_ref: built.private_result.entity_ref }
  const r = await call('refund', args)
  assert.equal(r.charged_b, '0')
  assert.equal(r.charged_e, '0')
  assert.equal(r.private_result.refunded_b, '5760000')
  assert.equal(r.private_result.freed_energy_upkeep_per_min, '120000')
  assert((await call('refund', args)).replay)
  assert.equal((await call('twice', args)).error, 'not_available')
  assert.equal((await call('enemy', { ...recycle, unit_ref: 'p1' })).error, 'not_available')
  const after = await balance('after')
  assert.equal(after.active_hatch_slots, 8)
  assert.equal(after.max_hatch_slots, 7)
  const endRows = (await call('endList', { action: 'queue_list', placement })).private_result
  const desk = readDeskPanels(await readFile(join(bridge.dir, 'desk.json'), 'utf8'))
  for (const field of ['active_hatch_slots', 'max_hatch_slots', 'active_cradles', 'suspended_cradles',
    'cradle_energy_upkeep_per_min', 'refunded_b', 'freed_energy_upkeep_per_min']) {
    assert.equal(desk.production[field], after[field])
    assert.equal(endRows[field], after[field])
  }
  assert(describe(desk).flat().join(' ').includes('返还 48 质'))
  assert.equal((await call('unpaid', recycle)).private_result.refunded_b, '0')
  await until(async () => BigInt((await bridge.verifySession()).tick) >= BigInt(order.received_tick) + 225n)
  const finished = await balance('finished')
  assert.equal(finished.vault_reserved_b, '0')
  assert.equal(finished.active_hatch_slots, 0)
  assert.equal((await exit)[0], 0)
})

test('CoreDriver: actual mixed queue survives the 200-tick request deadline, discharges 200/400/2400 independently', {
  skip: !(java && gson) && 'Set MW_TEST_JAVA and MW_TEST_GSON', timeout: 90000
}, async t => {
  const { call, balance, bridge, exit } = await openDriver(t, 4, 2900)
  const orders = new Map()
  for (const [name, duration] of [['sieger', 2400], ['knight', 400], ['inf_human', 200]]) {
    const receipt = await call('hatch' + name, { ...produce, species: 'spore:' + name })
    assert(receipt.accepted)
    orders.set(receipt.private_result.queue_id, Number(receipt.received_tick) + duration)
  }
  const list = await call('progress', { action: 'queue_list' })
  assert.equal(list.private_result.queue.length, 3)
  for (const line of list.private_result.queue) {
    assert(line.locked)
    assert.equal(line.remaining_ticks, orders.get(line.queue_id) - Number(list.received_tick))
    assert.equal(line.carrier_kind, line.species === 'spore:sieger' ? 'spore:reconstructor' : 'spore:verva')
  }
  const started = Math.max(...orders.values()) - 2400
  const reach = tick => until(async () => Number((await bridge.verifySession()).tick) >= started + tick, 50000)
  await reach(520)
  const only = await balance('lastSlot')
  assert.equal(only.active_hatch_slots, 1)
  assert.equal(only.vault_reserved_b, '12000000')
  await reach(2200)
  const pending = await call('stillLocked', { action: 'queue_list' })
  assert.equal(pending.private_result.queue[0].species, 'spore:sieger')
  assert.equal(pending.private_result.queue[0].remaining_ticks, started + 2400 - Number(pending.received_tick))
  await reach(2450)
  const done = await balance('delivered')
  assert.equal(done.active_hatch_slots, 0)
  assert.equal(done.vault_reserved_b, '0')
  assert.equal((await exit)[0], 0)
})

test('CoreDriver: real bridge delivers 37 effective takeover ticks, Sinker and snapshot receipts', {
  skip: !(java && gson) && 'Set MW_TEST_JAVA and MW_TEST_GSON', timeout: 30000
}, async t => {
  const { bridge, exit } = await openDriver(t, 12, 260)
  const tools = new Map(createTools({bridge}).map(tool => [tool.name,tool]))
  const tool = async (op,id,args) => (await tools.get(op).execute(id,args)).details
  const state = await bridge.snapshot('state')
  assert.equal(state.query_caps_e.get_units,'0')
  assert.equal(state.query_caps_e.read_image,'960000')
  assert.equal(state.balance.heat_readable,true)
  const mine = await tool('deploy_and_produce','mine',{action:'deploy_organ',kind:'sinker',placement})
  assert.equal(mine.charged_b,'3000000')
  assert.equal(mine.charged_e,'240000')
  const remove = {action:'recycle_organ', unit_ref:mine.private_result.entity_ref}
  assert.equal((await tool('deploy_and_produce','salvage',remove)).private_result.refunded_b,'1800000')
  assert.equal((await tool('deploy_and_produce','duplicate',remove)).accepted,false)
  const directory = await tool('read_intel','mental',{mode:'mental_domain'})
  assert.equal(directory.private_result.targets[0].target_ref,'p1')
  const selected = await tool('manage_force','snapshot',{action:'select_snapshot',unit_refs:['u2']})
  const formation = await tool('order_force','snapshotOrder',{order_type:'guard',scope:{snapshot_id:selected.private_result.snapshot_id}})
  assert(formation.accepted)
  const command = await tool('order_force','take',{order_type:'guard',scope:{unit_refs:['u3']},takeover_ticks:37})
  assert.equal(command.charged_e,'0')
  assert.equal(command.heat_delta,0)
  const {order_id,end_tick} = command.private_result
  await until(async () => BigInt((await bridge.verifySession()).tick) >= BigInt(end_tick))
  const status = await tool('order_status','report',{action:'battle_log',order_id})
  const receipt = status.private_result.orders[0]
  assert.equal(receipt.controlled_ticks,37)
  assert.equal(receipt.takeover_e,'222000')
  assert(Math.abs(receipt.takeover_heat-11.1)<0.0001)
  const desk = readDeskPanels(await readFile(join(bridge.dir, 'desk.json'),'utf8'))
  const snapshot = desk.forces.find(x=>x.state==='snapshot')
  assert(snapshot.snapshot_id && !snapshot.team_ref)
  assert(desk.orders.some(row=>row.snapshot_id === snapshot.snapshot_id && row.arrived_count===1 && row.blocked_count===0))
  assert.equal(desk.vent_heat.heat_readable,true)
  assert.equal(desk.vent_heat.active_vent_state,'closed')
  assert(desk.vent_heat.cooling_per_sec>=3)
  const single = await tool('order_force','one',{order_type:'guard',scope:{unit_refs:['u3']},takeover_ticks:1})
  assert(single.accepted)
  const one = await tool('order_status','tick',{action:'status',order_id:single.private_result.order_id})
  assert.equal(one.private_result.orders[0].controlled_ticks,1)
  assert.equal((await exit)[0],0)
})

test('CoreDriver: ordinary 200-block march outlives the notice window, no takeover and explicit cancellation', {
  skip: !(java && gson) && 'Set MW_TEST_JAVA and MW_TEST_GSON', timeout: 30000
}, async t => {
  const { bridge, exit } = await openDriver(t, 8, 380)
  const tools = new Map(createTools({bridge}).map(tool => [tool.name,tool]))
  const send = async (op,id,args) => (await tools.get(op).execute(id,args)).details
  const march = await send('order_force','march',{order_type:'march',scope:{unit_refs:['u1']},
    destination:{pos:{x:212,y:64,z:6}}})
  assert.equal(march.accepted,true)
  assert.equal(march.charged_e,'480000')
  const {order_id,start_tick,end_tick} = march.private_result
  assert(BigInt(end_tick)-BigInt(start_tick)>6000n)
  await until(async () => BigInt((await bridge.verifySession()).tick)>BigInt(start_tick)+202n)
  const status = await send('order_status','progress',{action:'status',order_id})
  const order = status.private_result.orders[0]
  assert.equal(order.members_summary.arrived,1)
  assert.equal(order.members_summary.blocked,0)
  assert.equal(order.controlled_ticks,undefined)
  const cancel=await send('order_status','stop',{action:'cancel',order_id,expected_rev:order.rev})
  assert.equal(cancel.accepted,true)
  const closed=await send('order_status','ended',{action:'status',order_id})
  assert.equal(closed.private_result.orders[0].state,'cancelled')
  assert.equal((await exit)[0],0)
})
