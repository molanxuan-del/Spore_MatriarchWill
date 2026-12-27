import assert from 'node:assert/strict'
import {parseArgs} from 'node:util'
import {join,resolve,dirname,basename,relative} from 'node:path'
import {readFileSync,existsSync,mkdtempSync} from 'node:fs'
import {execFileSync} from 'node:child_process'
import {zip,dist,hash,files,omit,required} from './build.mjs'
const {values:v}=parseArgs({options:{zip:{type:'string'}}})
const archive=resolve(v.zip),dir=dirname(archive)
const read=f=>readFileSync(f,'utf8')
assert.equal(read(join(dir,'SHA256SUMS.txt')).trim(),hash(archive)+'  '+basename(archive),'整包散列不符')
const unpack=mkdtempSync(join(dir,'verify-')),home=join(unpack,'母皇 Agent')
zip('extract',archive,unpack)
for(const f of ['LICENSE','第一次打开请读.txt','mods/matriarchwill-0.2.0.jar','母皇 Agent/runtime',...required.map(x=>'母皇 Agent/'+x)])assert(existsSync(join(unpack,f)),'缺少 '+f)
if(existsSync(join(home,'runtime/node.exe'))){
  for(const f of ['runtime/LICENSE','agent/node_modules/@earendil-works/pi-agent-core/package.json','agent/node_modules/@earendil-works/pi-ai/package.json'])assert(existsSync(join(home,f)),'缺少便携依赖 '+f)
}
const manifest=join(unpack,'SHA256SUMS.txt')
const mod=join(unpack,'mods/matriarchwill-0.2.0.jar')
const resources=mkdtempSync(join(dir,'mod-'))
zip('extract',mod,resources)
assert.equal(hash(join(resources,'shared/tools-manifest.json')),hash(join(home,'shared/tools-manifest.json')),'JAR 与 Agent 清单不一致')
assert.equal(hash(join(home,'shared/tools-manifest.json')),hash(join(dist,'../shared/tools-manifest.json')),'发行包与工作树清单不一致')
assert.match(read(join(resources,'META-INF/mods.toml')), /^version="0\.2\.0"$/m)
assert.equal(JSON.parse(read(join(home,'agent/package.json'))).version,'0.2.0')
if(existsSync(join(home,'runtime/node.exe'))){
  for(const name of ['pi-agent-core','pi-ai']){
    const pkg=join(home,'agent/node_modules/@earendil-works',name,'package.json')
    assert.equal(JSON.parse(read(pkg)).version,'0.80.3','Pi 版本不匹配')
  }
}
const actual=[]
for(const f of files(unpack)){
  if(f===manifest)continue
  const rel=relative(unpack,f).replaceAll('\\','/')
  assert(!omit(rel),'禁止发行 '+rel)
  actual.push(hash(f)+'  '+rel)
  if(/\.(jar|exe|node|wasm|png|jpg|gif|woff2?)$/i.test(f))continue
  const body=read(f).replaceAll('\\\\','\\')
  const privatePath=/[a-z]:[\\/](?:Users[\\/](?!Public\b|Default\b|example\b)[^\\/\s"']+|Android\b|我的世界)/i
  const credentials=/(?:\bsk-[a-z0-9_-]{20,}|\bgh[pousr]_[a-z0-9]{30,}|-----BEGIN (?:RSA )?PRIVATE KEY-----|["'](?:api[_-]?key|authorization|x-opencode-session|access_token)["']\s*:\s*["'](?!YOUR_)[^"'\r\n]{8,}["'])/i
  assert(!privatePath.test(body)&&!credentials.test(body),'疑似路径或凭据 '+rel)
}
assert.deepEqual(actual.sort(),read(manifest).trim().split(/\r?\n/).sort(),'文件清单不符')
assert.equal(hash(join(home,'launch.mjs')),hash(join(dist,'launch.mjs')),'启动器版本不一致')
const env={...process.env}
delete env.NODE_OPTIONS
delete env.MW_API_KEY
execFileSync(process.execPath,['launch.mjs','--check-only','--config','config.example.json'],{cwd:home,env,stdio:'inherit'})
console.log('PASS',actual.length,'files · SHA256 / structure / public text / launcher')