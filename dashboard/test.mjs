import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {readDeskPanels,describe} from './panels.mjs'
const read=f=>readFileSync(new URL(f,import.meta.url),'utf8').replaceAll('\r\n','\n')
const sample=readDeskPanels(read('sample-replay.jsonl'))
const lines=describe(sample).flat().join(' ')
assert.equal(describe(sample).length,8)
for (const [sent,review] of [[9,9],[10,1],[1,-1],[0.5,0],[2,'1'],[null,0],[1,undefined]]) {
  const event={op:'transfer_biomass',stage:'pending_review',ok:true,in_transit_count:sent,transfer_review_count:review}
  for (const frame of [event,{panels:{tools:[event]}}]) {
    const row=readDeskPanels(frame).tools[0]
    assert.equal(row.stage,'unknown')
    assert.equal(row.ok,false)
    assert(!Object.hasOwn(row,'in_transit_count')&&!Object.hasOwn(row,'transfer_review_count'))
  }
}
const denied={tick:'5',op:'transfer_biomass',stage:'unknown',ok:false,error:'budget_limit'}
const totals={in_transit_count:3,transfer_review_count:0}
for (const input of [{...denied,panels:totals},{...denied,balance:totals},
  [JSON.stringify({tick:'5',panels:totals}),JSON.stringify(denied)].join('\n')]) {
  const panel=readDeskPanels(input)
  assert.equal(panel.tools[0].stage,'unknown')
  assert(!Object.hasOwn(panel.tools[0],'in_transit_count'))
  assert.match(describe(panel).flat().join(' '),/在途 3 笔/)
  assert.doesNotMatch(describe(panel).at(-1)[1],/已发出 3/)
}
assert.equal(readDeskPanels({...denied,error:'pending_review'}).tools[0].stage,'pending_review')
for (const [sent,review] of [[0,1],[2,1],[2,0]]) {
  const event={tick:'5',op:'transfer_biomass',stage:'in_transit',ok:true,
    in_transit_count:sent,transfer_review_count:review,private_result:{secret:'redact'}}
  for (const frame of [event,{panels:{tools:[event]}},JSON.stringify(event)]) {
    const panel=readDeskPanels(frame)
    const line=describe(panel).at(-1)[1]
    assert.equal(panel.tools[0].ok,!review)
    assert.equal(panel.tools[0].stage,review?'pending_review':'in_transit')
    assert(line.includes('已发出 '+sent+' 笔  待核 '+review+' 笔'))
    if (review) assert.doesNotMatch(line,/在途|成功/)
    assert(!JSON.stringify(panel).includes('redact'))
  }
}
const thermal=describe({panels:{vent_heat:{heat_readable:true,heat:42,active_vent_state:'closing',cooling_per_sec:17.5}}})[1].join(' ')
assert.match(thermal,/热量 42.*胸腔 closing.*= 17\.5/)
const unreadable=describe({panels:{balance:{heat:0,vent_state:'closed'},vent_heat:{heat_readable:false}}})[1].join(' ')
assert.match(unreadable,/热量 未知.*胸腔 未知.*弱点暴露 未知.*= 未知/)
assert.doesNotMatch(unreadable,/热量 0|closed/)
const review=describe({transfers:[{...sample.transfers[0],status:'pending_review'}]}).flat().join(' ')
assert(review.includes('待复核')&&!review.includes('守恒'))
for (const text of ['在途 1 笔','中继 3 座','路损 0.09','已抵达','已截断','退回 0.455','最近上交']) assert(lines.includes(text),text)
const due=describe({pending_refund_count:1,pending_refund_b:'120000',transfers:[{
  status:'pending_refund',origin_debited_b:'480000',distance_loss_b:'0',destination_credited_b:'0',
  in_transit_b:'0',abort_loss_b:'240000',refund_b:'240000',origin_refunded_b:'120000',pending_refund_b:'120000'
}]}).flat().join(' ')
assert.match(due,/待退回 1 笔.*守恒.*退回 1  尚欠 1/s)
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
assert.equal(new Set(names).size,31)
assert(names.includes('vent_heat'))
assert(read('母皇意志-观察台.html').includes('const browserOps='+JSON.stringify(names)))
for(const op of names){
  current=readDeskPanels(JSON.stringify({op,tick:620}),current)
  assert.equal(current.tools.at(-1).op,op)
}
assert.equal(current.minds[0].node_ref,'m1')
const secret='SENSITIVE_DO_NOT_RENDER'
const attack={apiKey:secret,Authorization:secret,'x-opencode-session':secret,private_result:{tick:888},skill:secret,body:secret,uuid:'deadbeef-cafe-4aba-babe-000000000000',images:['images/raw.png'],path:'private_docs/foo'}
const poison={...attack,panels:{...attack,production:{unit_ref:secret,refunded_b:secret,private_result:secret},minds:[{...attack,node_ref:attack.uuid}],tools:[{...attack,op:'sk-secret-token'},{op:'unauthorized_text'},{op:'doc_read',result:attack}],orders:[{order_id:'private_docs/foo'}]}}
const result=readDeskPanels(JSON.stringify(poison))
assert.doesNotMatch(JSON.stringify([result,describe(result)]),/unauthorized_text|SENSITIVE|deadbeef|images|private_docs|888|sk-secret|apiKey|Authorization|opencode-session|private_result|skill|body/i)
assert(read('母皇意志-观察台.html').includes(read('format.cjs')+'\n'+read('viewer.mjs')))
console.log('PASS 8 panels, fixed point, conservation, all 31 manifest tools, redaction, standalone HTML parity')
const frames=[{tick:'1',panels:{orders:[{order_type:'bombard_point',state:'blocked',rounds_fired:2}],
  forces:[{snapshot_id:'s7'}],tools:[{op:'balance',tick:'1'}]}},
  {tick:'2',op:'math_sandbox',stage:'accepted',ok:true,inputs:{private:secret}},
  {tick:'3',event:'hour_limit',ok:false},
  {tick:'4',panels:{orders:[{order_type:'bombard_point'}],tools:[{op:'balance',tick:'1'}]}}]
