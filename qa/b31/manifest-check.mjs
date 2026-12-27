// Offline contract check. The schema subset is checked even in a source-only checkout.
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {createRequire} from 'node:module'

const source = readFileSync(new URL('../../shared/tools-manifest.json', import.meta.url))
assert(source.length < 55000, source.length + ' bytes')
const manifest = JSON.parse(new TextDecoder('utf-8', {fatal: true}).decode(source))
const depth = x => x && typeof x === 'object' ? 1 + Math.max(0,...Object.values(x).map(depth)) : 0
assert(depth(manifest) <= 13)
console.log('Manifest size OK:', source.length, 'bytes, depth',depth(manifest))
const errors = [
  'invalid_request', 'capability_unavailable', 'renderer_unavailable', 'not_available',
  'stale_order', 'budget_limit', 'protected_target', 'heat_limit', 'pending_review'
]
const groups = {
  A: ['catalog', 'balance', 'schedule_wakeup', 'vent_heat'],
  B: ['doc_list', 'doc_read', 'doc_write', 'doc_search', 'doc_organize', 'doc_archive', 'math_sandbox'],
  C: ['get_units', 'query_units', 'read_intel', 'observe_unit', 'capture_image', 'list_images', 'read_image'],
  D: ['query_minds', 'transfer_biomass', 'set_mind_rule', 'assign_research', 'support_mind'],
  E: ['manage_direct', 'manage_force', 'order_force', 'bombard_point', 'order_status'],
  F: ['deploy_and_produce', 'edit_behavior', 'tune_mutation']
}
const names = Object.values(groups).flat()
const uniqueStrings = list => Array.isArray(list) && list.every(v => typeof v === 'string' && v.trim())
  && new Set(list).size === list.length
const object = v => v !== null && typeof v === 'object' && !Array.isArray(v)
const keywords = new Set([
  'type', 'enum', 'const', 'properties', 'additionalProperties', 'required', 'maxLength', 'minLength',
  'items', 'uniqueItems', 'maxItems', 'minItems', 'minimum', 'maximum', 'exclusiveMinimum', 'pattern',
  'anyOf', 'allOf', 'oneOf', 'if', 'then', 'else', 'not', 'maxProperties', 'propertyNames'
])

