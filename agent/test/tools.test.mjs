import { test } from 'node:test'
import assert from 'node:assert/strict'
import { join } from 'node:path'
import { readdir, writeFile } from 'node:fs/promises'
import { loadManifest, createTools, assertWhitelist } from '../tools.mjs'
import { openDocuments } from '../documents.mjs'
import { fixture, respond, png } from './fixtures.mjs'
import { publish, readJson } from '../files.mjs'

const byName = options => Object.fromEntries(createTools(options).map(t => [t.name, t]))
test('manifest only, dynamic injection/removal, strict raw arguments and idempotency', async t => {
  const { bridge, dir } = await fixture()
  const manifest = loadManifest()
  const tools = createTools({ manifest })
  t.diagnostic('manifest count ' + tools.length)
  assert.deepEqual(tools.map(t => [t.name, t.parameters]), manifest.tools.map(t => [t.op, t.parameters]))
  assert.throws(() => assertWhitelist([...tools, { name: 'bash' }], manifest))
  for (const op of ['read', 'write', 'edit', 'bash']) assert.throws(() =>
    createTools({ manifest: { ...manifest, tools: [{ ...manifest.tools[0], op }] } }))
  assert.equal(tools.length, 31)
  const vent = tools.find(t => t.name === 'vent_heat')
  assert.throws(() => vent.prepareArguments({ action: 'toggle' }))
  assert.deepEqual(vent.prepareArguments({ action: 'status' }), { action: 'status' })
  const op = 'mock_future'
  manifest.tools.push({ ...manifest.tools.find(t => t.op === 'balance'), op })
  const extra = byName({ manifest, bridge })
  const [request, result] = await Promise.all([respond(dir), extra[op].execute('fixed', {})])
  assert.equal(request.op, op)
  assert.equal(request.expires_tick, '9007199254741193')
  assert.equal(result.details.accepted, true)
  const [again] = await Promise.all([respond(dir, { replay: true }), extra[op].execute('fixed', {})])
  assert.deepEqual(again, request)
  assert.equal((await extra.balance.execute('fixed', {})).details.error, 'invalid_request')
  manifest.tools.pop()
  assert(!byName({ manifest })[op])
  assert.throws(() => extra.catalog.prepareArguments({ limit: '1' }))
  assert.throws(() => extra.catalog.prepareArguments({ limit: 1, other: 0 }))
  assert.throws(() => extra.order_force.prepareArguments({ order_type: 'guard', scope: { team_ref: 'a', unit_refs: ['b'] } }))
  const [order] = await Promise.all([respond(dir), extra.order_force.execute('abc', { order_type: 'guard', scope: { team_ref: 'a' } })])
  assert.equal(order.expected_rev, 0)
  assert.match(order.order_id, /^o[a-f0-9]+$/)
  assert.equal(order.cap_b, '9007199254740998')
})
test('all six private tools, revisions, conflict, reload, independent inheritance and reset', async () => {
  const { world, bridge, dir } = await fixture()
  const docs = await openDocuments(bridge)
  const tools = byName({ bridge, documents: docs })
  const call = async (name, args) => (await tools[name].execute('id', args)).details
  const add = { mode: 'create', title: '前线', section: '北', body: '观测', tags: ['a'], evidence_grade: 'observed',
    evidence_refs: ['e1'], category: 'archive' }
  const { doc_id, rev, charged_e } = await call('doc_write', add)
  assert.equal(charged_e, '0')
  assert.equal(rev, 1)
  const change = { doc_id, mode: 'append', expected_rev: 1, section: '北', body: '反例', evidence_grade: 'counterexample' }
  assert.equal((await call('doc_write', change)).rev, 2)
  assert.equal((await call('doc_write', change)).conflict, true)
  assert.equal((await call('doc_write', { ...change, expected_rev: undefined })).error, 'invalid_request')
  assert.equal((await call('doc_write', { ...change, mode: 'replace', expected_rev: 2, body: '新'.repeat(4096) + '末' })).rev, 3)
  assert.equal((await call('doc_read', { doc_id, page: 2 })).sections[0].body, '末')
  const old = await call('doc_read', { doc_id, section: '北', rev: 2 })
  assert.equal(old.sections[0].body, '观测反例')
  assert.deepEqual(old.sections[0].evidence_refs, ['e1'])
  assert.equal((await call('doc_organize', { doc_id, expected_rev: 3, category: 'debrief', tags: ['守'], title: '复盘' })).rev, 4)
  for (const query of ['守', '复盘', '末']) assert.equal((await call('doc_search', { query, category: 'debrief' })).hits.length, 1)
  assert.equal((await call('doc_organize', { doc_id, expected_rev: 4, category: 'skill' })).rev, 5)
  const second = await call('doc_write', { ...add, category: 'skill' })
  assert.equal((await call('doc_list', { limit: 1, category: 'skill' })).has_more, true)
  assert.equal((await call('doc_list', { tag: '守' })).docs[0].doc_id, doc_id)
  await call('doc_archive', { doc_id, expected_rev: 5, action: 'archive' })
  assert.equal((await call('doc_list', { state: 'archived' })).docs.length, 1)
  await call('doc_archive', { doc_id, expected_rev: 6, action: 'restore' })
  await call('doc_archive', { doc_id: second.doc_id, expected_rev: 1, action: 'archive' })
  assert.deepEqual(await docs.listSkillTitles(), [{ doc_id, rev: 7, tags: ['守'], title: '复盘' }])
  assert.equal((await call('doc_read', { doc_id: '../world' })).error, 'invalid_request')
  for (const body of ['../secret', 'C:\\secret', '/etc/passwd']) assert.equal((await call('doc_write', { ...add, body })).error, 'invalid_request')
  assert.deepEqual(await readdir(join(dir, 'inbox')), [])
  const reload = await fixture(world, { session_epoch: 'ep2' })
  assert.equal((await call('doc_read', { doc_id })).error, 'not_available')
  assert.equal((await (await openDocuments(reload.bridge)).listSkillTitles())[0].rev, 7)
  const next = await fixture(world, { session_epoch: 'ep3', queen_epoch: 'q2', memory_policy: 'inherit' })
  const inherited = await openDocuments(next.bridge)
  assert.equal((await inherited.listSkillTitles())[0].doc_id, doc_id)
  assert.equal((await inherited.execute('doc_list', { state: 'archived' })).docs.length, 0)
  assert.equal((await inherited.execute('doc_organize', { doc_id, expected_rev: 7, title: '独立' })).rev, 8)
  const fresh = await fixture(world, { session_epoch: 'ep4', queen_epoch: 'q3' })
  const empty = await openDocuments(fresh.bridge)
  assert.deepEqual(await empty.listSkillTitles(), [])
  await assert.rejects(empty.execute('doc_read', { doc_id }))
  const original = await fixture(world, { session_epoch: 'ep5' })
  assert.equal((await (await openDocuments(original.bridge)).listSkillTitles())[0].rev, 7)
})
test('PNG private delivery, renderer and model gates, wrong token, epoch rotation', async () => {
  const { bridge, session, dir } = await fixture()
  const args = { image_id: 'image_1' }
  const read = byName({ bridge, supportsImages: true }).read_image
  assert.equal((await byName({ bridge }).read_image.execute('text', args)).details.charged_e, '0')
  assert.deepEqual(await readdir(join(dir, 'inbox')), [])
  const [, hit] = await Promise.all([respond(dir), read.execute('image', args)])
  assert.equal(hit.content[1].data, png)
  assert(!hit.content[0].text.includes('image_path_token'))
  const [, bad] = await Promise.all([respond(dir, { private_result: { ...args, image_path_token: '../bad', mime: 'image/png' } }), read.execute('bad', args)])
  assert.equal(bad.content.length, 1)
  assert.equal(bad.details.accepted,false)
  assert.equal(bad.details.delivered,false)
  const [, denied] = await Promise.all([respond(dir, { accepted: false, error: 'renderer_unavailable', charged_e: '0' }), read.execute('fail', args)])
  assert.equal(denied.details.error, 'renderer_unavailable')
  assert.equal(denied.details.charged_e, '0')
  await publish(join(bridge.root, 'session.json'), { ...session, renderer_status: 'unavailable' })
  for (const error of ['renderer_unavailable', 'not_available']) {
    const [, result] = await Promise.all([respond(dir, { accepted: false, error, charged_e: '0', heat_delta: 0 }),
      read.execute('none-' + error, args)])
    assert.equal(result.details.error, error)
    assert.equal(result.details.charged_e, '0')
    assert.equal(result.details.heat_delta, 0)
  }
  await publish(join(bridge.root, 'session.json'), { ...session, queen_epoch: 'q2' })
  assert.equal((await read.execute('old', args)).details.error, 'not_available')
  assert.deepEqual(await readdir(join(dir, 'inbox')), [])
})

