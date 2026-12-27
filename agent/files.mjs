import { open, unlink, lstat, mkdir, readFile, rename, writeFile } from 'node:fs/promises'
import { randomUUID } from 'node:crypto'
import { setTimeout as delay } from 'node:timers/promises'

export function check(ok, code = 'invalid_request') {
  if (!ok) throw new Error(code)
}
export function shortId(s) {
  check(typeof s === 'string' && /^[a-zA-Z][a-zA-Z0-9_-]{0,31}$/.test(s) &&
    !/^(con|prn|aux|nul|com\d|lpt\d)$/i.test(s))
  return s
}
export function amount(s) {
  check(typeof s === 'string' && /^(0|[1-9]\d{0,18})$/.test(s) && BigInt(s) <= 9223372036854775807n)
  return BigInt(s)
}
export async function retry(fn) {
  for (let i = 0; ; i++) {
    try { return await fn() }
    catch (e) {
      if (i >= 6 || !['EBUSY', 'EACCES', 'EPERM'].includes(e.code)) throw e
      await delay(5 * 2 ** i)
    }
  }
}
export async function directory(path, create = false) {
  if (create) {
    try { await mkdir(path, { mode: 0o700 }) }
    catch (e) { if (e.code !== 'EEXIST') throw e }
  }
  check((await lstat(path)).isDirectory(), 'not_available')
  return path
}
export async function regular(path, max, optional = false) {
  const stat = await lstat(path).catch(e => {
    if (!optional || e.code !== 'ENOENT') throw e
  })
  if (stat) check(stat.isFile() && stat.nlink === 1 && stat.size <= max, 'not_available')
  return stat
}
export async function readJson(path, optional = false, max = 1024 * 1024) {
  return retry(async () => {
    if (!await regular(path, max, optional)) return undefined
    return JSON.parse(new TextDecoder('utf8', { fatal: true }).decode(await readFile(path)))
  })
}
export async function publish(path, data, tmp = path + '.' + randomUUID() + '.tmp', beforeRename) {
  return publishText(path, JSON.stringify(data), tmp, beforeRename)
}
export async function publishText(path, data, tmp = path + '.' + randomUUID() + '.tmp', beforeRename) {
  await retry(() => writeFile(tmp, data, { flag: 'wx', mode: 0o600, flush: true }))
  try {
    await beforeRename?.()
    await retry(() => rename(tmp, path))
  } catch (error) {
    await retry(() => unlink(tmp)).catch(() => {})
    throw error
  }
}

// Never break somebody else's lock, including an incomplete one left by a crash.
export async function exclusive(target, transact) {
  const path = target + '.lock'
  let lock
  for (let i = 0; !lock; i++) {
    try { lock = await open(path, 'wx', 0o600) }
    catch (error) {
      if (error.code !== 'EEXIST') throw error
      if (i >= 12) {
        const owner = await readJson(path,true,512).catch(() => undefined)
        const pid = Number.isSafeInteger(owner?.pid) ? owner.pid : '?'
        const time = Number.isSafeInteger(owner?.timestamp) ? owner.timestamp : '?'
        throw Object.assign(new Error('pending_review'), {
          hint: '写锁仍占用，请管理员核对 PID ' + pid + ' 和时间戳 ' + time + '，停服备份后人工检查残锁。'
        })
      }
      await delay(10 + i * 3)
    }
  }
  try {
    await lock.writeFile(JSON.stringify({pid:process.pid, timestamp:Date.now()}))
    await lock.sync()
    return await transact()
  } finally {
    await lock.close()
    await retry(() => unlink(path))
  }
}