// Only acyclic, tool-local definitions. No remote reference or ignored sibling constraint.
function expand({definitions = {},...root}) {
  const seen = new Set()
  function visit(x, stack = []) {
    if (Array.isArray(x)) return x.map(child => visit(child, stack))
    if (!object(x)) return x
    if ('$ref' in x) {
      const name = /^#\/definitions\/(\w+)$/.exec(x.$ref)?.[1]
      assert(name && Object.hasOwn(definitions,name) && !stack.includes(name) && Object.keys(x).length === 1,x.$ref)
      seen.add(name)
      return visit(definitions[name],[...stack,name])
    }
    return Object.fromEntries(Object.entries(x).map(([key,value]) => [key,visit(value,stack)]))
  }
  const result = visit(root)
  assert.deepEqual(seen,new Set(Object.keys(definitions)))
  return result
}
// Reject typos and unconstrained, malformed or contradictory shapes in our Draft 7 subset.
function checkSchema(s, path, parentKeys, parentProps) {
  assert(object(s) && Object.keys(s).length > 0, path)
  for (const k of Object.keys(s)) assert(keywords.has(k), path + '.' + k)
  if ('type' in s) assert(['object', 'array', 'string', 'integer', 'number', 'boolean'].includes(s.type), path)
  if ('enum' in s) assert(uniqueStrings(s.enum) && s.enum.length && (!('type' in s) || s.type === 'string'), path)
  if ('const' in s) assert(['string','boolean'].includes(typeof s.const), path)
  if ('pattern' in s) {
    assert.equal(typeof s.pattern, 'string', path)
    new RegExp(s.pattern, 'u')
  }
  for (const key of ['minLength', 'maxLength', 'minItems', 'maxItems']) {
    if (key in s) assert(Number.isSafeInteger(s[key]) && s[key] >= 0, path)
  }
  for (const key of ['minimum', 'maximum', 'exclusiveMinimum']) {
    if (key in s) assert(Number.isFinite(s[key]), path)
  }
  for (const [min, max] of [['minimum','maximum'], ['minLength','maxLength'], ['minItems','maxItems']]) {
    if (min in s && max in s) assert(s[min] <= s[max], path)
  }
  if ('uniqueItems' in s) assert.equal(typeof s.uniqueItems, 'boolean', path)
  if (s.type === 'array' || 'items' in s) checkSchema(s.items, path + '[]')
  if (object(s.additionalProperties)) {
    assert.equal(path, 'math_sandbox.inputs')
    assert.equal(s.maxProperties, 32)
    checkSchema(s.propertyNames, path + '.key')
    checkSchema(s.additionalProperties, path + '.value')
  } else if ('additionalProperties' in s) assert.equal(typeof s.additionalProperties, 'boolean', path)
  if (s.type === 'object' && !object(s.additionalProperties) && s.additionalProperties !== true) {
    assert.equal(s.additionalProperties, false, path)
    assert(object(s.properties) && uniqueStrings(s.required ?? []), path)
  }
  const props = (s.type === 'object' || s.additionalProperties === false) && s.properties ? s.properties : parentProps
  const keys = props ? Object.keys(props) : parentKeys
  if ('properties' in s) {
    assert(object(s.properties), path)
    for (const [key, child] of Object.entries(s.properties)) {
      assert(keys?.includes(key), path + '.' + key)
      if (child !== false) checkSchema(child, path + '.' + key, undefined, props?.[key]?.properties)
    }
  }
  if ('required' in s) assert(uniqueStrings(s.required) && s.required.every(k => keys?.includes(k)), path)
  for (const kind of ['oneOf', 'allOf', 'anyOf']) {
    if (!(kind in s)) continue
    assert(Array.isArray(s[kind]) && s[kind].length, path)
    for (const child of s[kind]) checkSchema(child, path + '.' + kind, keys, props)
  }
  assert.equal('if' in s, 'then' in s, path)
  if ('else' in s) assert('if' in s, path)
  for (const key of ['if', 'then', 'else', 'not']) if (key in s) checkSchema(s[key], path + '.' + key, keys, props)
}