test('two editors cannot overwrite one revision, and world key changes cannot inherit it', async () => {
  const { world, bridge } = await fixture()
  const a = await openDocuments(bridge), b = await openDocuments(bridge)
  const { doc_id } = await a.execute('doc_write', { mode: 'create', category: 'skill', section: 'S', body: 'body' })
  const editors = [a, b].map(documents => byName({ bridge, documents }).doc_organize)
  const results = await Promise.all(editors.map((tool, i) =>
    tool.execute('edit' + i, { doc_id, expected_rev: 1, title: 'editor' + i })))
  assert.equal(results.filter(r => r.details.conflict).length, 1)
  assert.equal((await a.listSkillTitles())[0].rev, 2)
  const other = await fixture(world, { world_key: 'other', queen_epoch: 'another', memory_policy: 'inherit' })
  assert.deepEqual(await (await openDocuments(other.bridge)).listSkillTitles(), [])
  await assert.rejects(a.listSkillTitles())
})

test('takeover uses exact ticks, free query defaults can be priced, conditional arguments stay strict', async () => {
  const {bridge,dir,session} = await fixture()
  const tools = byName({bridge})
  const args = {order_type:'march',scope:{unit_refs:['u1']},destination:{rally_ref:'r1'},takeover_ticks:37}
  const [order] = await Promise.all([respond(dir),tools.order_force.execute('control',args)])
  assert.equal(order.start_tick,session.tick)
  assert.equal(BigInt(order.end_tick)-BigInt(order.start_tick),200n+37n)
  assert.equal(order.args.takeover_ticks,37)
  assert.equal(order.expires_tick,order.end_tick)
  const travel = {order_type:'march',scope:args.scope,destination:args.destination}
  const [march] = await Promise.all([respond(dir),tools.order_force.execute('ordinary',travel)])
  assert.equal(BigInt(march.expires_tick)-BigInt(session.tick),6200n)
  assert(!('start_tick' in march) && !('end_tick' in march))
  const [letter] = await Promise.all([respond(dir),tools.order_force.execute('letter',{...travel,delivery_mode:'deliver_only'})])
  assert.equal(BigInt(letter.expires_tick)-BigInt(session.tick),200n)
  for (const bad of [{takeover_ticks:1201},{scope:{unit_refs:['u','v']}},{delivery_mode:'deliver_only'}])
    assert.throws(()=>tools.order_force.prepareArguments({...args,...bad}))
  const [query,response] = await Promise.all([respond(dir,{charged_e:'120000'}),tools.get_units.execute('units',{})])
  assert.equal(query.cap_e,'2160000')
  assert.equal(response.details.charged_e,'120000')
  bridge.capE='150000'
  const [limited] = await Promise.all([respond(dir),tools.get_units.execute('capped',{})])
  assert.equal(limited.cap_e,'150000')
  const snapshot=await readJson(join(dir,'state.json'))
  await writeFile(join(dir,'state.json'), JSON.stringify({...snapshot,query_caps_e:{get_units:'120000'}}))
  const [repriced] = await Promise.all([respond(dir),tools.get_units.execute('repriced',{})])
  assert.equal(repriced.cap_e,'120000')
  bridge.capE='90000'
  const [lower] = await Promise.all([respond(dir),tools.get_units.execute('lower',{})])
  assert.equal(lower.cap_e,'90000')
  assert.throws(()=>tools.manage_force.prepareArguments({action:'select_snapshot'}))
  const aim = {kind:'XZ',x:-32,z:-16,range_min:-64,range_max:0}
  const shot = {shooters:['u1'],aim,max_rounds:1}
  assert.deepEqual(tools.bombard_point.prepareArguments(shot),shot)
  assert.throws(()=>tools.bombard_point.prepareArguments({...shot,aim:{...aim,range_max:-64}}))
  assert.deepEqual(tools.read_intel.prepareArguments({mode:'mental_domain'}),{mode:'mental_domain'})
})

