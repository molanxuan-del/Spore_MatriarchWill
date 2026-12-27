const statusLine=document.querySelector('small'), grid=document.querySelector('main'), slider=document.querySelector('#time')
let frames=[],offline=location.protocol==='file:'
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