assert.equal(manifest.schema, 1)
assert.equal(manifest.version, '0.2.0')
const text = path => readFileSync(new URL('../../' + path, import.meta.url), 'utf8')
assert.equal(JSON.parse(text('agent/package.json')).version, manifest.version)
assert.equal(text('build.gradle').match(/^version = '([^']+)'/m)?.[1], manifest.version)
assert.equal(text('src/main/resources/META-INF/mods.toml').match(/^version="([^"]+)"/m)?.[1], manifest.version)
const documented = text('docs/B3.1-architecture.md').split(/\r?\n/).filter(line => /^\| [A-F] \| `/.test(line))
assert.deepEqual(documented.map(line => line.split('`')[1]), manifest.tools.map(t => t.op))
const settings = text('docs/matriarchwill-common.toml').split(/\r?\n/)
  .filter(line => line && !line.startsWith('#')).map(line => line.split(' = '))
const rows = text('docs/SERVER-ADMIN-GUIDE.md').split(/\r?\n/)
  .filter(line => line.startsWith('| `') && line.includes('` | `'))
  .map(line => [line.split('`')[1], line.split('`')[3]])
assert.equal(settings.length,132)
assert.equal(new Set(settings.map(([name])=>name)).size,132)
assert.deepEqual(settings,rows,'TOML and admin table differ in keys, order or defaults')
for (const file of ['README.md','CONTRIBUTING.md']) {
  const guide = text(file)
  for (const item of ['31 项工具','132','docs/matriarchwill-common.toml','docs/SERVER-ADMIN-GUIDE.md',
    'shared/tools-manifest.json','blind_species_discovery','cost_organ_sinker','cost_organ_sinker_e'])
    assert(guide.includes(item),file+' missing '+item)
}
console.log('Governance OK: 132/132 ordered TOML keys and defaults, README and contributor links')
const mixins = new Set()
let injections = 0
for (const [domain, count] of Object.entries({perception:2,hatch:6,fire:7,natural:4,evolution:1})) {
  const config = JSON.parse(text('src/main/resources/matriarchwill.' + domain + '.mixins.json'))
  assert.equal(config.plugin, 'dev.matriarchwill.forge.HookCheck')
  assert.equal(config.mixins.length, count)
  for (const name of config.mixins) {
    const file = 'src/main/java/' + config.package.replaceAll('.', '/') + '/' + name + '.java'
    assert(!mixins.has(file))
    mixins.add(file)
    injections += text(file).match(/@(Inject|Redirect|ModifyArg|ModifyVariable)\s*\(/g)?.length ?? 0
  }
}
assert.equal(mixins.size,20)
assert.equal(injections,90)
for (const file of ['README.md','docs/B3.1-architecture.md']) {
  assert(text(file).includes('20 个 Mixin 类、90 个注入声明'),file)
}
console.log('Mixin OK: 5 configs, 20 classes and 90 injection declarations')
assert.equal(manifest.fixed_point_scale, 120000)
assert.deepEqual(manifest.public_errors, errors)
assert.equal(manifest.tools.length, 31)
assert.equal(manifest.tools.filter(t => t.layer === 'java_bridge').length, 24)
const vent = manifest.tools.find(t => t.op === 'vent_heat')
assert(vent.mutates_state && vent.pricing_mode === 'free')
assert.deepEqual(vent.parameters.properties.action.enum, ['open', 'close', 'status'])
assert.deepEqual(vent.parameters.required, ['action'])
const deploy = manifest.tools.find(t => t.op === 'deploy_and_produce').parameters
const support = manifest.tools.find(t => t.op === 'support_mind').parameters.properties.params
assert.deepEqual(support.properties.variant,deploy.properties.variant)
for (const schema of [deploy,support]) {
  const patterns = JSON.stringify(schema).match(/"pattern":"[^"]+"/g)
  for (const pattern of patterns) assert(!pattern.includes('spore:'),'species-specific pattern '+pattern)
}
assert.deepEqual(deploy.required, ['action'])
assert(deploy.properties.action.enum.includes('recycle_organ') && deploy.properties.unit_ref)
assert.deepEqual(deploy.properties.count, {type: 'integer', minimum: 1, maximum: 32})
const blocks = manifest.tools.find(t => t.op === 'edit_behavior').parameters.definitions
const filters = blocks.targets
assert.deepEqual(blocks.actions.anyOf.filter(b => b.properties.params.allOf?.some(s => s.$ref === '#/definitions/targets'))
  .map(b => b.properties.id.const),['breach_path','bombard_wall'])
assert.deepEqual(filters.properties.target_preference.enum,['blocking_only','visible_containers_or_beds','specific_blocks'])
assert.deepEqual(filters.properties.target_blocks,{type:'array',maxItems:16,items:{
  type:'string',maxLength:128,pattern:'^#?[a-z0-9_.-]+:[a-z0-9_./-]+$'}})
assert.equal(filters.if.properties.target_preference.const,'specific_blocks')
assert.deepEqual(filters.then.required,['target_blocks'])
assert.equal(filters.then.properties.target_blocks.minItems,1)
assert.equal(filters.else.properties.target_blocks.maxItems,0)
const actual = manifest.tools.map(t => t.op)
assert(uniqueStrings(actual), 'duplicate or empty op')
assert.deepEqual(actual.toSorted(), names.toSorted())
assert.doesNotMatch(JSON.stringify(manifest), /[A-Za-z]:[\\/]|\/(?:home|Users)\/|sk-[A-Za-z0-9_-]{16,}/i)
const allErrors = new Set()
const standard = ['invalid_request','capability_unavailable','not_available']
const query = [...standard,'stale_order']
const paid = [...query,'budget_limit','heat_limit','pending_review']
const allowed = new Map()
function expectErrors(ops,codes) {
  for (const op of ops.split(' ')) {
    assert(!allowed.has(op),op)
    allowed.set(op,new Set(codes))
  }
}
expectErrors('doc_list doc_read doc_search',standard)
expectErrors('catalog balance schedule_wakeup observe_unit list_images query_minds',query)
expectErrors('vent_heat',[...standard,'pending_review'])
expectErrors('doc_write doc_organize doc_archive',[...query,'budget_limit','pending_review'])
expectErrors('math_sandbox',['invalid_request','not_available','budget_limit','pending_review'])
expectErrors('capture_image',[...query,'renderer_unavailable'])
expectErrors('read_image',[...paid,'renderer_unavailable'])
expectErrors('order_status',[...query,'pending_review'])
expectErrors('get_units query_units read_intel transfer_biomass set_mind_rule assign_research manage_direct manage_force tune_mutation',paid)
expectErrors('support_mind order_force bombard_point deploy_and_produce edit_behavior',[...paid,'protected_target'])
assert.equal(allowed.size,31)
for (const t of manifest.tools) {
  const op = t.op
  assert(groups[t.group]?.includes(op), op)
  assert.equal(t.layer, op === 'math_sandbox' ? 'node_local' : t.group === 'B' ? 'node_local_docs' : 'java_bridge', op)
  assert.equal(t.requires_renderer, ['capture_image', 'read_image'].includes(op), op)
  assert.equal(t.requires_queen, true, op)
  assert.equal(typeof t.mutates_state, 'boolean', op)
  for (const key of ['description', 'pricing_mode']) assert(typeof t[key] === 'string' && t[key].trim(), op)
  for (const cost of [t.default_cost_e, t.default_cost_b]) {
    assert(Number.isFinite(cost) && cost >= 0, op)
    if (t.group === 'B' || t.pricing_mode === 'free') assert.equal(cost, 0, op)
  }
  assert(uniqueStrings(t.merged_legacy_ops) && (t.merged_legacy_ops.length || op === 'math_sandbox'), op)
  assert(uniqueStrings(t.public_errors) && t.public_errors.includes('invalid_request'), op)
  assert.deepEqual(new Set(t.public_errors),allowed.get(op),op)
  for (const code of t.public_errors) {
    assert(errors.includes(code), op)
    allErrors.add(code)
  }
  if (t.requires_renderer) assert(t.public_errors.includes('renderer_unavailable'), op)
  assert.equal(t.parameters.type, 'object', op)
  assert.equal(t.parameters.additionalProperties, false, op)
  checkSchema(expand(t.parameters), op)
}
assert.deepEqual(allErrors, new Set(errors))
assert.equal(new Set(manifest.tools.flatMap(t => t.merged_legacy_ops)).size, 76, 'legacy coverage')
console.log('Manifest OK: 31/31 tools, A–F 4/7/7/5/5/3, 24 bridge + 7 local, 9/9 errors')

// Exercise the exact local validator used by Pi, without downloading anything in CI.
const requireAgent = createRequire(new URL('../../agent/package.json', import.meta.url))
let compile
try {
  compile = requireAgent('typebox/schema').Compile
} catch (e) {
  if (e.code !== 'MODULE_NOT_FOUND') throw e
}
if (compile) {
  const examples = {
    catalog: {}, balance: {}, schedule_wakeup: {action: 'set', wake_tick: '9223372036854775807'},
    vent_heat: {action: 'open', reason: 'cooling'}, doc_list: {category: 'skill'}, doc_read: {doc_id: 'd1'},
    doc_write: {mode: 'create', section: 'S', body: 'text'}, doc_search: {query: 'a'},
    doc_organize: {doc_id: 'd1', expected_rev: 1, tags: []},
    doc_archive: {doc_id: 'd1', expected_rev: 1, action: 'restore'},
    math_sandbox: {action: 'eval', expression: 'x[0]', inputs: {x:[1]}}, get_units: {}, query_units: {unit_refs: ['u1']}, read_intel: {mode: 'events'},
    observe_unit: {unit_ref: 'u1'}, capture_image: {unit_ref: 'u1'}, list_images: {}, read_image: {image_id: 'i1'},
    query_minds: {}, transfer_biomass: {transfers: [{from: 'vault', to: 'n1', amount_b: '2160000'}]},
    set_mind_rule: {action: 'list', node_ref: 'n1'}, assign_research: {action: 'assign', node_ref: 'n1'},
    support_mind: {node_ref: 'n1', ability: 'observe_pulse', params: {}}, manage_direct: {action: 'list'},
    manage_force: {action: 'set_rally', pos: {x: 1, y: 0, z: 3}},
    order_force: {order_type: 'guard', scope: {team_ref: 't1'}},
    bombard_point: {shooters: ['u1'], aim: {kind: 'XZ', x: 0, z: -6, range_min: -64, range_max: 0}, max_rounds: 1},
    order_status: {action: 'status'}, deploy_and_produce: {action: 'queue_list', placement: {mode: 'program'}},
    edit_behavior: {action: 'list_blocks'},
    tune_mutation: {action: 'quote', node_ref: 'n1', source_species: 'spore:inf_human', target_species: 'spore:knight', level: 5}
  }
  const invalid = {
    vent_heat: {action: 'toggle'}, catalog: {limit: 51}, schedule_wakeup: {wake_tick: '9223372036854775808'},
    doc_write: {mode: 'append', doc_id: 'd1'}, query_units: {unit_refs: Array.from({length: 21}, (_, i) => 'u' + i)},
    read_intel: {limit: 21}, transfer_biomass: {transfers: [{from: 'vault', to: 'n1', amount_b: 1}]},
    order_force: {scope: {team_ref: 't1', snapshot_id: 's1'}}, bombard_point: {aim: {kind: 'XZ', x: 1, y: 2, z: 3}},
    tune_mutation: {level: 6}
  }
  for (const t of manifest.tools) {
    const schema = compile(t.parameters)
    const example = examples[t.op]
    assert(schema.Check(example), t.op + ' rejected valid args')
    assert(!schema.Check({...example, session_epoch: 'e1'}), t.op + ' accepted bridge fields')
    if (invalid[t.op]) assert(!schema.Check({...example, ...invalid[t.op]}), t.op + ' accepted invalid args')
  }
  const byName = op => compile(manifest.tools.find(t => t.op === op).parameters)
  const ruleLimit = byName('set_mind_rule')
  for (const below_b of ['0','00','1','01','1000','9223372036854775806','9223372036854775807',
      '9223372036854775808','9223372036900000000','9999999999999999999','10000000000000000000']) {
    const input = {action:'upsert',node_ref:'n1',rule_kind:'low_balance_alert',condition:{below_b}}
    assert.equal(ruleLimit.Check(input),/^[1-9][0-9]*$/.test(below_b) && BigInt(below_b)<=9223372036854775807n,below_b)
  }
  const {branches,builtins} = await import('../../agent/test/contract-cases.mjs')
  const defaults = text('src/main/java/dev/matriarchwill/behavior/DefaultBehaviorBlocks.java')
  for (const [side,count] of [['conditions',16],['actions',12]]) {
    const pattern = side === 'conditions' ? /(?:condition\(r,|new Condition\()"([a-z_]+)"/g : /action\(r,"([a-z_]+)"/g
    const expected = Array.from(defaults.matchAll(pattern),m => m[1])
    assert.equal(expected.length,count)
    assert.deepEqual(Object.keys(builtins[side]).sort(),expected.sort())
    const names = blocks[side].anyOf.flatMap(({properties:{id}}) => id.enum ?? (id.const ? [id.const] : []))
    if (side === 'conditions') expected.push('self_hp_ratio_lt')
    assert.deepEqual(names.sort(),expected.sort())
  }
  console.log('Behavior and public error sets OK: 16 IF + 12 THEN, 31 tools')
  for (const [op,good,...bad] of branches) {
    const validator = byName(op)
    assert(validator.Check(good), op+' '+JSON.stringify(good))
    for (const args of bad) assert(!validator.Check(args),op+' '+JSON.stringify(args))
  }
  for (const error of ['heat_limit','pending_review'])
    assert(manifest.tools.find(t=>t.op==='get_units').public_errors.includes(error))
  console.log('Conditional cases OK:',branches.length,'branches and',branches.reduce((n,b)=>n+b.length-2,0),'rejections')
  for (const [kind, axes] of [['XZ',{x:0,z:2}], ['XY',{x:-2,y:-64}], ['YZ',{y:-8,z:-7}]]) {
    const valid = aim => byName('bombard_point').Check({...examples.bombard_point, aim:{kind,...axes,...aim}})
    assert(valid({range_min:-64,range_max:-1}) && !valid({}) && !valid({range_max:1}) && !valid({range_min:0}))
  }
  const xyz = {kind:'XYZ',x:0,y:-64,z:0}
  for (const range of [{range_min:-1},{range_max:1}])
    assert(!byName('bombard_point').Check({...examples.bombard_point,aim:{...xyz,...range}}))
  const order = {order_type:'march',scope:{unit_refs:['u']},destination:{rally_ref:'r'}}
  const command = byName('order_force')
  assert(!command.Check({order_type:'march',scope:order.scope}))
  for (const takeover_ticks of [0,1,37,1200,1201,1.5])
    assert.equal(command.Check({...order,takeover_ticks}), [1,37,1200].includes(takeover_ticks))
  assert(!command.Check({...order,takeover_ticks:1,delivery_mode:'deliver_only'}))
  assert(!command.Check({...order,takeover_ticks:1,scope:{unit_refs:['u','v']}}))
  const force = byName('manage_force')
  for (const action of ['select_snapshot','create_team']) {
    const area = {center:{x:-1,y:0,z:0},radius:1}
    assert(!force.Check({action}) && force.Check({action,area}) && force.Check({action,unit_refs:['u']}))
    assert(!force.Check({action,area,unit_refs:['u']}))
  }
  assert(byName('read_intel').Check({mode:'mental_domain'}))
  assert(deploy.properties.kind.enum.includes('sinker'))
  const local = compile(expand(manifest.tools.find(t=>t.op==='set_mind_rule').parameters).properties.contingency_action)
  for (const count of [0,1,10,11]) assert.equal(local.Check({kind:'local_reinforce',species:'spore:knight',count}), count===1||count===10)
  const rule = byName('edit_behavior')
  for (const id of ['breach_path','bombard_wall']) {
    const valid = params => rule.Check({action:'unit_rule', unit_ref:'u1', rules:[
      {priority:0,conditions:[{id:'always',params:{}}],actions:[{id,params}]}
    ]})
    const blocks = {target_preference:'specific_blocks',target_blocks:['create:andesite_casing','#forge:ores']}
    assert(valid(blocks) && valid({}) && valid({target_preference:'visible_containers_or_beds'}))
    assert(!valid({target_preference:'specific_blocks'}) && !valid({target_blocks:['minecraft:iron_ore']}))
    for (const target_blocks of [[], Array(17).fill('minecraft:iron_ore'), ['#forge:'], ['No:Caps'], ['x:'+ 'a'.repeat(127)]])
      assert(!valid({...blocks,target_blocks}))
    assert(valid({...blocks,target_blocks:Array(16).fill('x:'+ 'a'.repeat(126))}))
    assert(!valid({...blocks,target_preference:'blocking_only'}))
  }
  console.log('Specific block filters OK: both actions, IDs, tags, 1–16 and 128 characters')
  const mutation = byName('tune_mutation')
  const withdraw = {action:'withdraw',node_ref:'n1',batch_id:'b1'}
  assert(mutation.Check(withdraw) && !mutation.Check({...withdraw,level:1}))
  assert(!mutation.Check({...examples.tune_mutation,template_ver:1}))
  assert(mutation.Check({...examples.tune_mutation,template_id:'t1',template_ver:1}))
  assert(!mutation.Check({...examples.tune_mutation,batch_id:'b1'}))
  const production = compile(deploy)
  const make = {action:'produce', species:'spore:sieger', placement:{mode:'program'}}
  for (const count of [1,20,32]) assert(production.Check({...make,count}))
  for (const count of [0,33,1.5]) assert(!production.Check({...make,count}))
  for (const args of [{action:'recycle_organ',unit_ref:'u1'}, {action:'queue_list'},
    {action:'queue_cancel',queue_id:'q1'}, {action:'queue_reorder',queue_id:'q1',new_priority:0}]) {
    assert(production.Check(args) && production.Check({...args,placement:make.placement}))
    assert(!production.Check({...args,placement:{mode:'exact',pos:{x:0,y:1,z:0}}}))
  }
  assert(!production.Check({action:'recycle_organ'}) && !production.Check({action:'deploy_organ',kind:'cradle'}))
  console.log('Production OK: count 1/20/32, queue and recycle placement rules')
  console.log('Pi TypeBox OK: 31 valid payloads, 31 unknown fields and conditional boundaries checked')
} else {
  console.log('Pi TypeBox not installed. Only the offline manifest/schema checks ran.')
}