test('no delivery on missing PNG, bad digest, bad CRC or failed image model, actual bill stays visible', async () => {
  const {bridge,dir} = await fixture()
  const {createHash} = await import('node:crypto')
  const args = {image_id:'bad_image'}
  const meta = {...args,image_path_token:args.image_id,mime:'image/png',width:1,height:1,captured_tick:'2'}
  const path = join(dir,'images',args.image_id+'.png')
  for (const problem of ['missing','digest','crc','model','empty']) {
    const data = Buffer.from(png,'base64')
    if (problem==='crc') data[30] ^= 1
    if (problem!=='missing') await writeFile(path,data)
    meta.sha256 = problem==='digest' ? '0'.repeat(64) : createHash('sha256').update(data).digest('hex')
    let calls = 0
    bridge.request = async ()=>({accepted:true,delivered:true,charged_e:problem==='model'?'0':'960000',charged_b:'0',private_result:meta})
    const tool = byName({bridge,describeImage:async()=>{ calls++; if (problem==='empty') return ''; throw Error() }}).read_image
    const {details,content} = await tool.execute('test',args)
    assert.equal(details.accepted,false)
    assert.equal(details.delivered,false)
    assert.equal(details.error,'not_available')
    assert.equal(details.charged_e,problem==='model'?'0':'960000')
    assert.equal(content.length,1)
    assert.equal(calls,['model','empty'].includes(problem)?1:0)
  }
})

