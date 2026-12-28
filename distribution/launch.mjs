import {existsSync,readFileSync,writeFileSync,statSync} from 'node:fs'
import {resolve,join} from 'node:path'
import {fileURLToPath} from 'node:url'
import {parseArgs} from 'node:util'
import {createInterface} from 'node:readline/promises'
import {Writable} from 'node:stream'
import {spawn} from 'node:child_process'
import {setTimeout as delay} from 'node:timers/promises'

const here=fileURLToPath(new URL('.',import.meta.url))
const base=existsSync(join(here,'agent'))?here:resolve(here,'..')
const agent=join(base,'agent'),example=join(here,'config.example.json')
const read=file=>JSON.parse(readFileSync(file,'utf8').replace(/^\uFEFF/,''))
const requireOk=(ok,msg)=>{if(!ok)throw new Error(msg)}
async function wizard(path){
  let muted=false
  const output=new Writable({write(chunk,encoding,done){if(!muted)process.stdout.write(chunk);done()}})
  const rl=createInterface({input:process.stdin,output,terminal:true,historySize:0})
  const ask=async(q,d='')=>(await rl.question(q+(d?' ['+d+'] ':' '))).trim()||d
  try{
    const c=read(example)
    c.provider=await ask('Provider (opencode-go/openai/anthropic/gemini/openai-compatible)',c.provider)
    const models={'opencode-go':c.model,openai:'gpt-4.1-mini',anthropic:'claude-sonnet-4-6',gemini:'gemini-2.5-flash','openai-compatible':''}
    requireOk(Object.hasOwn(models,c.provider),'未知 Provider')
    c.model=await ask('Model',models[c.provider])
    if(c.provider!=='opencode-go'){delete c.baseUrl;c.supportsImages='auto'}
    if(c.provider==='openai-compatible')c.baseUrl=await ask('HTTPS 接口地址')
    if(!process.env.MW_API_KEY){
      process.stdout.write('API Key（隐藏输入，将明文保存至本地配置） ')
      muted=true
      c.apiKey=await ask('')
      muted=false
      console.log()
      requireOk(c.apiKey&&!/^YOUR_/.test(c.apiKey),'缺少密钥')
    }
    c.worldDir=(await ask('存档目录（包含 level.dat 的文件夹）')).replace(/^"|"$/g,'')
    requireOk(c.worldDir&&statSync(c.worldDir).isDirectory(),'请选择存档目录')
    c.worldDir=resolve(c.worldDir)
    validate(c)
    writeFileSync(path,JSON.stringify(c,null,2),{flag:'wx',mode:0o600})
  }finally{rl.close()}
}
function validate(c){
  requireOk(typeof c.model==='string'&&c.model.trim()&&typeof c.provider==='string'&&c.provider,'配置缺少模型或服务商')
  requireOk(c.provider!=='openai-compatible'||c.baseUrl,'缺少接口地址')
  if(c.baseUrl){const url=new URL(c.baseUrl);requireOk(url.protocol==='https:'&&!url.username&&!url.password&&!url.search&&!url.hash,'请使用无凭据的 HTTPS 地址')}
  for(const key of ['dailyCostUsdCap','maxApiCallsPerHour','maxToolCallsPerTurn'])requireOk(Number.isFinite(c.limits?.[key])&&c.limits[key]>=0,'费用限制无效')
}
async function runWebConsole(v){
  const [major,minor]=process.versions.node.split('.').map(Number)
  requireOk(major>22||major===22&&minor>=19,'需要 Node >=22.19')
  const {startConsoleServer}=await import(new URL('./console-server.mjs',import.meta.url))
  const port=v.port!==undefined?Number(v.port):18765
  requireOk(Number.isInteger(port)&&port>=0&&port<=65535,'端口参数无效')
  const server=await startConsoleServer({
    base,
    configPath:v.config?resolve(v.config):undefined,
    port,
    open:!v['no-open']
  })
  console.log('母皇控制台已打开：'+server.url)
  console.log('关闭此窗口将停止本地控制台与 Agent。')
  const shutdown=async()=>{
    await server.close().catch(()=>{})
    process.exit(0)
  }
  process.once('SIGINT',shutdown)
  process.once('SIGTERM',shutdown)
}
async function main(){
  const {values:v}=parseArgs({options:{
    config:{type:'string'},
    world:{type:'string'},
    mode:{type:'string'},
    port:{type:'string'},
    'check-only':{type:'boolean'},
    cli:{type:'boolean'},
    web:{type:'boolean'},
    'no-open':{type:'boolean'}
  }})
  const check=Boolean(v['check-only'])
  const headlessFlags=Boolean(v.config||v.world||v.mode)
  const useWeb=Boolean(v.web)||(!check&&!v.cli&&!headlessFlags)
  if(useWeb){
    await runWebConsole(v)
    return
  }
  const local=[here,agent].map(x=>join(x,'config.local.json'))
  let path=v.config?resolve(v.config):local.find(existsSync)
  if(!path&&(check||v.mode==='mock'))path=example
  if(!path&&process.stdin.isTTY&&process.stdout.isTTY){path=local[0];await wizard(path)}
  requireOk(path,'请指定 --config 或双击启动母皇.cmd')
  const config=read(path),mode=v.mode??config.mode??'live'
  validate(config)
  requireOk(['live','mock'].includes(mode),'模式应为 live 或 mock')
  const entry=join(agent,'main.mjs')
  const [major,minor]=process.versions.node.split('.').map(Number)
  requireOk(major>22||major===22&&minor>=19,'需要 Node >=22.19')
  if(check){
    requireOk(existsSync(entry),'缺少 Agent 入口')
    requireOk(existsSync(join(here,'console-server.mjs'))&&existsSync(join(here,'spectator-service.mjs'))&&existsSync(join(here,'console-ui.html')),'缺少本地 Web 控制台文件')
    const manifest=read(join(base,'shared/tools-manifest.json'))
    const names=new Set(manifest.tools.map(t=>t.op))
    requireOk(manifest.version==='0.2.0' && names.size===31 && names.has('vent_heat') && manifest.tools.length===31 &&
      manifest.tools.filter(t=>t.layer==='java_bridge').length===24 &&
      manifest.tools.filter(t=>t.layer==='node_local_docs').length===6 && manifest.tools.some(t=>t.op==='math_sandbox'&&t.layer==='node_local'),'需要 0.2.0 的 31 项工具清单')
    if(existsSync(join(here,'runtime/node.exe'))){
      const {createRunner}=await import('./agent/pi-runner.mjs')
      const {createTools}=await import('./agent/tools.mjs')
      requireOk(typeof createRunner==='function'&&createTools({manifest}).length===31,'便携 Pi 依赖或工具装配不完整')
    }
    console.log('配置、清单与 Agent 入口检查通过，未连接模型。')
    return
  }
  requireOk(existsSync(entry),'缺少 agent/main.mjs，请使用完整发行包')
  requireOk(v.world||config.worldDir||config.world,'请通过 --world 指定存档目录')
  const world=resolve(v.world||config.worldDir||config.world)
  requireOk(statSync(world).isDirectory(),'存档目录无效')
  const key=process.env.MW_API_KEY||config.apiKey
  requireOk(mode==='mock'||typeof key==='string'&&key.trim()&&!/^YOUR_/.test(key),'请配置有效 API Key')
  console.log('等待母皇诞生与授权。请在游戏输入 /matriarchwill setup [standard|hardcore|safe_base]，例如 /matriarchwill setup standard')
  const {readSession,active}=await import(new URL((base===here?'./':'../')+'agent/bridge-client.mjs',import.meta.url))
  let previous
  for(;;){
    const h=await readSession(world).catch(()=>null)
    if(active(h)&&previous?.session_epoch===h.session_epoch&&BigInt(h.tick)>BigInt(previous.tick))break
    previous=active(h)?h:null
    await delay(1000)
  }
  const node=join(base,'runtime/node.exe')
  const child=spawn(existsSync(node)?node:process.execPath,[entry,'--config',path,'--world',world,'--mode',mode],{stdio:'inherit'})
  child.on('exit',code=>{process.exitCode=code??1})
  child.on('error',()=>{console.error('Agent 进程启动失败');process.exitCode=1})
}
main().catch(e=>{console.error(e.constructor===Error&&!e.code?e.message:'启动失败，请检查配置、目录及运行时。');process.exitCode=1})
