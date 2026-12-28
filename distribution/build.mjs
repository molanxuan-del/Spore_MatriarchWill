import {parseArgs} from 'node:util'
import {resolve,join,dirname,relative,basename} from 'node:path'
import {fileURLToPath} from 'node:url'
import {createHash} from 'node:crypto'
import {execFileSync} from 'node:child_process'
import {mkdirSync,readFileSync,writeFileSync,copyFileSync,readdirSync,mkdtempSync,lstatSync,existsSync} from 'node:fs'
import assert from 'node:assert/strict'

export const dist=dirname(fileURLToPath(import.meta.url)), root=dirname(dist)
export const hash=f=>createHash('sha256').update(readFileSync(f)).digest('hex')
export const excluded=/(^|[\\/])(config\.local\.json|\.env[^\\/]*|private_docs|images|\.cache|\.bin|\.git|coverage|__tests__|tests?|fixtures?|\.package-lock\.json|[^\\/]*[.-]test\.[cm]?js|[^\\/]*\.(?:d\.[cm]?ts|map|log|tmp|pem|key))([\\/]|$)/i
// Pi imports this code at startup. Other images/ paths, including siblings, remain private.
const piImageLoader='母皇 Agent/agent/node_modules/@earendil-works/pi-ai/dist/providers/images/register-builtins.js'
export function omit(path,directory=false){
  const rel=path.replaceAll('\\','/')
  if(directory?piImageLoader.startsWith(rel+'/'):rel===piImageLoader)return false
  return excluded.test(rel)
}
export function zip(action,archive,dir){
  const command=`$ErrorActionPreference='Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$z=$env:MW_ZIP
$d=$env:MW_DIR
if($env:MW_ACTION -eq 'create'){
 [IO.Compression.ZipFile]::CreateFromDirectory($d,$z,[IO.Compression.CompressionLevel]::Fastest,$false,[Text.Encoding]::UTF8)
}else{
 $a=[IO.Compression.ZipFile]::OpenRead($z)
 try{
  $seen=@{}
  foreach($e in $a.Entries){
   $n=$e.FullName.Replace('\\','/')
   if($n -match '(^/|:|(^|/)\\.{1,2}(/|$)|[. ](/|$)|[\\x00-\\x1f])' -or $seen.ContainsKey($n)){throw 'unsafe archive'}
   $seen[$n]=1
  }
 }finally{$a.Dispose()}
 [IO.Compression.ZipFile]::ExtractToDirectory($z,$d)
}`
  execFileSync('powershell.exe',['-NoProfile','-NonInteractive','-Command',command],{windowsHide:true,env:{...process.env,MW_ACTION:action,MW_ZIP:resolve(archive),MW_DIR:resolve(dir)}})
}
export function files(dir){
  return readdirSync(dir,{recursive:true,withFileTypes:true}).filter(e=>e.isFile()).map(e=>join(e.parentPath,e.name))
}
export const required=['config.example.json','launch.mjs','console-server.mjs','spectator-service.mjs','manual-executor.mjs','console-ui.html','启动母皇.cmd','先读我.txt','runtime.json','Pi-LICENSE.txt','shared/tools-manifest.json','scripts/desktop.mjs','scripts/打开只读看板.cmd','dashboard/母皇意志-观察台.html','dashboard/panels.mjs','dashboard/viewer.mjs','dashboard/format.cjs','dashboard/sample-replay.jsonl','agent/main.mjs','agent/package.json','agent/bridge-client.mjs','agent/providers.mjs','agent/files.mjs','agent/tools.mjs','agent/documents.mjs','agent/math-sandbox.mjs','agent/pi-runner.mjs','agent/system-prompt.mjs']
function build(){
  const {values:v}=parseArgs({options:Object.fromEntries(['mod-jar','node-zip','out','version'].map(k=>[k,{type:'string'}]))})
  const version=v.version??'0.2.0-B3.1'
  assert(/^[\w.-]+$/.test(version)&&v['mod-jar']&&v.out,'--mod-jar JAR --out DIR [--node-zip ZIP] [--version VERSION]')
  const spec=JSON.parse(readFileSync(join(root,'shared/tools-manifest.json'),'utf8'))
  assert.equal(version,spec.version+'-B3.1','Mod 和发行版号不匹配')
  assert.equal(spec.tools.length,31)
  const out=resolve(v.out),name='Spore-MatriarchWill-'+version+'-Windows-x64.zip'
  mkdirSync(out,{recursive:true})
  assert(!existsSync(join(out,name))&&!existsSync(join(out,'SHA256SUMS.txt')),'请指定新的输出目录')
  const temp=mkdtempSync(join(out,'stage-')),pack=join(temp,'pack'),home=join(pack,'母皇 Agent')
  function copy(src,dst){
    const s=lstatSync(src)
    if(omit(relative(pack,dst),s.isDirectory()))return
    assert(!s.isSymbolicLink(),'拒绝符号链接')
    if(s.isDirectory()){
      for(const f of readdirSync(src))copy(join(src,f),join(dst,f))
    }else{
      assert(s.isFile())
      mkdirSync(dirname(dst),{recursive:true})
      copyFileSync(src,dst,1)
    }
  }
  copy(resolve(v['mod-jar']),join(pack,'mods/matriarchwill-0.2.0.jar'))
  copy(join(root,'LICENSE'),join(pack,'LICENSE'))
  copy(join(dist,'先读我.txt'),join(pack,'第一次打开请读.txt'))
  for(const f of required.filter(f=>!f.startsWith('agent/')))copy(join(f.includes('/')?root:dist,f),join(home,f))
  for(const f of readdirSync(join(root,'agent'))){
    if(f==='node_modules'&&!v['node-zip'])continue
    if(required.includes('agent/'+f)||['package-lock.json','node_modules'].includes(f))copy(join(root,'agent',f),join(home,'agent',f))
  }
  for(const f of required)assert(existsSync(join(home,f)),'缺少 '+f)
  mkdirSync(join(home,'runtime'))
  if(v['node-zip']){
    assert(existsSync(join(home,'agent/node_modules/@earendil-works/pi-agent-core/package.json')),'请先安装 Pi 生产依赖')
    const runtime=join(temp,'node')
    zip('extract',v['node-zip'],runtime)
    const nodes=files(runtime).filter(f=>basename(f)==='node.exe')
    assert.equal(nodes.length,1)
    for(const f of ['node.exe','LICENSE'])copy(join(dirname(nodes[0]),f),join(home,'runtime',f))
  }else console.log('轻量源包，使用系统 Node >=22.19，启动前在 agent 目录 npm install --omit=dev')
  const sums=files(pack).sort().map(f=>hash(f)+'  '+relative(pack,f).replaceAll('\\','/'))
  writeFileSync(join(pack,'SHA256SUMS.txt'),sums.join('\n')+'\n')
  const archive=join(out,name)
  zip('create',archive,pack)
  writeFileSync(join(out,'SHA256SUMS.txt'),hash(archive)+'  '+name+'\n',{flag:'wx'})
  console.log(archive)
}
if(resolve(process.argv[1])===fileURLToPath(import.meta.url))build()