test('orphan locks require review, precommit failures leave no scratch file', async () => {
  const {bridge,dir} = await fixture()
  const documents = await openDocuments(bridge)
  const {doc_id} = await documents.execute('doc_write',{mode:'create',section:'s',body:'b'})
  const lock = join(documents.dir,doc_id+'.json.lock')
  await publish(lock,{pid:99999999,timestamp:1})
  const tool = byName({bridge,documents}).doc_organize
  const {details} = await tool.execute('edit',{doc_id,expected_rev:1,title:'two'})
  assert.equal(details.error,'pending_review')
  assert.match(details.hint,/99999999/)
  assert.equal((await readJson(lock)).timestamp,1)
  const path = join(dir,'uncommitted.json')
  await assert.rejects(publish(path,{},undefined,async()=>{throw Error('session_changed')}))
  assert(!(await readdir(dir)).some(f=>f.startsWith('uncommitted')))
})

test('specific_blocks validates exact IDs and tags before submitting either destructive action', async () => {
  const { bridge, dir } = await fixture()
  const { edit_behavior } = byName({bridge})
  for (const id of ['breach_path','bombard_wall']) {
    const trial = params => ({action:'unit_rule',unit_ref:'u1',rules:[{priority:1,
      conditions:[{id:'always',params:{}}],actions:[{id,params}]}]})
    const specific = target_blocks => ({target_preference:'specific_blocks',target_blocks})
    const selectors = ['create:andesite_casing','#forge:ores','minecraft:iron_ore']
    const allowed = trial(specific(selectors))
    assert.deepEqual(edit_behavior.prepareArguments(allowed),allowed)
    const [sent] = await Promise.all([respond(dir),edit_behavior.execute(id,allowed)])
    assert.deepEqual(sent.args,allowed)
    for (const target_preference of ['visible_containers_or_beds','blocking_only']) {
      assert.doesNotThrow(() => edit_behavior.prepareArguments(trial({target_preference})))
      assert.doesNotThrow(() => edit_behavior.prepareArguments(trial({target_preference,target_blocks:[]})))
    }
    assert.doesNotThrow(() => edit_behavior.prepareArguments(trial(specific(Array(16).fill('a:'+'b'.repeat(126))))))
    for (const bad of [{target_preference:'specific_blocks'}, specific([]),specific(['UPPER:id']),specific(['bad id']),
      specific(['#forge:']),specific(['a:'+'b'.repeat(127)]),specific(['#forge:ores/.. x']),specific([1]),
      specific(Array(17).fill('a:b')),{target_blocks:selectors},{target_preference:'blocking_only',target_blocks:selectors},
      {target_preference:'visible_containers_or_beds',target_blocks:selectors}]) {
      assert.throws(() => edit_behavior.prepareArguments(trial(bad)),{code:'INVALID_ARGUMENT'})
      const {details} = await edit_behavior.execute('rejected',trial(bad))
      assert.equal(details.error,'invalid_request')
      assert.equal(details.public_result.reason,'INVALID_ARGUMENT')
      assert.equal(details.charged_b,'0')
      assert.equal(details.charged_e,'0')
    }
  }
})

