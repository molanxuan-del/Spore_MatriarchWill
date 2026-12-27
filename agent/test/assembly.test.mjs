import { test } from 'node:test'
import assert from 'node:assert/strict'
import { once } from 'node:events'
import { createHash } from 'node:crypto'
import { spawn, execFileSync } from 'node:child_process'
import { mkdir, readdir, readFile, rename, stat, utimes, writeFile } from 'node:fs/promises'
import { setTimeout as delay } from 'node:timers/promises'
import { delimiter, dirname, join } from 'node:path'
import { crc32, deflateSync } from 'node:zlib'
import { publish, readJson } from '../files.mjs'
import { readSession, active, BridgeClient } from '../bridge-client.mjs'
import { createRunner } from '../pi-runner.mjs'
import { createTools, loadManifest } from '../tools.mjs'
import { readDeskPanels, describe } from '../../dashboard/panels.mjs'
import { root, work, temp, until, replay } from './fixtures.mjs'

// A complete, CRC-checked 640x360 test raster delivered by the external renderer protocol.
function raster(shade = 0) {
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
  const pixels = Buffer.alloc(641 * 360)
  pixels[1] = shade
  return Buffer.concat([Buffer.from('89504e470d0a1a0a', 'hex'), chunk('IHDR', header),
    chunk('IDAT', deflateSync(pixels)), chunk('IEND', Buffer.alloc(0))])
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
  assert.equal(transfer.public_result.in_transit_count, 1)
  assert.equal(transfer.public_result.transfer_review_count, 0)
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
  const publicTransfer = panel.tools.find(row => row.op === 'transfer_biomass')
  assert.deepEqual(publicTransfer, { tick: transfer.received_tick, op: 'transfer_biomass', ok: true,
    stage: 'in_transit', in_transit_count: 1, transfer_review_count: 0 })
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
    assert.equal(revoked.heat_delta, 0)
  }
  await until(async () => stat(join(bridge.dir, 'images', image_id + '.png')).then(()=>false,e=>e.code==='ENOENT'))
  assert(!(await replay(bridge.dir)).includes(marker))
  assert.equal((await exit)[0], 0)
})

test('Pi and Java agree on bound production, live camera, local principal and takeover caps', {
  skip: !(java && gson) && 'Set MW_TEST_JAVA and MW_TEST_GSON', timeout: 30000
}, async t => {
  const world = await temp()
  const classes = process.env.MW_TEST_CLASSES ?? join(root, 'build-work/lane-i/classes')
  const child = spawn(java, ['-XX:-UsePerfData', '-ea', '-cp', [classes, gson, root].join(delimiter),
    'dev.matriarchwill.forge.CoreDriver', '--world', world, '--tick-ms', '25', '--ticks', '144'],
  { cwd: work, windowsHide: true, stdio: ['ignore', 'inherit', 'inherit'] })
  const exit = once(child, 'exit')
  t.after(() => { if (child.exitCode === null) child.kill() })
  const session = await until(async () => {
    const h = await readSession(world).catch(() => undefined)
    return active(h) && h
  })
  const manifest = loadManifest()
  const tools = limits => {
    const bridge = new BridgeClient(world, session, { manifestHash:manifest.sha256, timeoutMs:5000, ...limits })
    const deck = createTools({ manifest, bridge })
    return async (op,id,args) => {
      const tool = deck.find(t => t.name === op)
      return (await tool.execute(id, tool.prepareArguments(args))).details
    }
  }
  const call = tools({})
  const limited = tools({ cap_b:'0', cap_e:'0' })
  const deploy = 'deploy_and_produce'
  const pool = {action:'quote',species:'spore:random',variant:'random',placement:{mode:'program'}}
  const quoted = await call(deploy,'draw',pool)
  assert(quoted.accepted)
  const price = quoted.private_result.quote
  assert.match(price.quote_token, /^random:[0-9a-f-]{36}$/)
  const make = {...pool,action:'produce',variant:price.quote_token}
  const product = await call(deploy,'make',make)
  assert(product.accepted)
  assert.deepEqual(product.private_result.quote, price)
  assert.equal((await call(deploy,'spent',make)).error, 'stale_order')
  assert.equal((await call(deploy,'queue',{action:'queue_list'})).private_result.queue[0].species, price.species)
  const transfer = {transfers:[{from:'m1',to:'m2',amount_b:'120000'}]}
  assert.equal((await limited('transfer_biomass','budget',transfer)).error, 'budget_limit')
  const dispatched = await call('transfer_biomass','exact',transfer)
  assert(dispatched.accepted && dispatched.public_result.in_transit_count === 1)
  const order = {order_type:'guard',scope:{unit_refs:['u1']},takeover_ticks:5}
  const denial = await limited('order_force','zero',order)
  assert(!denial.accepted && denial.error === 'budget_limit' && denial.charged_e === '0' && denial.heat_delta === 0)
  const rule = {action:'upsert',node_ref:'m1',rule_kind:'auto_capture',condition:{camera_ref:'none'}}
  assert.equal((await call('set_mind_rule','invalidEye',rule)).error, 'capability_unavailable')
  const scan = await call('read_intel','limited',{mode:'mental_domain',limit:1})
  assert(scan.accepted && scan.private_result.targets.length === 1)
  assert.equal((await exit)[0], 0)
})

