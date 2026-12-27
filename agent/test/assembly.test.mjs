import { test } from 'node:test'
import assert from 'node:assert/strict'
import { once } from 'node:events'
import { createHash } from 'node:crypto'
import { spawn } from 'node:child_process'
import { mkdir, readFile, rename, stat, writeFile } from 'node:fs/promises'
import { delimiter, join } from 'node:path'
import { crc32, deflateSync } from 'node:zlib'
import { publish, readJson } from '../files.mjs'
import { readSession, active, BridgeClient } from '../bridge-client.mjs'
import { createRunner } from '../pi-runner.mjs'
import { loadManifest } from '../tools.mjs'
import { readDeskPanels, describe } from '../../dashboard/panels.mjs'
import { root, work, temp, until, replay } from './fixtures.mjs'

// A complete, CRC-checked 640x360 test raster delivered by the external renderer protocol.
function raster() {
  function chunk(name, body) {
    const bytes = Buffer.alloc(body.length + 12)
    bytes.writeUInt32BE(body.length)
    bytes.write(name, 4)
    body.copy(bytes, 8)
    bytes.writeUInt32BE(crc32(bytes.subarray(4, -4)), bytes.length - 4)
    return bytes
  }
  const header = Buffer.alloc(13)
  header.writeUInt32BE(640)
  header.writeUInt32BE(360, 4)
  header[8] = 8
  return Buffer.concat([Buffer.from('89504e470d0a1a0a', 'hex'), chunk('IHDR', header),
    chunk('IDAT', deflateSync(Buffer.alloc(641 * 360))), chunk('IEND', Buffer.alloc(0))])
}