const history=frames.map((_,i)=>readDeskPanels(frames.slice(0,i+1).map(r=>JSON.stringify(r)).join('\n')))
assert.equal(history[2].forces[0].snapshot_id,'s7')
assert.match(describe(history[2]).flat().join(' '),/阶段 blocked.*已发轮次 2/)
assert.match(describe(history[3]).flat().join(' '),/阶段 未知.*已发轮次 未知/)
assert.deepEqual(history[3].tools.map(x=>x.op).filter(Boolean),['balance','math_sandbox'])
assert(!JSON.stringify(history).includes(secret))
assert.equal(readDeskPanels(Array(300).fill('{"op":"balance","tick":"1"}').join('\n')).tools.length,200)

// Exercise the viewer's actual file and slider handlers using a tiny text-only DOM.
const {project,mergeFrame}=await import('./panels.mjs')
const element=()=>({children:[],append(x){this.children.push(x)},replaceChildren(){this.children=[]}})
const dom={small:element(),main:element(),'#file':element(),'#time':element()}
Object.assign(globalThis,{project,mergeFrame,describe,location:{protocol:'file:'},
  document:{querySelector:key=>dom[key],createElement:element}})
await import('./viewer.mjs')
await dom['#file'].onchange({target:{files:[{name:'test.jsonl',size:2048,text:async()=>frames.map(x=>JSON.stringify(x)).join('\n')}]}})
const rendered=()=>dom.main.children.flatMap(card=>card.children.map(el=>el.textContent)).join(' ')
assert.match(rendered(),/已发轮次 未知/)
dom['#time'].value='2'
dom['#time'].oninput()
assert.match(rendered(),/快照 s7.*阶段 blocked.*已发轮次 2.*math_sandbox/)
assert(!rendered().includes(secret))
console.log('PASS offline import and slider rewind preserve the last published panel')
