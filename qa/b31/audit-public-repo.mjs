import { execFileSync } from 'node:child_process'
import { lstatSync, readFileSync, readdirSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { parseArgs } from 'node:util'

const { values } = parseArgs({ options: { repo: { type: 'string', default: '.' } } })
const root = resolve(values.repo)
function* walk(dir = '') {
  for (const item of readdirSync(join(root, dir), { withFileTypes: true })) {
    if (item.name === '.git') continue
    const path = dir + item.name
    if (item.isDirectory()) yield* walk(path + '/')
    else yield path
  }
}
function files() {
  const git = (...args) => execFileSync('git', args, {
    cwd: root, encoding: 'utf8', maxBuffer: 64 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe']
  })
  try {
    if (git('rev-parse', '--show-prefix').trim() === '')
      return new Set(git('ls-files', '-z', '--cached', '--others', '--exclude-standard').split('\0').filter(Boolean))
  } catch (error) {
    if (!error.stderr?.includes('not a git repository') && error.code !== 'ENOENT') throw error
  }
  return walk()
}

const required = new Set(['LICENSE', 'README.md', 'CONTRIBUTING.md', '.github/workflows/ci.yml'])
const forbidden = /(?:\.(?:jar|zip)$|(?:^|\/)(?:node_modules|config\.local\.json|build-work|private_docs)(?:\/|$))/i
const rules = [
  ['private path', /(?:c:[\\/]+users[\\/]+|f:[\\/]+\u6211\u7684\u4e16\u754c|e:[\\/]+android|\u58a8\u5170\u8f69)/i],
  ['credential', /sk-[A-Za-z0-9_-]{20,}|ghp_[A-Za-z0-9]{12,}|AIza[\w-]{16,}|github_pat_[\w]{20,}|\bBearer[ \t]+[A-Za-z0-9._~+/-]{12,}/i]
]
let violations = 0
function report(path, line, reason) {
  console.error(path + ':' + line + ': ' + reason)
  violations++
}
let count = 0
for (const path of files()) {
  count++
  if (forbidden.test(path)) report(path, 1, 'forbidden file')
  for (const [label, pattern] of rules) if (pattern.test(path)) report(path, 1, label)
  const full = join(root, path)
  if (!lstatSync(full, { throwIfNoEntry: false })?.isFile()) {
    report(path, 1, 'missing or non-regular file')
    continue
  }
  const data = readFileSync(full)
  const body = data.toString(data[0] === 255 && data[1] === 254 ? 'utf16le' : 'utf8')
  if (required.delete(path)) {
    if (!body.trim()) report(path, 1, 'empty required file')
    if (path === 'LICENSE' && !/GNU GENERAL PUBLIC LICENSE\s+Version 3\b/.test(body))
      report(path, 1, 'missing GPL v3 heading')
  }
  body.split(/\r\n?|\n/).forEach((line, index) => {
    for (const [label, pattern] of rules) if (pattern.test(line)) report(path, index + 1, label)
  })
}
for (const path of required) report(path, 1, 'missing required file')
console.log('Public audit:', count, 'files,', violations, 'violations')
if (violations) process.exitCode = 1
