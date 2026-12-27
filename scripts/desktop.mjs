import {createServer} from 'node:http'
import {readFile,lstat,realpath} from 'node:fs/promises'
import {join,resolve} from 'node:path'
import {parseArgs} from 'node:util'
import {spawn} from 'node:child_process'
import {project,readDeskPanels} from '../dashboard/panels.mjs'
const {values:{world,port='18731',open}}=parseArgs({options:{world:{type:'string'},port:{type:'string'},open:{type:'boolean'}}})
if(!world)throw Error('请用 --world 指定存档目录')
const root=resolve(world,'matriarchwill')
async function checked(path,dir=false,lines=false){
  const s=await lstat(path)
  if(s.isSymbolicLink() || (dir?!s.isDirectory():!s.isFile()||s.nlink!==1||s.size>1048576) ||
    /(^|[\\/])(private_docs|images)([\\/]|$)/i.test(path)|| (await realpath(path)).toLowerCase()!==path.toLowerCase())throw Error()
  if(lines)return (await readFile(path,'utf8')).split(/\r?\n/).filter(Boolean).slice(-255).map(line=>project(JSON.parse(line)))
  if(!dir)return JSON.parse(await readFile(path,'utf8'))
}
async function snapshot(){
  await checked(root,true)
  const header=()=>checked(join(root,'session.json'))
  const h=await header(),epoch=h.session_epoch
  if(h.schema!==1||typeof epoch!=='string'||!/^[a-z][\w-]{0,31}$/i.test(epoch))throw Error()
  const dir=join(root,epoch)
  await checked(dir,true)
  const [state,desk]=await Promise.all(['state','desk'].map(name=>checked(join(dir,name+'.json'))))
  const history=await checked(join(dir,'replay.jsonl'),false,true).catch(()=>[])
  if([state,desk,await header()].some(x=>x.schema!==1||x.session_epoch!==epoch||x.queen_epoch!==h.queen_epoch||x.world_key!==h.world_key)||state.tick!==desk.tick)throw Error()
  const current=project({...state,...desk})
  const previous=readDeskPanels(history.map(row=>JSON.stringify(row)).join('\n'))
  return {...readDeskPanels(current,previous),current,history}
}
const html=await readFile(new URL('../dashboard/母皇意志-观察台.html',import.meta.url))
createServer(async(req,res)=>{
  res.setHeader('Cache-Control','no-store')
  res.setHeader('X-Content-Type-Options','nosniff')
  if(req.method!=='GET'||req.headers.host!=='127.0.0.1:'+port||!['/','/public'].includes(req.url))return res.writeHead(404).end()
  if(req.url==='/')return res.writeHead(200,{'Content-Type':'text/html; charset=utf-8'}).end(html)
  try{const data=await snapshot();res.writeHead(200,{'Content-Type':'application/json'}).end(JSON.stringify(data))}
  catch{res.writeHead(503).end()}
}).listen(Number(port),'127.0.0.1',()=>{
  const url='http://127.0.0.1:'+port+'/'
  console.log(url)
  if(open&&process.platform==='win32')spawn('explorer.exe',[url],{windowsHide:true})
})