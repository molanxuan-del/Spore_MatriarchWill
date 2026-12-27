import { test } from 'node:test'
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { delimiter, dirname, join } from 'node:path'
import { temp, root } from './fixtures.mjs'
import { describe, readDeskPanels } from '../../dashboard/panels.mjs'

const java = process.env.MW_TEST_JAVA, gson = process.env.MW_TEST_GSON
// Compile the test host only. The actual service graph, routing, storage and ledger come from the tested JAR/classes.
test('supply: Java quotes, native income, transit, two interception points, restart and public conservation', {
  skip: !(java && gson) && 'Set MW_TEST_JAVA and MW_TEST_GSON', timeout: 60000
}, async () => {
  const out = await temp()
  const classes = process.env.MW_TEST_CLASSES ?? join(root, 'build-work/lane-i/classes')
  const source = process.env.MW_TEST_SUPPLY_SOURCE ?? join(root, 'src/test/java/dev/matriarchwill/forge/LaneISupplyTest.java')
  const javac = join(dirname(java), process.platform === 'win32' ? 'javac.exe' : 'javac')
  const cp = [classes, gson, root].join(delimiter)
  const options = { cwd: out, windowsHide: true, timeout: 30000, encoding: 'utf8' }
  execFileSync(javac, ['-J-XX:-UsePerfData', '--release', '17', '-encoding', 'UTF-8', '-proc:none', '-cp', cp,
    '-d', out, source], options)
  const data = JSON.parse(execFileSync(java, ['-XX:-UsePerfData', '-ea', '-cp', out + delimiter + cp,
    'dev.matriarchwill.forge.LaneISupplyTest', '--json'], options))
  assert.deepEqual(data.steps, [0, 0, 8, 8, 16, 24, 32, 40])
  for (const [s, route, hops, ticks, loss] of [[data.directSent, 'direct', [], 500n, 28800n],
    [data.normalSent, 'relay', ['m1','m2','m3'], 250n, 10800n], [data.neighbours, 'direct', [], 90n, 0n]]) {
    assert.equal(s.route_mode, route)
    assert.deepEqual(s.relay_node_refs, hops)
    assert.equal(BigInt(s.arrive_tick) - BigInt(s.start_tick), ticks)
    assert.equal(BigInt(s.distance_loss_b), loss)
    assert.equal(s.status, 'in_transit')
    assert.equal(s.destination_credited_b, '0')
  }
  assert.equal(data.neighbours.distance_blocks, 180)
  assert.equal(data.unloaded.status, 'in_transit')
  assert.equal(data.resumed.status, 'arrived')
  for (const victim of [data.lostm2Settled, data.lostm4Settled]) {
    assert.equal(victim.status, 'aborted')
    assert.equal(victim.abort_loss_b, '54601')
    assert.equal(victim.refund_b, '54600')
  }
  for (const [key, zone, rate, extra] of [['core','queen_core',0,0], ['directPrice','mind_zone',24,0],
    ['relayPrice','mind_zone',9,0], ['blind','out_of_range',50,6]]) {
    assert.equal(data[key].zone_tier, zone)
    assert.equal(BigInt(data[key].distance_surcharge_b), BigInt(rate) * 120000n)
    assert.equal(BigInt(data[key].out_of_range_e), BigInt(extra) * 120000n)
  }
  assert.equal(data.connectedSupport, '3924000')
  assert.equal(data.isolatedSupport, '4464000')
  for (const kind of ['MIND','CRADLE']) for (const [suffix, loss] of [['Relay',10800n], ['Direct',28800n]]) {
    const t = data[kind + suffix]
    assert.equal(BigInt(t.distance_loss_b), loss)
    assert.equal(BigInt(t.local_debited_b), BigInt(t.vault_credited_b) + loss)
  }
  const rows = [data.directSettled, data.normalSent, data.normalSettled, data.lostm2Settled, data.lostm4Settled, data.resumed]
  for (const r of rows) {
    assert.equal(BigInt(r.origin_debited_b), BigInt(r.distance_loss_b) + BigInt(r.in_transit_b) +
      BigInt(r.destination_credited_b) + BigInt(r.abort_loss_b) + BigInt(r.refund_b))
  }
  const view = readDeskPanels({ panels: { transfers: rows } })
  const text = describe(view).flat().join(' ')
  for (const word of ['守恒','在途','中继 3 座','已抵达','已截断','m1 → m2 → m3']) assert(text.includes(word), word)
  assert(!text.includes('差额异常'))
  assert(!/world_key|session_epoch|uuid|"x"|"y"|"z"|position/i.test(JSON.stringify(view)))
  const tampered = { ...data.lostm2Settled, refund_b: '54601', total_conserved: true }
  assert(describe({ transfers: [tampered] }).flat().join(' ').includes('差额异常'))
})
