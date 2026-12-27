import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {readDeskPanels,describe} from './panels.mjs'
const read=f=>readFileSync(new URL(f,import.meta.url),'utf8').replaceAll('\r\n','\n')
const sample=readDeskPanels(read('sample-replay.jsonl'))
const lines=describe(sample).flat().join(' ')
assert.equal(describe(sample).length,8)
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
const poison={...attack,panels:{...attack,minds:[{...attack,node_ref:attack.uuid}],tools:[{...attack,op:'sk-secret-token'},{op:'unauthorized_text'},{op:'doc_read',result:attack}],orders:[{order_id:'private_docs/foo'}]}}
const result=readDeskPanels(JSON.stringify(poison))
assert.doesNotMatch(JSON.stringify([result,describe(result)]),/unauthorized_text|SENSITIVE|deadbeef|images|private_docs|888|sk-secret|apiKey|Authorization|opencode-session|private_result|skill|body/i)
assert(read('母皇意志-观察台.html').includes(read('format.cjs')+'\n'+read('viewer.mjs')))
console.log('PASS 8 panels, fixed point, conservation, all 30 manifest tools, redaction, standalone HTML parity')