const java = process.env.MW_TEST_JAVA, gson = process.env.MW_TEST_GSON
test('full CoreDriver + Pi + desk: vent, pulse, funded transfer, image delivery, expiry and revocation', {
  skip: !(java && gson) && 'Set MW_TEST_JAVA and MW_TEST_GSON', timeout: 60000
}, async t => {
  const world = await temp()
  const classes = process.env.MW_TEST_CLASSES ?? join(root, 'build-work/lane-i/classes')
  const child = spawn(java, ['-XX:-UsePerfData', '-ea', '-cp', [classes, gson, root].join(delimiter),
    'dev.matriarchwill.forge.CoreDriver', '--world', world, '--tick-ms', '15', '--unlink-tick', '420', '--ticks', '540'],
  { cwd: work, windowsHide: true, stdio: ['ignore', 'inherit', 'inherit'] })
  const exit = once(child, 'exit')
  t.after(() => { if (child.exitCode === null) child.kill() })
  const session = await until(async () => {
    const h = await readSession(world).catch(() => undefined)
    return active(h) && h
  })
  const manifest = loadManifest()
  const bridge = new BridgeClient(world, session, { manifestHash: manifest.sha256, timeoutMs: 5000 })
  const spec = name => manifest.tools.find(t => t.op === name)
  const denied = await bridge.request(spec('capture_image'), { unit_ref: 'u1' }, 'probe', 'offline')
  assert.equal(denied.error, 'renderer_unavailable')
  assert.equal(denied.charged_e, '0')
  const renderer = join(bridge.root, 'renderer_bridge')
  await mkdir(renderer)
  const pulse = () => writeFile(join(renderer, 'heartbeat'), 'alive')
  await pulse()
  await until(async () => (await bridge.verifySession()).renderer_status === 'external')
  const marker = 'NEVER_PUBLISH_VENT_REASON'
  const runner = await createRunner(bridge, { mode: 'mock', provider: 'opencode-go', supportsImages: true, mockTurns: [[
    { op: 'vent_heat', args: { action: 'open', reason: marker } },
    { op: 'query_minds', args: {} },
    { op: 'transfer_biomass', args: { transfers: [{ from: 'vault', to: 'm1', amount_b: '120001' }] } },
    { op: 'support_mind', args: { node_ref: 'm1', ability: 'observe_pulse', params: {} } },
    { op: 'edit_behavior', args: { action: 'list_blocks' } },
    { op: 'capture_image', args: { unit_ref: 'u1' } }
  ]] })
  assert.equal(runner.agent.state.tools.length, 31)
  assert.equal((await runner.prompt(await bridge.snapshot('wake'))).stopped, undefined)
  const receipts = runner.agent.state.messages.filter(m => m.role === 'toolResult').map(m => m.details)
  assert.equal(receipts.length, 6)
  for (const r of receipts) assert(r.accepted, JSON.stringify(r))
  const [vent, minds, transfer, , blocks, capture] = receipts
  assert.equal(vent.charged_e, '0')
  assert.equal(vent.private_result.heat_opening, true)
  assert.equal(vent.private_result.cooling_breakdown.chest_open_bonus_per_sec, 10)
  assert.equal(vent.private_result.cooling_breakdown.mind_bonus_per_sec, 3)
  assert.equal(minds.private_result.minds.length, 2)
  assert.equal(transfer.private_result.total_conserved, true)
  const shipment = transfer.private_result.results[0]
  assert.equal(shipment.status, 'in_transit')
  assert.equal(shipment.route_mode, 'direct')
  assert.equal(shipment.distance_loss_b, '0')
  assert.equal(shipment.destination_credited_b, '0')
  assert.equal(BigInt(shipment.arrive_tick) - BigInt(shipment.start_tick), 40n)
  assert.equal(blocks.private_result.if.length, 16)
  assert.equal(blocks.private_result.then.length, 12)
  const image_id = capture.private_result.image_id
  const job = await until(() => readJson(join(renderer, image_id + '.json'), true))
  assert.equal(job.image_id, image_id)
  assert(job.entity_id > 0 && job.dimension === 'minecraft:overworld')
  const captured_tick = await until(async () => {
    const { tick } = await readSession(world)
    return BigInt(tick) >= BigInt(job.submitted_tick) && tick
  })
  await publish(join(renderer, image_id + '.capture.json'), { captured_tick })
  const bytes = raster()
  await writeFile(join(renderer, image_id + '.tmp'), bytes)
  await rename(join(renderer, image_id + '.tmp'), join(renderer, image_id + '.png'))
  const call = (op, id, args = {}) => runner.agent.state.tools.find(t => t.name === op).execute(id, args)
  let tries = 0
  const frame = await until(async () => (await call('list_images', 'list_' + tries++)).details.private_result?.images[0])
  assert.equal(frame.price_e, '960000')
  assert.equal(frame.image_id, image_id)
  assert.equal(frame.captured_tick, captured_tick)
  // A listed image is only a candidate. Corrupt the private render after listing and before admission.
  const source = join(bridge.dir, 'rendering', session.queen_epoch, image_id + '.png')
  const corrupt = Buffer.from(bytes)
  corrupt[30] ^= 1
  await writeFile(source, corrupt)
  const rejected = (await call('read_image', 'corrupt', { image_id })).details
  assert(!rejected.accepted && rejected.error === 'not_available')
  assert.equal(rejected.charged_e,'0')
  await writeFile(source, bytes)
  const first = await call('read_image', 'first', { image_id })
  assert.equal(first.details.charged_e, '960000')
  assert.equal(first.details.heat_delta, 4)
  assert.equal(first.content[1].data, bytes.toString('base64'))
  const delivered = await readFile(join(bridge.dir,'images',image_id+'.png'))
  assert.equal(createHash('sha256').update(delivered).digest('hex'),createHash('sha256').update(bytes).digest('hex'))
  const repeat = await call('read_image', 'second', { image_id })
  assert.equal(repeat.details.charged_e, '0')
  assert.equal(repeat.content[1].data, first.content[1].data)
  assert((await call('read_image', 'first', { image_id })).details.replay)
  const close = (await call('vent_heat', 'close', { action: 'close' })).details
  assert.equal(BigInt(close.private_result.close_ready_tick), BigInt(close.received_tick) + 80n)
  assert.equal(close.private_result.heat_opening, true)
  const panel = await until(async () => {
    const raw = await readFile(join(bridge.dir, 'desk.json'), 'utf8')
    assert(!raw.includes(marker) && !raw.includes(image_id))
    const data = readDeskPanels(raw)
    return data.vent_heat?.vent_state === 'closing' && data.transfers?.[0]?.status === 'arrived' && data
  })
  assert.equal(panel.minds.find(m => m.node_ref === 'm1').balance_b, '1560001')
  assert.equal(panel.vent_heat.surviving_tendril_groups, 4)
  assert.equal(panel.vent_heat.active_vent_state,'closing')
  assert.equal(panel.vent_heat.heat_readable,true)
  assert.equal(panel.vent_heat.cooling_per_sec,panel.vent_heat.cooling_breakdown.total_per_sec)
  assert.equal(panel.blocks.length, 28)
  assert.equal(panel.registries.filter(x => x.status === 'ready').length, 4)
  assert.equal(panel.transfers[0].vault_delta_b, '-120001')
  assert.equal(panel.transfers[0].mind_delta_b, '120001')
  assert(describe(panel).flat().join(' ').includes('守恒'))
  await until(async () => BigInt((await bridge.verifySession()).tick) >= BigInt(close.private_result.close_ready_tick))
  const closed = (await call('vent_heat', 'closed', { action: 'status' })).details
  assert.equal(closed.private_result.vent_state, 'closed')
  assert.equal(closed.private_result.heat_opening, false)
  await until(async () => {
    await pulse()
    return BigInt((await bridge.verifySession()).tick) >= 420n
  }, 20000)
  for (const key of ['first', 'after_unlink']) {
    const revoked = (await call('read_image', key, { image_id })).details
    assert.equal(revoked.error, 'not_available')
    assert.equal(revoked.charged_e, '0')
  }
  await until(async () => stat(join(bridge.dir, 'images', image_id + '.png')).then(()=>false,e=>e.code==='ENOENT'))
  assert(!(await replay(bridge.dir)).includes(marker))
  assert.equal((await exit)[0], 0)
})
