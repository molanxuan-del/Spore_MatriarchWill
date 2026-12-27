const publicOps=new Set(typeof module==='undefined'?browserOps:require('../shared/tools-manifest.json').tools.map(x=>x.op))
// Counts describe one batch only. No count means unknown, never borrow totals from the live desk.
function transferEvent(counts,stage,ok,error) {
  const {in_transit_count:sent,transfer_review_count:review}=counts
  const unknown={stage:'unknown',ok:false}
  const supplied=Object.hasOwn(counts,'in_transit_count')||Object.hasOwn(counts,'transfer_review_count')
  const valid=[sent,review].every(n=>Number.isInteger(n)&&n>=0)&&sent+review<=10
  if ((supplied&&!valid)||(error&&error!=='pending_review')) return unknown
  const pending=error==='pending_review'||stage==='pending_review'||review>0
  const confirmed=ok===true&&stage==='in_transit'&&sent>0&&!pending
  if (!pending&&!confirmed&&sent>0) return unknown
  return {stage:pending?'pending_review':confirmed?'in_transit':'unknown',ok:confirmed,
    ...(valid?{in_transit_count:sent,transfer_review_count:review}:{})}
}
function eventFrame(snapshot,event) {
  const {in_transit_count,transfer_review_count,...panel}=snapshot
  if (in_transit_count!==undefined||transfer_review_count!==undefined) {
    panel.balance={...panel.balance}
    if (in_transit_count!==undefined) panel.balance.in_transit_count=in_transit_count
    if (transfer_review_count!==undefined) panel.balance.transfer_review_count=transfer_review_count
  }
  return {...panel,...event}
}
function project(row) {
  const numeric = new Set(('tick rounds_fired blocked_count arrived_count in_position_count heat heat_cap cooling_per_sec vault_b vault_reserved_b vault_cap_b energy energy_cap energy_reserved energy_regen_per_sec surviving_tendril_groups close_ready_tick native_per_sec mind_bonus_per_sec chest_open_bonus_per_sec total_per_sec balance_b reserved_b available_b amount_b vault_delta_b mind_delta_b direct_used direct_cap direct_free count tier rev version frozen_members accepted_count delivered_count applied_count observed_count unknown_count online_minds active_hatch_slots max_hatch_slots hatch_queue_len active_cradles suspended_cradles cradle_energy_upkeep_per_min refunded_b freed_energy_upkeep_per_min in_transit_count transfer_review_count in_transit_b relay_transfer_count vault_inbound_b distance_blocks path_blocks loss_ratio relay_hops start_tick arrive_tick origin_debited_b distance_loss_b net_deliver_b destination_credited_b abort_loss_b refund_b origin_refunded_b pending_refund_b pending_refund_count local_debited_b vault_credited_b').split(' '))
  const groups = new Set('balance production last_tribute cooling_breakdown minds transfers forces tiers orders templates blocks registries tools vent_heat tendrils'.split(' '))
  const flags = new Set('online is_research research_online dormant heat_opening heat_readable alive accepted delivered applied observed unknown ok total_conserved'.split(' '))
  const enums = {
    tier:'normal evolved hyper special calamity organoid unknown',
    active_vent_state:'closed open closing', vent_state:'closed open closing', structure_grief_mode:'standard hardcore safe_base',
    renderer_status:'local_client external unavailable', reign_mode:'active waiting_matriarch waiting_setup paused',
    order_type:'march attack_move attack_area focus_targets guard retreat expedition bombard_point',
    direction:'to_mind to_vault vault_to_mind mind_to_vault mind_to_mind', route_mode:'direct relay',
    event:'tool_limit hour_limit daily_limit request_timeout provider_error session_changed pending_review',
    state:'team snapshot accepted delivered applied observed unknown in_transit blocked arrived in_position stopped expired cancelled superseded pending_review',
    stage:'accepted delivered applied observed unknown in_transit blocked arrived in_position stopped expired cancelled superseded pending_review', status:'ready disabled unavailable active pending failed in_transit arrived aborted pending_refund pending_review',
    registry:'ToolRegistry BehaviorBlockRegistry AdapterRegistry GovernanceRegistry'
  }
  const mindRef=v=>typeof v==='string' && /^(?:m[0-9a-f]{1,14}|n[0-9]{1,12})$/i.test(v)
  function clean(obj,depth=0) {
    if (!obj || typeof obj!=='object'||depth>4) return {}
    const out={}
    for(const [k,v] of Object.entries(obj)) {
      if(numeric.has(k) && ['string','number'].includes(typeof v) && /^-?\d{1,19}(\.\d{1,16})?$/.test(String(v))) out[k]=v
      if(flags.has(k)&&typeof v==='boolean') out[k]=v
      if(Object.hasOwn(enums,k)&&enums[k].split(' ').includes(v)) out[k]=v
      if(typeof v!=='string' && groups.has(k)) out[k]=Array.isArray(v)?v.slice(-200).map(x=>clean(x,depth+1)):clean(v,depth+1)
      if(k==='relay_node_refs' && Array.isArray(v)) out[k]=v.filter(mindRef).slice(0,8)
      if(typeof v!=='string') continue
      if((k==='from'||k==='to') && (v==='vault'||mindRef(v))) out[k]=v
      if(k==='transfer_id' && /^t[0-9a-z]{1,13}$/.test(v)) out[k]=v
      if(k==='op' && publicOps.has(v) && /^[a-z][a-z_]{0,31}$/.test(v) && !/key|auth|private|session|skill|secret|token|bearer|uuid|^sk_/i.test(v)) out[k]=v
      if(k==='node_ref' && mindRef(v)) out[k]=v
      if(/^(team_ref|order_id|template_ref|snapshot_id)$/.test(k) && /^(?:team|order|template|snapshot|snap|[stov])_?\d{1,14}$/i.test(v)) out[k]=v
      if(k==='snapshot_id' && /^r[a-f0-9]{30}$/.test(v)) out[k]='snap'+BigInt('0x'+v.slice(1,11)).toString()
      if(k==='block_ref' && /^[a-z][a-z0-9_]{0,30}$/.test(v) && !/key|auth|private|session|skill|secret|token|bearer|uuid|images|^sk_|[a-f0-9]{20}/i.test(v)) out[k]=v
    }
    if (out.op==='transfer_biomass') {
      delete out.in_transit_count
      delete out.transfer_review_count
      Object.assign(out,transferEvent(obj,out.stage,out.ok,obj.error))
    }
    return out
  }
  const event=clean(row), panel=clean(row?.panels)
  return event.op||event.event?eventFrame(panel,event):{...event,...panel}
}
// Desk snapshots own the Java timeline. Interleave local events without projecting their payloads.
function mergeFrame(previous,row) {
  const next=project(row)
  const snapshot=!!row?.panels || ['balance','orders','forces','production','registries','minds','reign_mode'].some(k=>Object.hasOwn(next,k))
  const prior=Array.isArray(previous.tools)?previous.tools:[]
  const tools=Array.isArray(next.tools)?[...next.tools]:[]
  // Retain events missing from a later Java window. Match occurrences, including same-tick duplicates.
  const key=x=>[x.tick,x.op,x.ok,x.in_transit_count,x.transfer_review_count].join('/')
  const remaining=new Map()
  for(const item of tools) remaining.set(key(item),(remaining.get(key(item))??0)+1)
  for(const item of prior){
    const count=remaining.get(key(item))??0
    if(count) remaining.set(key(item),count-1)
    else tools.push(item)
  }
  if(next.op || next.event){
    const {tick,op,stage,ok,event,in_transit_count,transfer_review_count}=next
    // A synchronous Java result may already be represented by the same desk snapshot.
    if(!next.tools?.some?.(x=>key(x)===key(next)))
      tools.push({tick,op,stage,ok,event,...(in_transit_count===undefined?{}:{in_transit_count,transfer_review_count})})
  }
  const byTick=x=>/^\d{1,19}$/.test(x.tick)?BigInt(x.tick):0n
  tools.sort((a,b)=>Number(byTick(a)-byTick(b)))
  const base=snapshot?next:{...previous,tick:next.tick??previous.tick}
  const result={...base,tools:tools.slice(-200)}
  if (base.op || base.event) for (const k of ['op','event','stage','ok','in_transit_count','transfer_review_count']) delete result[k]
  return result
}
function describe(input) {
  const p=project(input), b={...p,...p.balance,...p.production,...p.vent_heat}, c=b.cooling_breakdown||{}
  if (p.op==='transfer_biomass') {
    b.in_transit_count=p.balance?.in_transit_count
    b.transfer_review_count=p.balance?.transfer_review_count
  }
  const show=v=>v===undefined?'—':v===true?'是':v===false?'否':String(v)
  const points=v=>v===undefined?'—':(Number(v)/120000).toLocaleString('zh-CN',{maximumFractionDigits:5})
  const rows=(xs,fn)=>Array.isArray(xs)&&xs.length?xs.map(fn):['未上报']
  const transferFields=['origin_debited_b','distance_loss_b','in_transit_b','destination_credited_b','abort_loss_b','refund_b']
  const transferLine=t=>{
    const integer=x=>/^-?\d+$/.test(x)&&(typeof x==='string'||Number.isSafeInteger(x))
    if(t.origin_debited_b===undefined){
      const a=t.vault_delta_b,d=t.mind_delta_b
      return show(t.tick)+'  '+show(t.node_ref)+'  '+show(t.direction)+'  总仓 '+points(a)+'  心智 '+points(d)+'  '+
        (![a,d].every(integer)?'待核对':BigInt(a)+BigInt(d)===0n?'守恒':'差额异常')
    }
    const values=transferFields.map(k=>t[k])
    const valid=values.every(x=>integer(x)&&BigInt(x)>=0n)
    const check=t.status==='pending_review'?'待复核':!valid?'待核对':values.slice(1).reduce((s,v)=>s+BigInt(v),0n)===BigInt(values[0])?'守恒':'差额异常'
    const endpoint=v=>v==='vault'?'总仓':show(v)
    const relay=t.route_mode==='relay'?'中继 '+show(t.relay_hops)+' 座 '+(t.relay_node_refs??[]).join(' → '):'直连'
    const state=({in_transit:'在途',arrived:'已抵达',aborted:'已截断',pending_refund:'待退回',pending_review:'待复核'})[t.status]??'待核对'
    return show(t.transfer_id)+'  '+endpoint(t.from)+' → '+endpoint(t.to)+'  '+state+'  '+relay+
      '\n直距 '+show(t.distance_blocks)+' 格  预计抵达刻 '+show(t.arrive_tick)+'  '+check+
      '\n发出 '+points(t.origin_debited_b)+'  路损 '+points(t.distance_loss_b)+'  在途 '+points(t.in_transit_b)+
      '\n到账 '+points(t.destination_credited_b)+'  截损 '+points(t.abort_loss_b)+'  退回 '+points(t.origin_refunded_b??t.refund_b)+
      (t.status==='pending_refund'?'  尚欠 '+points(t.pending_refund_b):'')
  }
  const toolLine=x=>{
    const head=show(x.tick)+'  '+show(x.op??x.event)+'  '
    if (x.op!=='transfer_biomass') return head+show(x.stage)+'  成功 '+show(x.ok)
    const state=x.stage==='pending_review'?'待核 / 未确认':x.stage==='in_transit'?'在途':'未确认'
    return head+state+'  已发出 '+show(x.in_transit_count)+' 笔  待核 '+show(x.transfer_review_count)+' 笔'
  }
  const thermal=value=>b.heat_readable===false?'未知':show(value)
  const tribute=b.last_tribute
  const stages=['accepted','delivered','applied','observed','unknown']
  return [
    ['母皇总仓', '库存 '+points(b.vault_b)+'  /  '+points(b.vault_cap_b)+'    预留 '+points(b.vault_reserved_b),
     '精力 '+points(b.energy)+'  /  '+points(b.energy_cap)+'    恢复 '+points(b.energy_regen_per_sec)+'/秒',
     '孵化槽 '+show(b.active_hatch_slots)+' / '+show(b.max_hatch_slots)+'    队列 '+show(b.hatch_queue_len),
     '摇篮生效 '+show(b.active_cradles)+'    休眠 '+show(b.suspended_cradles)+'    维护 '+points(b.cradle_energy_upkeep_per_min)+' 精力/分',
     '最近回收  返还 '+points(b.refunded_b)+' 质    释放 '+points(b.freed_energy_upkeep_per_min)+' 精力/分',
     '保护 '+show(b.structure_grief_mode)+'   渲染 '+show(b.renderer_status)],
    ['胸腔超频','热量 '+thermal(b.heat)+'    胸腔 '+thermal(b.active_vent_state??b.vent_state)+'    弱点暴露 '+thermal(b.heat_opening),
     '存活 '+show(b.surviving_tendril_groups)+' / 4    '+[0,1,2,3].map(i=>'组'+(i+1)+' '+show(b.tendrils?.[i]?.alive)).join('  '),
     '散热 / 秒    原版 '+thermal(c.native_per_sec)+' + 心智 '+thermal(c.mind_bonus_per_sec)+' + 开胸 '+thermal(c.chest_open_bonus_per_sec)+' = '+thermal(b.cooling_per_sec??c.total_per_sec)],
    ['心智网络',...rows(p.minds,m=>show(m.node_ref)+'  在线 '+show(m.online)+'  研究 '+show(m.is_research)+'  余额 '+points(m.balance_b)+'  预留 '+points(m.reserved_b)+'  可用 '+points(m.available_b))],
    ['双向调配','在途 '+show(b.in_transit_count)+' 笔  净额 '+points(b.in_transit_b)+'  其中中继 '+show(b.relay_transfer_count)+' 笔  待复核 '+show(b.transfer_review_count)+' 笔',
     ...(Number(b.pending_refund_count)>0?['待退回 '+show(b.pending_refund_count)+' 笔  尚欠 '+points(b.pending_refund_b)+' 质']:[]),
     ...(tribute?['最近上交  扣 '+points(tribute.local_debited_b)+'  路损 '+points(tribute.distance_loss_b)+'  入仓 '+points(tribute.vault_credited_b)]:[]),
     ...rows(p.transfers??b.transfers,transferLine)],
    ['兵力与直属','直属席 '+show(b.direct_used)+' / '+show(b.direct_cap),...rows(p.tiers,x=>'等级 '+show(x.tier)+' × '+show(x.count)),...rows(p.forces,x=>(x.state==='snapshot'?'冻结选区':show(x.team_ref))+'  快照 '+show(x.snapshot_id)+'  成员 '+show(x.frozen_members))],
    ['军令与空点轰炸',...rows(p.orders,x=>show(x.tick)+'  '+show(x.order_id)+'  '+show(x.order_type)+'  快照 '+show(x.snapshot_id)+'  阶段 '+(x.state??x.stage??'未知')+
       '  阻塞 '+show(x.blocked_count)+'  到位 '+show(x.arrived_count??x.in_position_count)+
       (x.order_type==='bombard_point'?'  已发轮次 '+(x.rounds_fired??'未知'):'')+'  '+stages.map(s=>s+' '+show(x[s+'_count']??x[s]??(x.stage===s?true:undefined))).join(' → '))],
    ['演化与注册表',...['ToolRegistry','BehaviorBlockRegistry','AdapterRegistry','GovernanceRegistry'].map(k=>k+'  '+show(Array.isArray(p.registries)?p.registries.find(x=>x.registry===k)?.status:undefined)),...rows(p.blocks,x=>'积木 '+show(x.block_ref)+' v'+show(x.version)),...rows(p.templates,x=>'模板 '+show(x.template_ref)+' v'+show(x.rev))],
    ['工具时间线',...rows(p.tools??(p.op?[p]:[]),toolLine)]
  ]
}
if(typeof module!=='undefined') module.exports={project,describe,mergeFrame,eventFrame,transferEvent}