// Observe the sealed private copy, then take the source away before the next admission tick.
// Waiting for images/*.png here would test a post-delivery loss, not the preflight race.
for (const ms of [50, 100]) for (const heartbeat of [false,true]) test(
  'R30 real file bridge, ' + ms + (heartbeat ? 'ms heartbeat expiry and revocation' : 'ms removal after preflight'), {
  skip: !(java && gson) && 'Set MW_TEST_JAVA and MW_TEST_GSON', timeout: 30000
}, async t => {
  const world = await temp()
  const classes = process.env.MW_TEST_CLASSES ?? join(root, 'build-work/lane-i/classes')
  const cp = [classes,gson,root].join(delimiter)
  let host = ['-cp',cp,'dev.matriarchwill.forge.CoreDriver','--world',world,'--tick-ms',String(ms),'--ticks','48']
  if (heartbeat) {
    const fixtures = process.env.MW_TEST_SUPPLY_SOURCE ? dirname(process.env.MW_TEST_SUPPLY_SOURCE)
      : join(root,'src/test/java/dev/matriarchwill/forge')
    const source = process.env.MW_TEST_R30_SOURCE ?? join(fixtures,'R30BridgeHost.java')
    const javac = join(dirname(java),process.platform==='win32'?'javac.exe':'javac')
    // Only the test host is compiled. The file bridge, renderer, ticker and service graph come from the tested artifact.
    execFileSync(javac,['-J-XX:-UsePerfData','--release','17','-encoding','UTF-8','-proc:none','-cp',cp,'-d',world,source],
      {cwd:world,windowsHide:true,timeout:20000})
    host = ['-cp',world+delimiter+cp,'dev.matriarchwill.forge.R30BridgeHost',world,String(ms)]
  }
  const child = spawn(java,['-XX:-UsePerfData','-ea',...host],{cwd:work,windowsHide:true,stdio:['ignore','inherit','inherit']})
  const exit = once(child, 'exit')
  t.after(() => { if (child.exitCode === null) child.kill() })
  const session = await until(async () => {
    const h = await readSession(world).catch(() => undefined)
    return active(h) && h
  })
  const manifest = loadManifest()
  const bridge = new BridgeClient(world, session, { manifestHash: manifest.sha256, timeoutMs: 12000 })
  const renderer = join(bridge.root, 'renderer_bridge')
  await mkdir(renderer)
  const pulse = () => writeFile(join(renderer, 'heartbeat'), 'alive')
  await pulse()
  await until(async () => (await bridge.verifySession()).renderer_status === 'external')
  const call = (op, args, id) => bridge.request(manifest.tools.find(t => t.op === op), args, 'race', id)
  const capture = await call('capture_image', { unit_ref: 'u1' }, 'eye')
  assert(capture.accepted)
  const { image_id } = capture.private_result
  const job = await until(() => readJson(join(renderer, image_id + '.json'), true))
  const captured_tick = await until(async () => {
    const { tick } = await bridge.verifySession()
    return BigInt(tick) >= BigInt(job.submitted_tick) && tick
  })
  const bytes = raster()
  await publish(join(renderer, image_id + '.capture.json'), { captured_tick })
  await writeFile(join(renderer, image_id + '.tmp'), bytes)
  await rename(join(renderer, image_id + '.tmp'), join(renderer, image_id + '.png'))
  let index = 0
  const frame = async () => (await call('list_images', {}, 'list' + (++index))).private_result.images[0]
  assert.equal((await until(frame)).image_id, image_id)
  const spool = join(bridge.dir, 'rendering', session.queen_epoch)
  const source = join(spool, image_id + '.png')
  const dest = join(bridge.dir, 'images', image_id + '.png')
  const part = async () => (await readdir(spool)).find(name => /^read-.*\.part$/.test(name))
  for (const fault of heartbeat ? ['injected','natural','revoked'] : ['move', 'crc', 'swap']) {
    await pulse()
    await until(async () => !await part())
    await until(async () => (await bridge.verifySession()).renderer_status === 'external')
    const beat = join(renderer,'heartbeat')
    const expires = (await stat(beat)).mtimeMs + 5000
    // Let the bridge claim and stage the request normally. Only subsequent drains wait for our file signal.
    if (heartbeat) await writeFile(join(world,'hold'),fault,{flag:'wx'})
    const [receipt, changed] = await Promise.all([call('read_image', { image_id }, fault), (async () => {
      const end = Date.now() + 4000
      while (true) {
        const name = await part()
        if (name && (await stat(join(spool, name)).catch(()=>null))?.size === bytes.length) break
        assert(Date.now() < end, fault + ': no private read stage')
        await delay(2)
      }
      await assert.rejects(stat(dest), { code: 'ENOENT' })
      if (heartbeat) {
        const staged = BigInt((await bridge.verifySession()).tick)
        assert(Date.now()<expires,'preflight must finish with a live renderer')
        if (fault === 'natural') {
          // No timestamp edits: the original pulse must age out while the same live bridge keeps ticking.
          while (Date.now()<expires) await delay(Math.max(1,expires-Date.now()))
          assert.equal((await stat(beat)).mtimeMs+5000,expires)
        } else {
          const past = new Date(Date.now()-10000)
          await utimes(beat,past,past)
        }
        assert(Date.now()-(await stat(beat)).mtimeMs>=5000)
        assert(await part(),'the staged read must survive until the fault is applied')
        await assert.rejects(stat(dest), {code:'ENOENT'})
        const changed = (await bridge.verifySession()).tick
        if (fault === 'natural') assert(BigInt(changed)>staged,'the real tick clock must continue')
        await rename(join(world,'hold'),join(world,fault==='revoked'?'unlink':fault))
        return changed
      } else if (fault === 'move') await rename(source, source + '.moved')
      else {
        const other = raster(fault === 'swap' ? 127 : 0)
        if (fault === 'crc') other[30] ^= 1
        await writeFile(source, other)
      }
      return (await bridge.verifySession()).tick
    })()])
    assert(BigInt(changed) < BigInt(receipt.received_tick))
    assert.equal(receipt.accepted, false)
    assert.equal(receipt.error, heartbeat && fault!=='revoked' ? 'renderer_unavailable' : 'not_available')
    assert.equal(receipt.charged_b, '0')
    assert.equal(receipt.charged_e, '0')
    assert.equal(receipt.heat_delta, 0)
    await assert.rejects(stat(dest), { code: 'ENOENT' })
    const row = await frame()
    assert.equal((await bridge.snapshot('state')).balance.energy_reserved, '0')
    if (fault==='revoked') {
      assert.equal(row,undefined)
      t.diagnostic(ms+'ms revoked with lost heartbeat, not_available 0/0 reserved=0 hidden')
      continue
    }
    assert.equal(row.image_id, image_id)
    assert.equal(row.read, false)
    assert.equal(row.price_e, '960000')
    t.diagnostic(ms + 'ms ' + fault + ' tick ' + changed + ' < ' + receipt.received_tick +
      ', accepted=false charged_e=0 heat_delta=0 reserved=0 unread ' + receipt.error)
    if (!heartbeat) await writeFile(source, bytes)
  }
  if (heartbeat) {
    await writeFile(join(world,'stop'),'done')
    assert.equal((await exit)[0],0)
    return
  }
  const retry = await call('read_image', { image_id }, 'retry')
  assert(retry.accepted && retry.charged_e === '960000' && retry.heat_delta === 4)
  assert.deepEqual(await readFile(dest), bytes)
  assert.equal((await exit)[0], 0)
})
