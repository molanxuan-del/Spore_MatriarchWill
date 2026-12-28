const statusLine=document.querySelector('small'), grid=document.querySelector('main'), slider=document.querySelector('#time')
const richRoot=document.querySelector('#mw-observer-root')
let frames=[],offline=location.protocol==='file:'

if(!richRoot){
  function paint(data,label){
    const safe=project(data)
    statusLine.textContent=label+'   ·   刻 '+(safe.tick??'—')+'   ·   '+(safe.reign_mode??'未上报')
    grid.replaceChildren()
    for(const [title,...lines] of describe(safe)){
      const card=document.createElement('section')
      for(const [i,line] of [title,...lines].entries()){
        const el=document.createElement(i?'p':'h2')
        el.textContent=line
        card.append(el)
      }
      if(title==='胸腔超频'){
        const meter=document.createElement('progress'),b={...safe,...safe.balance,...safe.vent_heat}
        meter.max=Number(b.heat_cap)||100
        if(b.heat!==undefined) meter.value=Number(b.heat)
        card.append(meter)
      }
      grid.append(card)
    }
  }
  function replay(){paint(frames[slider.value],'回放 '+(+slider.value+1)+' / '+frames.length)}
  slider.oninput=replay
  function loadFrames(rows) {
    let current={}
    frames=rows.slice(-256).map(row=>current=mergeFrame(current,row))
    slider.hidden=frames.length<2
    slider.max=frames.length-1
    slider.value=slider.max
  }
  document.querySelector('#file').onchange=async e=>{
    const f=e.target.files[0]
    if(!f||!/^.+\.jsonl$/i.test(f.name)||f.size>8388608)return
    try{
      const lines=(await f.text()).split(/\r?\n/).filter(Boolean).slice(-256)
      if(!lines.length)throw Error()
      loadFrames(lines.map(JSON.parse))
      offline=true
      replay()
    }catch{paint({},'回放无效')}
  }
  async function refresh(){
    if(offline)return
    try{
      const response=await fetch('/public',{cache:'no-store'})
      if(!response.ok)throw Error()
      const data=await response.json()
      if(!offline && (slider.hidden || slider.value===slider.max)){
        loadFrames([...(data.history??[]),data.current])
        paint(frames.at(-1),'本地只读')
      }
    }catch{if(!offline && !frames.length)paint({},'等待存档发布')}
    setTimeout(refresh,1500)
  }
  paint({},'导入公开 JSONL 回放')
  refresh()
} else {
  const TOOL_GROUPS=[
    {id:'A',name:'A 总览与散热',ops:['catalog','balance','schedule_wakeup','vent_heat']},
    {id:'B',name:'B 记忆与数学',ops:['doc_list','doc_read','doc_write','doc_search','doc_organize','doc_archive','math_sandbox']},
    {id:'C',name:'C 侦察与眼位',ops:['get_units','query_units','read_intel','observe_unit','capture_image','list_images','read_image']},
    {id:'D',name:'D 心智与补给',ops:['query_minds','transfer_biomass','set_mind_rule','assign_research','support_mind']},
    {id:'E',name:'E 军团与炮击',ops:['manage_direct','manage_force','order_force','bombard_point','order_status']},
    {id:'F',name:'F 孵化与演化',ops:['deploy_and_produce','edit_behavior','tune_mutation']}
  ]
  const OP_GROUP=Object.fromEntries(TOOL_GROUPS.flatMap(g=>g.ops.map(op=>[op,g.id])))
  const OP_CN={
    catalog:'查询目录',balance:'查账总览',schedule_wakeup:'定时唤醒',vent_heat:'主动开胸散热',
    doc_list:'私文目录',doc_read:'读取私文',doc_write:'写入私文',doc_search:'检索私文',doc_organize:'整理归类',doc_archive:'归档恢复',math_sandbox:'数学沙箱',
    get_units:'兵力统计',query_units:'单位详情',read_intel:'拉取情报',observe_unit:'眼位检查',capture_image:'实拍截图',list_images:'待阅图库',read_image:'查阅原图',
    query_minds:'心智态势',transfer_biomass:'双向调拨',set_mind_rule:'心智规则',assign_research:'研究职责',support_mind:'辖区支援',
    manage_direct:'直属任免',manage_force:'编队管理',order_force:'下达军令',bombard_point:'空点轰炸',order_status:'订单战报',
    deploy_and_produce:'投放与孵化',edit_behavior:'行为积木',tune_mutation:'变异调权'
  }
  const EVENT_CN={
    tool_limit:'单回合工具上限',hour_limit:'小时调用上限',daily_limit:'每日费用上限',
    request_timeout:'模型请求超时',provider_error:'模型接口异常',session_changed:'游戏会话切换',pending_review:'需人工复核'
  }
  const REIGN_CN={active:'母皇在线',waiting_matriarch:'等待母皇诞生',waiting_setup:'待游戏授权',paused:'已暂停'}
  const GRIEF_CN={standard:'标准对抗',hardcore:'硬核抄家',safe_base:'护档模式'}
  const RENDERER_CN={local_client:'本机渲染',external:'外接渲染',unavailable:'无渲染端'}
  const TIER_CN={normal:'普通',evolved:'进化',hyper:'高阶',special:'特殊',calamity:'灾厄',organoid:'器官',unknown:'未知'}
  const ORDER_CN={march:'行军',attack_move:'行进攻击',attack_area:'区域进攻',focus_targets:'集火',guard:'驻守',retreat:'撤退',expedition:'远征',bombard_point:'空点轰炸'}
  const STAGE_CN={accepted:'已受理',delivered:'已投递',applied:'已执行',observed:'已观测',unknown:'未知',in_transit:'在途',blocked:'受阻',arrived:'已抵达',in_position:'已到位',stopped:'已停止',expired:'已过期',cancelled:'已取消',superseded:'已替代',pending_review:'待复核'}
  const TRANSFER_STATE_CN={in_transit:'在途',arrived:'已抵达',aborted:'已截断',pending_refund:'待退回',pending_review:'待复核'}
  const BUILTIN_SAMPLE=[
    {tick:0,reign_mode:'waiting_matriarch'},
    {tick:'600',reign_mode:'active',renderer_status:'local_client',structure_grief_mode:'standard',panels:{
      balance:{vault_b:'14400000',vault_cap_b:'216000000',vault_reserved_b:'120000',energy:'2160000',energy_cap:'12000000',energy_regen_per_sec:'24000',heat:67,heat_cap:100,direct_used:1,direct_cap:2,hatch_queue_len:12},
      production:{active_hatch_slots:8,max_hatch_slots:8,active_cradles:3,suspended_cradles:1,cradle_energy_upkeep_per_min:'360000',refunded_b:'5760000',freed_energy_upkeep_per_min:'120000'},
      vent_heat:{heat_readable:true,heat_opening:true,vent_state:'open',surviving_tendril_groups:3,tendrils:[{alive:true},{alive:true},{alive:false},{alive:true}],cooling_breakdown:{native_per_sec:6,mind_bonus_per_sec:1.5,chest_open_bonus_per_sec:7.5,total_per_sec:15}},
      minds:[
        {node_ref:'m1',online:true,is_research:true,balance_b:'360000',reserved_b:'120000',available_b:'240000'},
        {node_ref:'m2',online:true,is_research:false,balance_b:'480000',reserved_b:'0',available_b:'480000'},
        {node_ref:'m3',online:true,is_research:false,balance_b:'180000',reserved_b:'60000',available_b:'120000'},
        {node_ref:'m4',online:false,is_research:false,balance_b:'91201',reserved_b:'0',available_b:'91201'}
      ],
      transfers:[
        {transfer_id:'t3',status:'in_transit',tick:'595',start_tick:'595',arrive_tick:'845',from:'vault',to:'m4',route_mode:'relay',distance_blocks:1000,path_blocks:1000,loss_ratio:0.09,relay_hops:3,relay_node_refs:['m1','m2','m3'],amount_b:'120001',origin_debited_b:'120001',distance_loss_b:'10800',net_deliver_b:'109201',in_transit_b:'109201',destination_credited_b:'0',abort_loss_b:'0',refund_b:'0',origin_refunded_b:'0',total_conserved:true,direction:'to_mind',node_ref:'m4'},
        {transfer_id:'t2',status:'aborted',tick:'580',start_tick:'450',arrive_tick:'700',from:'vault',to:'m4',route_mode:'relay',distance_blocks:1000,path_blocks:1000,loss_ratio:0.09,relay_hops:3,relay_node_refs:['m1','m2','m3'],amount_b:'120001',origin_debited_b:'120001',distance_loss_b:'10800',net_deliver_b:'109201',in_transit_b:'0',destination_credited_b:'0',abort_loss_b:'54601',refund_b:'54600',origin_refunded_b:'54600',total_conserved:true,direction:'to_mind',node_ref:'m4'},
        {transfer_id:'t1',status:'arrived',tick:'501',start_tick:'1',arrive_tick:'501',from:'vault',to:'m4',route_mode:'direct',distance_blocks:1000,path_blocks:1000,loss_ratio:0.24,relay_hops:0,relay_node_refs:[],amount_b:'120001',origin_debited_b:'120001',distance_loss_b:'28800',net_deliver_b:'91201',in_transit_b:'0',destination_credited_b:'91201',abort_loss_b:'0',refund_b:'0',origin_refunded_b:'0',total_conserved:true,direction:'to_mind',node_ref:'m4'}
      ],
      tiers:[{tier:'evolved',count:5},{tier:'normal',count:11},{tier:'hyper',count:2}],
      forces:[{team_ref:'t1',snapshot_id:'s1',frozen_members:5},{team_ref:'t2',snapshot_id:'s2',frozen_members:8}],
      orders:[
        {tick:598,order_id:'o1',order_type:'bombard_point',snapshot_id:'s1',state:'applied',rounds_fired:3,blocked_count:0,arrived_count:5,accepted_count:5,delivered_count:4,applied_count:3,observed_count:2,unknown_count:1},
        {tick:590,order_id:'o2',order_type:'expedition',snapshot_id:'s2',state:'in_position',blocked_count:1,arrived_count:7,accepted_count:8,delivered_count:8,applied_count:7,observed_count:7,unknown_count:0}
      ],
      templates:[{template_ref:'v1',rev:3},{template_ref:'v2',rev:1}],
      blocks:[{block_ref:'guard',version:1},{block_ref:'breach_path',version:2},{block_ref:'bombard_wall',version:1}],
      registries:[{registry:'ToolRegistry',status:'ready'},{registry:'BehaviorBlockRegistry',status:'ready'},{registry:'AdapterRegistry',status:'ready'},{registry:'GovernanceRegistry',status:'ready'}],
      tools:[
        {op:'balance',tick:'582',stage:'observed',ok:true},
        {op:'query_minds',tick:'584',stage:'observed',ok:true},
        {op:'math_sandbox',tick:'586',stage:'applied',ok:true},
        {op:'deploy_and_produce',tick:'590',stage:'applied',ok:true},
        {op:'transfer_biomass',tick:'595',stage:'in_transit',ok:true,in_transit_count:1,transfer_review_count:0},
        {op:'bombard_point',tick:'598',stage:'applied',ok:true},
        {op:'vent_heat',tick:'599',stage:'applied',ok:true}
      ],
      in_transit_count:1,transfer_review_count:0,in_transit_b:'109201',relay_transfer_count:1,vault_inbound_b:'0',
      last_tribute:{tick:'200',local_debited_b:'120000',vault_credited_b:'109200',distance_loss_b:'10800',route_mode:'relay',relay_hops:3}
    }}
  ]

  let sourceKind=location.protocol==='file:'?'empty':'waiting'
  let liveWorldName=''
  let currentFilter='all'
  let currentQuery=''
  let latestFrame={}
  const isConsole=typeof window!=='undefined' && Boolean(window.__MW_CONSOLE__)
  const el=id=>document.getElementById(id)
  const fmtPt=(v,digits=2)=>{
    if(v===undefined||v===null||v==='') return '—'
    const n=Number(v)/120000
    if(!Number.isFinite(n)) return '—'
    return n.toLocaleString('zh-CN',{maximumFractionDigits:digits})
  }
  const fmtNum=(v,digits=1)=>{
    if(v===undefined||v===null||v==='') return '—'
    const n=Number(v)
    if(!Number.isFinite(n)) return String(v)
    return n.toLocaleString('zh-CN',{maximumFractionDigits:digits})
  }
  const pct=(a,b)=>{
    const na=Number(a), nb=Number(b)
    if(!Number.isFinite(na)||!Number.isFinite(nb)||nb<=0) return 0
    return Math.max(0,Math.min(100,(na/nb)*100))
  }
  const node=(tag,cls,text)=>{
    const d=document.createElement(tag)
    if(cls) d.className=cls
    if(text!==undefined) d.textContent=text
    return d
  }
  const setText=(id,val)=>{const e=el(id); if(e) e.textContent=val}
  const isIntStr=x=>/^-?\d+$/.test(String(x))&&(typeof x==='string'||Number.isSafeInteger(x))

  function conservationStatus(t){
    if(t.status==='pending_review') return {text:'待复核',tone:'amber'}
    const keys=['origin_debited_b','distance_loss_b','in_transit_b','destination_credited_b','abort_loss_b','refund_b']
    if(t.origin_debited_b===undefined){
      const a=t.vault_delta_b, d=t.mind_delta_b
      if(![a,d].every(isIntStr)) return {text:'待核对',tone:'muted'}
      return BigInt(a)+BigInt(d)===0n ? {text:'整数守恒',tone:'emerald'} : {text:'差额异常',tone:'crimson'}
    }
    const vals=keys.map(k=>t[k])
    if(!vals.every(x=>isIntStr(x)&&BigInt(x)>=0n)) return {text:'待核对',tone:'muted'}
    const sum=vals.slice(1).reduce((s,v)=>s+BigInt(v),0n)
    return sum===BigInt(vals[0]) ? {text:'整数守恒',tone:'emerald'} : {text:'差额异常',tone:'crimson'}
  }

  function renderSourceBadge(){
    const badge=el('obs-source-badge')
    const backBtn=el('obs-return-live')
    if(!badge) return
    const map={
      live:{text:'实时本机',cls:'pill pill-emerald pill-live'},
      replay:{text:'离线 JSONL 回放',cls:'pill pill-amber'},
      sample:{text:'演示样例（非实时）',cls:'pill pill-sample'},
      waiting:{text:'等待存档发布',cls:'pill pill-muted'},
      empty:{text:'离线只读 · 未载入',cls:'pill pill-muted'},
      invalid:{text:'回放格式无效',cls:'pill pill-crimson'}
    }
    const cfg=map[sourceKind]||map.empty
    badge.className=cfg.cls
    badge.textContent=cfg.text
    if(backBtn) backBtn.hidden=location.protocol==='file:' || sourceKind==='live' || sourceKind==='waiting'
    if(statusLine) statusLine.textContent=cfg.text+' · 刻 '+(latestFrame.tick??'—')
  }

  function renderThermalGauge(heat,cap,readable,ventState,opening){
    const arc=el('obs-heat-arc')
    const valEl=el('obs-heat-val')
    const capEl=el('obs-heat-cap')
    const stateEl=el('obs-vent-badge')
    const totalLen=234.57
    if(!readable){
      if(arc){arc.style.strokeDashoffset=String(totalLen); arc.style.stroke='var(--text-tertiary)'}
      if(valEl) valEl.textContent='未知'
      if(capEl) capEl.textContent='读数不可用'
      if(stateEl){stateEl.className='pill pill-muted'; stateEl.textContent='胸腔状态未知'}
      return
    }
    const h=Number(heat)
    const c=Number(cap)>0?Number(cap):100
    const ratio=Number.isFinite(h)?Math.max(0,Math.min(1,h/c)):0
    if(arc){
      arc.style.strokeDashoffset=String(totalLen*(1-ratio))
      arc.style.stroke=opening||ratio>=0.75?'var(--crimson)':ratio>=0.45?'var(--amber)':'var(--emerald)'
    }
    if(valEl) valEl.textContent=Number.isFinite(h)?fmtNum(h,1):'—'
    if(capEl) capEl.textContent='/ '+fmtNum(c,0)+' 热刻度'
    if(stateEl){
      if(ventState==='open'||opening){
        stateEl.className='pill pill-crimson'
        stateEl.textContent='主动开胸散热 · 弱点暴露'
      }else if(ventState==='closing'){
        stateEl.className='pill pill-amber'
        stateEl.textContent='闭胸延迟中（弱点仍暴露）'
      }else if(ventState==='closed'){
        stateEl.className='pill pill-emerald'
        stateEl.textContent='胸腔闭锁 · 正常运转'
      }else{
        stateEl.className='pill pill-muted'
        stateEl.textContent='胸腔状态未上报'
      }
    }
  }

  function renderTendrils(tendrils,surviving){
    const wrap=el('obs-tendrils')
    if(!wrap) return
    wrap.replaceChildren()
    for(let i=0;i<4;i++){
      const alive=tendrils?.[i]?.alive
      const cls=alive===true?'tendril alive':alive===false?'tendril dead':'tendril unknown'
      const item=node('div',cls)
      item.append(node('span','tendril-dot'),node('span','tendril-name','组 '+(i+1)),node('span','tendril-state',alive===true?'完好':alive===false?'已损毁':'—'))
      wrap.append(item)
    }
    setText('obs-tendril-summary',surviving!==undefined?('存活 '+surviving+' / 4 组'):'存活 — / 4 组')
  }

  function renderHatchSlots(active,max,queueLen){
    const wrap=el('obs-slot-cells')
    if(!wrap) return
    wrap.replaceChildren()
    const a=Number(active)||0, m=Number(max)||0
    const total=Math.max(a,m,3)
    const capDisplay=Math.min(total,24)
    for(let i=0;i<capDisplay;i++){
      const cell=node('span','slot-cell')
      if(i<a && i>=m) cell.classList.add('overflow')
      else if(i<a) cell.classList.add('active')
      else if(i<m) cell.classList.add('free')
      wrap.append(cell)
    }
    if(total>capDisplay) wrap.append(node('span','slot-more','+'+(total-capDisplay)))
    setText('obs-slot-val',(active??'—')+' / '+(max??'—'))
    setText('obs-queue-val',queueLen!==undefined?String(queueLen):'—')
  }

  function renderMinds(minds){
    const wrap=el('obs-minds-list')
    if(!wrap) return
    wrap.replaceChildren()
    if(!Array.isArray(minds)||!minds.length){
      wrap.append(node('div','empty-state','暂无心智节点上报。游戏内存在联网心智后将在此展示余额与研究状态。'))
      return
    }
    for(const m of minds){
      const row=node('div','mind-row')
      const head=node('div','mind-head')
      head.append(node('span',m.online?'dot dot-emerald':'dot dot-muted'))
      head.append(node('strong','mono',m.node_ref??'—'))
      head.append(node('span',m.online?'tag tag-emerald':'tag tag-muted',m.online?'在线':'离线'))
      if(m.is_research) head.append(node('span','tag tag-amber','研究心智'))
      const nums=node('div','mind-nums mono')
      nums.append(
        node('span','','余额 '+fmtPt(m.balance_b)),
        node('span','muted','预留 '+fmtPt(m.reserved_b)),
        node('span','accent-emerald','可用 '+fmtPt(m.available_b))
      )
      row.append(head,nums)
      wrap.append(row)
    }
  }

  function renderTransfers(transfers,b,curTick){
    const wrap=el('obs-transfers-list')
    if(!wrap) return
    setText('obs-tr-transit',b.in_transit_count!==undefined?String(b.in_transit_count):'0')
    setText('obs-tr-net',fmtPt(b.in_transit_b))
    setText('obs-tr-relay',b.relay_transfer_count!==undefined?String(b.relay_transfer_count):'0')
    setText('obs-tr-review',b.transfer_review_count!==undefined?String(b.transfer_review_count):'0')
    const refundChip=el('obs-tr-refund-chip')
    if(refundChip){
      const hasPending=Number(b.pending_refund_count)>0
      refundChip.hidden=!hasPending
      if(hasPending) refundChip.textContent='待退回 '+b.pending_refund_count+' 笔 · 尚欠 '+fmtPt(b.pending_refund_b)+' 质'
    }
    const tribEl=el('obs-last-tribute')
    if(tribEl){
      if(b.last_tribute){
        const t=b.last_tribute
        tribEl.hidden=false
        tribEl.textContent='最近上交：本地扣 '+fmtPt(t.local_debited_b)+' · 路损 '+fmtPt(t.distance_loss_b)+' · 入总仓 '+fmtPt(t.vault_credited_b)
      }else{
        tribEl.hidden=true
      }
    }
    wrap.replaceChildren()
    if(!Array.isArray(transfers)||!transfers.length){
      wrap.append(node('div','empty-state','近期无生物质调拨记录。发起 transfer_biomass 后将展示路线、中继跳数与守恒校验。'))
      return
    }
    const sorted=[...transfers].sort((a,b)=>Number(b.status==='in_transit')-Number(a.status==='in_transit')).slice(0,16)
    for(const t of sorted){
      const item=node('div','transfer-item')
      const top=node('div','transfer-top')
      const endpoint=v=>v==='vault'?'总仓':(v??'—')
      const routeText=node('div','transfer-route')
      routeText.append(node('span','mono id-chip',t.transfer_id??'—'))
      const pathChain=node('span','route-chain mono')
      const hops=[endpoint(t.from),...(Array.isArray(t.relay_node_refs)?t.relay_node_refs:[]),endpoint(t.to)]
      pathChain.textContent=hops.join(' → ')
      routeText.append(pathChain)
      const badges=node('div','transfer-badges')
      const stCls=t.status==='in_transit'?'tag tag-amber':t.status==='arrived'?'tag tag-emerald':t.status==='aborted'?'tag tag-crimson':'tag tag-muted'
      badges.append(node('span',stCls,TRANSFER_STATE_CN[t.status]??'待核对'))
      badges.append(node('span','tag tag-muted',t.route_mode==='relay'?('中继 '+(t.relay_hops??0)+' 跳'):'直连'))
      const cons=conservationStatus(t)
      badges.append(node('span','tag tag-'+cons.tone,cons.text))
      top.append(routeText,badges)
      item.append(top)

      if(t.status==='in_transit' && t.start_tick!==undefined && t.arrive_tick!==undefined){
        const st=Number(t.start_tick), at=Number(t.arrive_tick), ct=Number(curTick??t.tick??st)
        const prog=at>st?Math.max(4,Math.min(100,((ct-st)/(at-st))*100)):50
        const barWrap=node('div','mini-bar-wrap')
        const bar=node('div','mini-bar')
        const fill=node('span','mini-fill amber')
        fill.style.width=prog.toFixed(1)+'%'
        bar.append(fill)
        const hint=node('span','mini-bar-label mono','直距 '+fmtNum(t.distance_blocks,0)+' 格 · 预计刻 '+t.arrive_tick+' · 截胡风险 50%')
        barWrap.append(bar,hint)
        item.append(barWrap)
      }

      const meta=node('div','transfer-meta mono')
      if(t.origin_debited_b!==undefined){
        meta.append(
          node('span','','发出 '+fmtPt(t.origin_debited_b)),
          node('span','muted','路损 '+fmtPt(t.distance_loss_b)),
          node('span',Number(t.in_transit_b)>0?'accent-amber':'muted','在途 '+fmtPt(t.in_transit_b)),
          node('span',Number(t.destination_credited_b)>0?'accent-emerald':'muted','到账 '+fmtPt(t.destination_credited_b)),
          node('span',Number(t.abort_loss_b)>0?'accent-crimson':'muted','截损 '+fmtPt(t.abort_loss_b)),
          node('span','','退回 '+fmtPt(t.origin_refunded_b??t.refund_b))
        )
        if(t.status==='pending_refund') meta.append(node('span','accent-crimson','尚欠 '+fmtPt(t.pending_refund_b)))
      }else{
        meta.append(node('span','','总仓变动 '+fmtPt(t.vault_delta_b)),node('span','','心智变动 '+fmtPt(t.mind_delta_b)))
      }
      item.append(meta)
      wrap.append(item)
    }
  }

  function renderForcesAndOrders(safe,b){
    setText('obs-direct-val',(b.direct_used??'—')+' / '+(b.direct_cap??'—'))
    const dBar=el('obs-direct-bar')
    if(dBar) dBar.style.width=pct(b.direct_used,b.direct_cap).toFixed(1)+'%'

    const tiersWrap=el('obs-tiers')
    if(tiersWrap){
      tiersWrap.replaceChildren()
      if(Array.isArray(safe.tiers)&&safe.tiers.length){
        for(const x of safe.tiers){
          const chip=node('span','tier-chip')
          chip.append(node('span','muted',TIER_CN[x.tier]??x.tier??'—'),node('strong','mono',' × '+(x.count??0)))
          tiersWrap.append(chip)
        }
      }else tiersWrap.append(node('span','muted','暂无兵力层级统计'))
    }

    const forcesWrap=el('obs-forces')
    if(forcesWrap){
      forcesWrap.replaceChildren()
      if(Array.isArray(safe.forces)&&safe.forces.length){
        for(const f of safe.forces){
          const chip=node('span','force-chip mono')
          chip.textContent=(f.state==='snapshot'?'冻结选区':(f.team_ref??'编队'))+' · 快照 '+(f.snapshot_id??'—')+' · '+(f.frozen_members??0)+' 员'
          forcesWrap.append(chip)
        }
      }else forcesWrap.append(node('span','muted','暂无活跃编队'))
    }

    const ordersWrap=el('obs-orders-list')
    if(!ordersWrap) return
    ordersWrap.replaceChildren()
    if(!Array.isArray(safe.orders)||!safe.orders.length){
      ordersWrap.append(node('div','empty-state','暂无活跃军令或空点轰炸回执。'))
      return
    }
    const stages=['accepted','delivered','applied','observed','unknown']
    for(const o of safe.orders.slice(-12).reverse()){
      const card=node('div','order-row')
      const head=node('div','order-head')
      head.append(
        node('span','mono id-chip',o.order_id??'—'),
        node('strong','',ORDER_CN[o.order_type]??o.order_type??'未知军令'),
        node('span','tag tag-muted mono','刻 '+(o.tick??'—'))
      )
      const st=o.state??o.stage??'unknown'
      const stCls=st==='blocked'?'tag tag-crimson':(st==='applied'||st==='observed'||st==='in_position')?'tag tag-emerald':'tag tag-amber'
      head.append(node('span',stCls,STAGE_CN[st]??st))
      if(o.order_type==='bombard_point'){
        head.append(node('span','tag tag-amber mono','已发 '+(o.rounds_fired??'未知')+' 轮'))
      }
      card.append(head)
      const pipe=node('div','stage-pipe mono')
      for(const s of stages){
        const val=o[s+'_count']??(o[s]===true?1:o.stage===s?1:undefined)
        const pill=node('span',val?(s==='unknown'?'pipe-step warn':'pipe-step on'):'pipe-step')
        pill.textContent=(STAGE_CN[s]??s)+' '+(val??'—')
        pipe.append(pill)
      }
      if(o.blocked_count!==undefined||o.arrived_count!==undefined||o.in_position_count!==undefined){
        pipe.append(node('span','pipe-extra','阻塞 '+(o.blocked_count??'—')+' · 到位 '+(o.arrived_count??o.in_position_count??'—')))
      }
      card.append(pipe)
      ordersWrap.append(card)
    }
  }

  function renderRegistriesAndMatrix(safe){
    const regWrap=el('obs-registries')
    if(regWrap){
      regWrap.replaceChildren()
      const names=['ToolRegistry','BehaviorBlockRegistry','AdapterRegistry','GovernanceRegistry']
      const shortNames={ToolRegistry:'工具注册表',BehaviorBlockRegistry:'行为积木表',AdapterRegistry:'模组适配表',GovernanceRegistry:'治理配置表'}
      for(const k of names){
        const st=Array.isArray(safe.registries)?safe.registries.find(x=>x.registry===k)?.status:undefined
        const cls=st==='ready'?'reg-pill ready':st?'reg-pill warn':'reg-pill'
        const p=node('span',cls)
        p.append(node('span',st==='ready'?'dot dot-emerald':'dot dot-muted'),node('span','',shortNames[k]))
        regWrap.append(p)
      }
    }
    const evoWrap=el('obs-evo-chips')
    if(evoWrap){
      evoWrap.replaceChildren()
      for(const b of (safe.blocks??[])){
        evoWrap.append(node('span','evo-chip mono','积木 '+(b.block_ref??'—')+' v'+(b.version??'—')))
      }
      for(const t of (safe.templates??[])){
        evoWrap.append(node('span','evo-chip tpl mono','模板 '+(t.template_ref??'—')+' v'+(t.rev??'—')))
      }
      if(!evoWrap.children.length) evoWrap.append(node('span','muted','暂无已定型行为模板或自定义积木'))
    }
    const matrixWrap=el('obs-tool-matrix')
    if(!matrixWrap) return
    matrixWrap.replaceChildren()
    const stats=new Map()
    for(const row of (safe.tools??[])){
      if(!row.op) continue
      const prev=stats.get(row.op)||{count:0,lastOk:null}
      prev.count++
      prev.lastOk=row.ok
      stats.set(row.op,prev)
    }
    for(const group of TOOL_GROUPS){
      const box=node('div','tool-group')
      box.append(node('div','tool-group-title',group.name+' ('+group.ops.length+')'))
      const list=node('div','tool-chips')
      for(const op of group.ops){
        const st=stats.get(op)
        const cls=st?(st.lastOk===false?'tool-chip err':'tool-chip used'):'tool-chip'
        const chip=node('span',cls)
        chip.title=op+' · '+(OP_CN[op]??op)
        chip.append(node('span','tool-chip-name',OP_CN[op]??op))
        if(st) chip.append(node('span','tool-chip-cnt mono',String(st.count)))
        list.append(chip)
      }
      box.append(list)
      matrixWrap.append(box)
    }
  }

  function renderTimeline(safe){
    const tbody=el('obs-timeline-body')
    if(!tbody) return
    const items=[...(safe.tools??(safe.op||safe.event?[safe]:[]))].reverse()
    setText('obs-timeline-count','共 '+items.length+' 条')
    const filtered=items.filter(x=>{
      if(currentFilter==='ok' && x.ok!==true) return false
      if(currentFilter==='err' && x.ok!==false && !x.event && x.stage!=='pending_review') return false
      if(currentFilter==='alert' && !x.event && x.op!=='transfer_biomass' && x.op!=='vent_heat') return false
      if(currentQuery){
        const hay=[x.op,OP_CN[x.op],x.event,EVENT_CN[x.event],x.stage,STAGE_CN[x.stage],x.tick].filter(Boolean).join(' ').toLowerCase()
        if(!hay.includes(currentQuery.toLowerCase())) return false
      }
      return true
    })
    tbody.replaceChildren()
    if(!filtered.length){
      const tr=node('tr')
      const td=node('td','empty-cell','当前筛选条件下无公开事件记录。')
      td.colSpan=5
      tr.append(td)
      tbody.append(tr)
      return
    }
    for(const x of filtered.slice(0,120)){
      const tr=node('tr')
      tr.append(node('td','mono muted',x.tick!==undefined?String(x.tick):'—'))
      const nameTd=node('td')
      const mainName=x.op?(OP_CN[x.op]??x.op):(EVENT_CN[x.event]??x.event??'未知事件')
      nameTd.append(node('strong','',mainName),node('span','mono op-sub',x.op??x.event??''))
      tr.append(nameTd)
      const grp=x.op?(OP_GROUP[x.op]??'—'):'系统'
      tr.append(node('td','mono',grp==='系统'?'系统事件':(grp+' 组')))
      const stTd=node('td')
      let stText, stCls
      if(x.op==='transfer_biomass'){
        stText=x.stage==='pending_review'?'待核 / 未确认':x.stage==='in_transit'?'在途':'未确认'
        stCls=x.stage==='in_transit'?'tag tag-emerald':x.stage==='pending_review'?'tag tag-amber':'tag tag-crimson'
      }else{
        stText=STAGE_CN[x.stage]??(x.ok===true?'成功':x.ok===false?'失败':'已记录')
        stCls=x.ok===false?'tag tag-crimson':x.stage==='pending_review'?'tag tag-amber':'tag tag-emerald'
      }
      stTd.append(node('span',stCls,stText))
      tr.append(stTd)
      let summary='公开回执已记录'
      if(x.op==='transfer_biomass'){
        summary='已发出 '+(x.in_transit_count??'—')+' 笔 · 待核 '+(x.transfer_review_count??'—')+' 笔'
      }else if(x.event){
        summary='运行护栏或会话事件：'+(EVENT_CN[x.event]??x.event)
      }else if(x.ok===true){
        summary='执行通过'
      }else if(x.ok===false){
        summary='未执行或被护栏拦截'
      }
      tr.append(node('td','muted',summary))
      tbody.append(tr)
    }
  }

  function paintRich(data){
    const safe=project(data)
    latestFrame=safe
    const b={...safe,...safe.balance,...safe.production,...safe.vent_heat}
    if(safe.op==='transfer_biomass'){
      b.in_transit_count=safe.balance?.in_transit_count
      b.transfer_review_count=safe.balance?.transfer_review_count
    }
    const c=b.cooling_breakdown||{}

    renderSourceBadge()
    setText('obs-world-name',liveWorldName||'—')
    setText('obs-tick',safe.tick!==undefined?String(safe.tick):'—')
    setText('obs-reign',REIGN_CN[safe.reign_mode]??'未上报')
    setText('obs-grief',GRIEF_CN[b.structure_grief_mode]??'—')
    setText('obs-renderer',RENDERER_CN[b.renderer_status]??'—')
    const onlineMinds=b.online_minds!==undefined?b.online_minds:(Array.isArray(safe.minds)?safe.minds.filter(m=>m.online).length:undefined)
    setText('obs-minds-count',onlineMinds!==undefined?(onlineMinds+' 座在线'):'—')

    // Biomass & Energy
    setText('obs-vault-val',fmtPt(b.vault_b))
    setText('obs-vault-cap','/ '+fmtPt(b.vault_cap_b)+' 质')
    setText('obs-vault-res','预留 '+fmtPt(b.vault_reserved_b)+' 质')
    const vBar=el('obs-vault-bar')
    if(vBar) vBar.style.width=pct(b.vault_b,b.vault_cap_b).toFixed(1)+'%'

    setText('obs-energy-val',fmtPt(b.energy))
    setText('obs-energy-cap','/ '+fmtPt(b.energy_cap)+' 精')
    setText('obs-energy-regen','恢复 +'+fmtPt(b.energy_regen_per_sec,3)+'/秒')
    const eBar=el('obs-energy-bar')
    if(eBar) eBar.style.width=pct(b.energy,b.energy_cap).toFixed(1)+'%'

    setText('obs-cradle-active',b.active_cradles!==undefined?String(b.active_cradles):'—')
    setText('obs-cradle-sleep',b.suspended_cradles!==undefined?String(b.suspended_cradles):'—')
    setText('obs-cradle-upkeep',fmtPt(b.cradle_energy_upkeep_per_min)+' 精/分')
    setText('obs-recycle-info','最近回收：返还 '+fmtPt(b.refunded_b)+' 质 · 释放 '+fmtPt(b.freed_energy_upkeep_per_min)+' 精/分')

    // Thermal + Tendrils
    const readable=b.heat_readable!==false
    renderThermalGauge(b.heat,b.heat_cap,readable,b.active_vent_state??b.vent_state,b.heat_opening)
    renderTendrils(b.tendrils,b.surviving_tendril_groups)
    const coolText=readable
      ? ('原版 '+fmtNum(c.native_per_sec,1)+' + 心智 '+fmtNum(c.mind_bonus_per_sec,1)+' + 开胸 '+fmtNum(c.chest_open_bonus_per_sec,1)+' = '+fmtNum(b.cooling_per_sec??c.total_per_sec,1)+' /秒')
      : '散热读数不可用'
    setText('obs-cooling-breakdown',coolText)

    // Hatch slots
    renderHatchSlots(b.active_hatch_slots,b.max_hatch_slots,b.hatch_queue_len)

    // Networks, Forces, Matrix, Timeline
    renderMinds(safe.minds)
    renderTransfers(safe.transfers??b.transfers,b,safe.tick)
    renderForcesAndOrders(safe,b)
    renderRegistriesAndMatrix(safe)
    renderTimeline(safe)
  }

  function updateReplayBar(){
    const bar=el('obs-replay-bar')
    const pos=el('obs-replay-pos')
    const prevBtn=el('obs-prev-frame')
    const nextBtn=el('obs-next-frame')
    if(bar) bar.hidden=frames.length<2
    if(slider){
      slider.hidden=frames.length<2
      slider.max=String(Math.max(0,frames.length-1))
    }
    const idx=Number(slider?.value??0)
    if(pos) pos.textContent='第 '+(idx+1)+' / '+frames.length+' 帧 · 刻 '+(frames[idx]?.tick??'—')
    if(prevBtn) prevBtn.disabled=idx<=0
    if(nextBtn) nextBtn.disabled=idx>=frames.length-1
  }

  function loadFramesRich(rows,kind){
    let current={}
    frames=rows.slice(-256).map(row=>current=mergeFrame(current,row))
    sourceKind=kind
    if(slider){
      slider.max=String(Math.max(0,frames.length-1))
      slider.value=slider.max
    }
    updateReplayBar()
    paintRich(frames.at(-1)??{})
  }

  function stepReplay(delta){
    if(!slider||frames.length<2) return
    const next=Math.max(0,Math.min(frames.length-1,Number(slider.value)+delta))
    slider.value=String(next)
    updateReplayBar()
    paintRich(frames[next]??{})
  }

  if(slider){
    slider.oninput=()=>{
      updateReplayBar()
      paintRich(frames[Number(slider.value)]??{})
    }
  }
  el('obs-prev-frame')?.addEventListener('click',()=>stepReplay(-1))
  el('obs-next-frame')?.addEventListener('click',()=>stepReplay(1))

  async function importJsonlFile(file){
    if(!file||!/^.+\.jsonl$/i.test(file.name)||file.size>8388608){
      sourceKind='invalid'
      paintRich({})
      return
    }
    try{
      const lines=(await file.text()).split(/\r?\n/).filter(Boolean).slice(-256)
      if(!lines.length) throw Error()
      offline=true
      liveWorldName=file.name
      loadFramesRich(lines.map(JSON.parse),'replay')
    }catch{
      sourceKind='invalid'
      paintRich({})
    }
  }

  const fileInput=document.querySelector('#file')
  if(fileInput){
    fileInput.onchange=async e=>{
      const f=e.target.files?.[0]
      if(f) await importJsonlFile(f)
      fileInput.value=''
    }
  }

  // Drag & drop support for offline JSONL replay
  const dropZone=el('obs-drop-overlay')
  let dragDepth=0
  window.addEventListener('dragenter',e=>{
    if(!e.dataTransfer?.types?.includes('Files')) return
    dragDepth++
    if(dropZone) dropZone.hidden=false
  })
  window.addEventListener('dragover',e=>{
    if(e.dataTransfer?.types?.includes('Files')) e.preventDefault()
  })
  window.addEventListener('dragleave',()=>{
    dragDepth=Math.max(0,dragDepth-1)
    if(dragDepth===0 && dropZone) dropZone.hidden=true
  })
  window.addEventListener('drop',async e=>{
    dragDepth=0
    if(dropZone) dropZone.hidden=true
    const f=e.dataTransfer?.files?.[0]
    if(!f) return
    e.preventDefault()
    await importJsonlFile(f)
  })

  // Load demo sample (explicitly marked non-live, never reusing real world name)
  el('obs-load-sample')?.addEventListener('click',()=>{
    offline=true
    liveWorldName='演示样例'
    loadFramesRich(BUILTIN_SAMPLE,'sample')
  })

  el('obs-return-live')?.addEventListener('click',()=>{
    offline=false
    sourceKind='waiting'
    frames=[]
    liveWorldName=''
    updateReplayBar()
    paintRich({})
    pollLiveOnce()
  })

  for(const btn of document.querySelectorAll('[data-obs-filter]')){
    btn.addEventListener('click',()=>{
      currentFilter=btn.getAttribute('data-obs-filter')||'all'
      for(const b of document.querySelectorAll('[data-obs-filter]')) b.classList.toggle('active',b===btn)
      renderTimeline(latestFrame)
    })
  }
  el('obs-search')?.addEventListener('input',e=>{
    currentQuery=e.target.value||''
    renderTimeline(latestFrame)
  })

  async function pollLiveOnce(){
    if(offline||location.protocol==='file:') return
    try{
      if(isConsole){
        const r=await fetch('/api/public',{cache:'no-store'})
        if(!r.ok) throw Error()
        const payload=await r.json()
        liveWorldName=payload.worldName||''
        if(payload.live && payload.snapshot){
          const atTail=!slider||slider.hidden||slider.value===slider.max
          if(!offline && atTail){
            loadFramesRich([...(payload.snapshot.history??[]),payload.snapshot.current],'live')
          }
        }else if(!offline && !frames.length){
          sourceKind='waiting'
          paintRich({})
        }
      }else{
        const r=await fetch('/public',{cache:'no-store'})
        if(!r.ok) throw Error()
        const data=await r.json()
        const atTail=!slider||slider.hidden||slider.value===slider.max
        if(!offline && atTail){
          loadFramesRich([...(data.history??[]),data.current],'live')
        }
      }
    }catch{
      if(!offline && !frames.length){
        sourceKind='waiting'
        paintRich({})
      }
    }
  }

  window.MWObserver={
    loadSample:()=>el('obs-load-sample')?.click(),
    refreshLive:pollLiveOnce,
    setWorldName:name=>{if(sourceKind==='sample'||sourceKind==='replay')return; liveWorldName=name||''; setText('obs-world-name',liveWorldName||'—')}
  }

  paintRich({})
  if(location.protocol!=='file:'){
    pollLiveOnce()
    setInterval(pollLiveOnce,1500)
  }
}
