import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {readDeskPanels,describe} from './panels.mjs'
const read=f=>readFileSync(new URL(f,import.meta.url),'utf8').replaceAll('\r\n','\n')
const sample=readDeskPanels(read('sample-replay.jsonl'))
const lines=describe(sample).flat().join(' ')
assert.equal(describe(sample).length,8)
const review=describe({transfers:[{...sample.transfers[0],status:'pending_review'}]}).flat().join(' ')
assert(review.includes('待复核')&&!review.includes('守恒'))
for (const text of ['在途 1 笔','中继 3 座','路损 0.09','已抵达','已截断','退回 0.455','最近上交']) assert(lines.includes(text),text)
const hidden='b34b1436-4c87-4e28-b477-52dc32ea32c4'
const forged=readDeskPanels({panels:{transfers:[{transfer_id:hidden,from:hidden,to:'vault',relay_node_refs:['m1',hidden,'private_docs'],
  pos:{x:12345,z:54321},source_x:12345,uuid:hidden,secret:'unsafe'}]}})
assert.deepEqual(forged.transfers,[{to:'vault',relay_node_refs:['m1']}])
for (const label of ['孵化槽 8 / 8','队列 12','摇篮生效 3','休眠 1','维护 3 精力/分','返还 48 质','释放 1 精力/分'])
  assert(lines.includes(label),label)
const reduced=readDeskPanels({panels:{balance:{active_hatch_slots:10,max_hatch_slots:6,refunded_b:'12000',suspended_cradles:2}}})
assert(describe(reduced).flat().join(' ').includes('孵化槽 10 / 6'))
assert(describe(reduced).flat().join(' ').includes('返还 0.1 质'))
for(const term of ['120','open','原版 6','守恒','m1','bombard_point','observed 2','guard','v1','GovernanceRegistry','vent_heat'])assert(lines.includes(term),term)
assert(describe({...sample,transfers:[{vault_delta_b:'8',mind_delta_b:'-7'}]}).flat().join('').includes('差额异常'))
let current=sample
const names=JSON.parse(read('../shared/tools-manifest.json')).tools.map(t=>t.op)
assert.equal(new Set(names).size,30)
assert(names.includes('vent_heat'))
assert(read('母皇意志-观察台.html').includes('const browserOps='+JSON.stringify(names)))
for(const op of names){
  current=readDeskPanels(JSON.stringify({op,tick:20}),current)
  assert.equal(current.tools.at(-1).op,op)
}
assert.equal(current.minds[0].node_ref,'m1')
const secret='SENSITIVE_DO_NOT_RENDER'
const attack={apiKey:secret,Authorization:secret,'x-opencode-session':secret,private_result:{tick:888},skill:secret,body:secret,uuid:'deadbeef-cafe-4aba-babe-000000000000',images:['images/raw.png'],path:'private_docs/foo'}
const poison={...attack,panels:{...attack,production:{unit_ref:secret,refunded_b:secret,private_result:secret},minds:[{...attack,node_ref:attack.uuid}],tools:[{...attack,op:'sk-secret-token'},{op:'unauthorized_text'},{op:'doc_read',result:attack}],orders:[{order_id:'private_docs/foo'}]}}
const result=readDeskPanels(JSON.stringify(poison))
assert.doesNotMatch(JSON.stringify([result,describe(result)]),/unauthorized_text|SENSITIVE|deadbeef|images|private_docs|888|sk-secret|apiKey|Authorization|opencode-session|private_result|skill|body/i)
assert(read('母皇意志-观察台.html').includes(read('format.cjs')+'\n'+read('viewer.mjs')))
console.log('PASS 8 panels, fixed point, conservation, all 30 manifest tools, redaction, standalone HTML parity')