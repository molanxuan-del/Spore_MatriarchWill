// Node 24. Only read the supplied cache. Gradle's writable home lives under build-work/.
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const {createHash} = require('node:crypto')
const {spawnSync} = require('node:child_process')
const {parseArgs} = require('node:util')

const {values, positionals} = parseArgs({
  options: {
    jdk: {type: 'string'}, gradle: {type: 'string'}, 'forge-cache': {type: 'string'},
    'no-daemon': {type: 'boolean'}, offline: {type: 'boolean'}, 'max-workers': {type: 'string'}
  },
  allowPositionals: true
})
const usage = 'node build-source.cjs --jdk <JDK17> --gradle <Gradle8.13> --forge-cache <offline-gradle-home>'
const paths = positionals.filter(arg => !['build', 'check', 'reobfJar'].includes(arg))
assert(paths.length <= 3 && (!values['max-workers'] || values['max-workers'] === '2'), usage)
const configFile = path.join(__dirname, 'build.local.json')
const local = fs.existsSync(configFile) ? JSON.parse(fs.readFileSync(configFile, 'utf8').replace(/^\uFEFF/, '')) : {}
function directory(name, index, env, config) {
  const input = values[name] ?? paths[index] ?? process.env[env] ?? config
  assert(typeof input === 'string' && input.length, 'Missing ' + name + '. ' + usage)
  return fs.realpathSync(input)
}
const jdk = directory('jdk', 0, 'MW_JDK17_HOME', local.jdk)
const gradle = directory('gradle', 1, 'MW_GRADLE_HOME', local.gradle)
const cache = directory('forge-cache', 2, 'MW_FORGE_CACHE', local.forgeCache ?? local['forge-cache'])
const windows = process.platform === 'win32'
const bin = name => path.join(jdk, 'bin', name + (windows ? '.exe' : ''))
const launcher = path.join(gradle, 'lib/gradle-launcher-8.13.jar')
for (const file of [bin('java'), bin('javac'), bin('jar'), launcher]) assert(fs.statSync(file).isFile())
assert(/^JAVA_VERSION="17[."]/m.test(fs.readFileSync(path.join(jdk, 'release'), 'utf8')), 'JDK 17 required')

const work = path.join(__dirname, 'build-work')
fs.mkdirSync(work, {recursive: true})
const run = fs.mkdtempSync(path.join(work, 'forge-'))
const home = path.join(run, 'home'), tmp = path.join(run, 'tmp'), gradleHome = path.join(run, 'gradle')
for (const dir of [home, tmp, gradleHome]) fs.mkdirSync(dir)
console.log('Isolated build:', run)
// Do not import user init scripts, machine settings, daemon state, lock files or links.
for (const area of ['modules-2', 'forge_gradle']) {
  const source = path.join(cache, 'caches', area)
  fs.cpSync(source, path.join(gradleHome, 'caches', area), {
    recursive: true, force: false, errorOnExist: true,
    filter(file) {
      assert(!fs.lstatSync(file).isSymbolicLink(), 'Cache symlink not allowed')
      return !file.endsWith('.lock') && path.basename(file) !== 'gc.properties'
    }
  })
}

const opts = ['-Djava.io.tmpdir=' + tmp, '-Duser.home=' + home, '-Dfile.encoding=UTF-8', '-XX:-UsePerfData']
const root = process.env.SystemRoot
const env = {
  JAVA_HOME: jdk, GRADLE_USER_HOME: gradleHome, HOME: home, USERPROFILE: home, TMPDIR: tmp, TEMP: tmp, TMP: tmp,
  PATH: [path.join(jdk, 'bin'), ...(windows ? [path.join(root, 'System32')] : ['/bin', '/usr/bin'])].join(path.delimiter)
}
if (windows) Object.assign(env, {SystemRoot: root, WINDIR: root})
function execute(program, args, cwd) {
  const result = spawnSync(program, args, {cwd, env, windowsHide: true, stdio: 'inherit'})
  if (result.error) throw result.error
  if (result.status !== 0) process.exit(result.status || 1)
}
const jvm = ['-Xmx1800m', ...opts].map(v => '"' + v.replaceAll('\\', '/') + '"').join(' ')
execute(bin('java'), [...opts, '-Xmx256m', '-cp', launcher, 'org.gradle.launcher.GradleMain',
  '--no-daemon', '--offline', '--max-workers=2', '--console=plain', '-Dorg.gradle.jvmargs=' + jvm,
  '-Dorg.gradle.java.installations.auto-detect=false', '-Dorg.gradle.java.installations.auto-download=false',
  '--project-cache-dir', path.join(run, 'project'), 'build', 'reobfJar'
], __dirname)

const release = path.join(__dirname, 'output/libs/matriarchwill-0.2.0.jar')
const reobf = path.join(__dirname, 'output/reobfJar/output.jar')
const bytes = fs.readFileSync(release)
assert(bytes.length && bytes.equals(fs.readFileSync(reobf)), 'Release and reobfJar output differ')
const mixins = ['perception', 'hatch', 'fire', 'natural', 'evolution'].map(n => 'matriarchwill.' + n + '.mixins.json')
execute(bin('jar'), [...opts.map(opt => '-J' + opt), 'xf', release,
  'META-INF/MANIFEST.MF', 'shared/tools-manifest.json', ...mixins], run)
const manifest = fs.readFileSync(path.join(run, 'META-INF/MANIFEST.MF'), 'utf8').replace(/\r?\n /g, '')
assert.equal(/^MixinConfigs: (.+)$/m.exec(manifest)?.[1], mixins.join(','))
for (const name of mixins) assert(fs.statSync(path.join(run, name)).size > 0)
assert(fs.readFileSync(path.join(run, 'shared/tools-manifest.json')).equals(
  fs.readFileSync(path.join(__dirname, 'shared/tools-manifest.json'))), 'Stale tool manifest')
console.log('MixinConfigs 5/5, tool manifest identical')
console.log(release, '==', reobf, bytes.length, 'bytes', 'SHA-256', createHash('sha256').update(bytes).digest('hex'))