test('Pi rejects invalid conditional branches before dispatch', async () => {
  const {branches} = await import('./contract-cases.mjs')
  const tools = byName({})
  for (const [op,good,...bad] of branches) {
    assert.deepEqual(tools[op].prepareArguments(good),good)
    for (const args of bad) {
      assert.throws(()=>tools[op].prepareArguments(args),{code:'INVALID_ARGUMENT'})
      const {details} = await tools[op].execute('bad',args)
      assert.equal(details.error,'invalid_request')
      assert.equal(details.charged_e,'0')
      assert.equal(details.charged_b,'0')
    }
  }
  const errors = loadManifest().tools.find(t=>t.op==='get_units').public_errors
  assert(errors.includes('heat_limit') && errors.includes('pending_review'))
})

test('local principal uses exact amounts even at zero treasury, explicit zero stays zero', async () => {
  const {bridge,dir} = await fixture()
  const state = await readJson(join(dir,'state.json'))
  const tool = byName({bridge}).transfer_biomass
  const transfers = [{from:'m1',to:'m2',amount_b:'9007199254740993'},{from:'m2',to:'vault',amount_b:'7'}]
  for (const vault_b of ['0','1','9007199254740999']) {
    await publish(join(dir,'state.json'),{...state,balance:{...state.balance,vault_b,vault_reserved_b:'0'}})
    for (const cap of [undefined,'0','1','9007199254741000','9007199254741001']) {
      bridge.capB = cap
      const [request] = await Promise.all([respond(dir),tool.execute(vault_b+'-'+cap,{transfers})])
      assert.equal(request.cap_b,cap==='0'||cap==='1'?cap:'9007199254741000')
    }
  }
})

test('read_image precommit refusal does not read the file, postcommit loss keeps the bill', async () => {
  const {dir,bridge} = await fixture()
  const read = byName({bridge,supportsImages:true}).read_image
  const args = {image_id:'image_1'}
  let reads = 0
  const image = bridge.image.bind(bridge)
  bridge.image = async (...a) => { reads++; return image(...a) }
  const [,denied] = await Promise.all([respond(dir,{accepted:false,delivered:false,error:'not_available',
    charged_e:'0',heat_delta:0}),read.execute('before',args)])
  assert.equal(reads,0)
  assert.equal(denied.details.charged_e,'0')
  assert.equal(denied.details.heat_delta,0)
  assert.equal(denied.details.delivered,false)
  const {rename} = await import('node:fs/promises')
  bridge.image = async (...a) => {
    await rename(join(dir,'images','image_1.png'),join(dir,'images','lost.png'))
    return image(...a)
  }
  const [,lost] = await Promise.all([respond(dir,{delivered:true,heat_delta:4}),read.execute('after',args)])
  assert.equal(lost.details.charged_e,'960000')
  assert.equal(lost.details.heat_delta,4)
  assert.equal(lost.details.error,'not_available')
  assert(!lost.details.accepted && !lost.details.delivered && lost.content.length===1)
})

test('order replays normalize rejected member references', async () => {
  const {bridge,dir} = await fixture()
  const [,r] = await Promise.all([respond(dir,{private_result:{rejected:[{ref:'u1'},{unit_ref:'u2'}]}}),
    byName({bridge}).order_force.execute('order',{order_type:'guard',scope:{team_ref:'t'}})])
  assert.deepEqual(r.details.private_result.rejected,[{unit_ref:'u1'},{unit_ref:'u2'}])
})

test('bridge registers a possible effect before inbox rename and fails closed on cursor write error', async () => {
  const {bridge,dir} = await fixture()
  const calls = []
  const tools = byName({bridge,beforeEffect:async(spec,id)=>{
    calls.push([spec.op,id,(await readdir(join(dir,'inbox'))).map(f=>f.split('.').at(-1))])
    if (id==='blocked') throw new Error('not_available')
  }})
  await tools.read_image.execute('unsupported',{image_id:'i'})
  assert.deepEqual(calls,[])
  const args = {transfers:[{from:'m1',to:'m2',amount_b:'1'}]}
  const blocked = await tools.transfer_biomass.execute('blocked',args)
  assert(!blocked.details.accepted)
  assert.equal(blocked.details.charged_b,'0')
  assert.deepEqual(await readdir(join(dir,'inbox')),[])
  await Promise.all([respond(dir),tools.transfer_biomass.execute('registered',args)])
  assert.deepEqual(calls,[['transfer_biomass','blocked',['tmp']],['transfer_biomass','registered',['tmp']]])
})
