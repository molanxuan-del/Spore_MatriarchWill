import { createHash } from 'node:crypto'
import { mkdir, mkdtemp, writeFile, readdir, readFile, rename } from 'node:fs/promises'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { setTimeout as delay } from 'node:timers/promises'
import { BridgeClient } from '../bridge-client.mjs'
import { loadManifest } from '../tools.mjs'
import { publish, readJson } from '../files.mjs'

export const root = fileURLToPath(new URL('../../', import.meta.url))
export const work = process.env.MW_TEST_WORK === 'wave4-fix4' ? join(root,'agent','.tmp','wave4-fix4') : join(root,'build-work','lane-f')
export async function temp() {
  await mkdir(work, { recursive: true })
  return mkdtemp(join(work, 'world-'))
}
export const png = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII='
export async function fixture(world = undefined, options = {}) {
  world ??= await temp()
  const session = { schema: 1, world_key: 'world1', session_epoch: 'ep1', queen_epoch: 'q1', tick: '9007199254740993',
    reign_mode: 'active', renderer_status: 'local_client', memory_policy: 'reset', requires_setup: false,
    tools_manifest_sha256: loadManifest().sha256, ...options }
  const bridge = new BridgeClient(world, session, { timeoutMs: 3000 })
  const { dir } = bridge
  for (const d of ['inbox', 'outbox', 'received', 'images']) await mkdir(join(dir, d), { recursive: true })
  const balance = { energy: '2160000', energy_reserved: '0', vault_b: '9007199254740999', vault_reserved_b: '1' }
  const wake = { ...session, wake: true, wake_id: 'wake_1', balance }
  await publish(join(dir, 'state.json'), { ...session, balance })
  await publish(join(dir, 'wake.json'), wake)
  await publish(join(bridge.root, 'session.json'), session)
  return { world, session, bridge, dir, wake }
}
export async function until(fn, timeout = 10000) {
  const end = Date.now() + timeout
  while (Date.now() < end) {
    const result = await fn()
    if (result) return result
    await delay(15)
  }
  throw new Error('fixture timeout')
}
export async function respond(dir, override = {}) {
  const name = await until(async () => (await readdir(join(dir, 'inbox'))).find(f => f.endsWith('.json')))
  const file = join(dir, 'received', name)
  await rename(join(dir, 'inbox', name), file)
  const request = await readJson(file)
  const { request_id, session_epoch, args } = request
  if (args.image_id) await writeFile(join(dir, 'images', args.image_id + '.png'), Buffer.from(png, 'base64'))
  const private_result = args.image_id ? { image_id: args.image_id, image_path_token: args.image_id,
    width: 1, height: 1, captured_tick: '1', sha256: createHash('sha256').update(Buffer.from(png,'base64')).digest('hex'), mime: 'image/png' } : { secret: 'PRIVATE_BODY' }
  await publish(join(dir, 'outbox', name), { schema: 1, kind: 'tool_result', request_id, session_epoch,
    accepted: true, charged_b: '0', charged_e: args.image_id ? '960000' : '0', public_result: {}, private_result, ...override })
  return request
}
export const replay = dir => readFile(join(dir, 'replay.jsonl'), 'utf8')
