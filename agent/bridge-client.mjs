import { createHash, randomUUID } from 'node:crypto'
import { readFile, rename } from 'node:fs/promises'
import { join, resolve } from 'node:path'
import { setTimeout as delay } from 'node:timers/promises'
import { isDeepStrictEqual } from 'node:util'
import { crc32 } from 'node:zlib'
import { check, amount, shortId, directory, regular, readJson, publish, retry } from './files.mjs'

export const active = h => h?.requires_setup === false && h.reign_mode === 'active'
export const sameScope = (a, b) => a?.world_key === b?.world_key &&
  a?.session_epoch === b?.session_epoch && a?.queen_epoch === b?.queen_epoch
export async function readSession(world) {
  const root = await directory(resolve(world, 'matriarchwill'))
  const h = await readJson(join(root, 'session.json'))
  check(h.schema === 1)
  for (const k of ['world_key', 'session_epoch', 'queen_epoch']) shortId(h[k])
  amount(h.tick)
  return h
}
export function requestId(epoch, turn, call) {
  check(typeof call === 'string' && call && turn !== undefined)
  return 'r' + createHash('sha256').update(JSON.stringify([epoch, turn, call])).digest('hex').slice(0, 30)
}

export class BridgeClient {
  constructor(world, session, { manifestHash, timeoutMs = 45000, cap_b, cap_e } = {}) {
    this.world = resolve(world)
    this.root = join(this.world, 'matriarchwill')
    this.session = { ...session }
    this.dir = join(this.root, shortId(session.session_epoch))
    this.manifestHash = manifestHash
    this.timeoutMs = timeoutMs
    this.capB = cap_b
    this.capE = cap_e
  }
  async verifySession() {
    const h = await readSession(this.world)
    check(sameScope(h, this.session) && active(h), 'not_available')
    check(!this.manifestHash || h.tools_manifest_sha256 === this.manifestHash, 'capability_unavailable')
    await directory(this.dir)
    return h
  }
  async snapshot(name) {
    check(name === 'wake' || name === 'state')
    await this.verifySession()
    const data = await readJson(join(this.dir, name + '.json'))
    check(data.schema === 1 && data.session_epoch === this.session.session_epoch &&
      data.queen_epoch === this.session.queen_epoch && (name !== 'state' || data.world_key === this.session.world_key))
    return data
  }
  async request(spec, args, turn, call, signal) {
    const h = await this.verifySession()
    const { session_epoch, tick } = h
    const request_id = requestId(session_epoch, turn, call)
    const inbox = await directory(join(this.dir, 'inbox'))
    const outbox = await directory(join(this.dir, 'outbox'))
    const received = await directory(join(this.dir, 'received'))
    const filename = request_id + '.json'
    const target = join(inbox, filename), ticket = join(outbox, filename)
    const prior = await readJson(join(received, filename), true, 65536)
    const pending = await readJson(target, true, 65536)
    const op = spec.op
    let request = prior ?? pending
    if (request) {
      check(request.session_epoch === session_epoch && request.request_id === request_id &&
        request.op === op && isDeepStrictEqual(request.args, args))
    } else {
      // Only Java quotes. A dynamic zero base price never grants a free action.
      const balance = spec.pricing_mode === 'free' ? null : (await this.snapshot('state')).balance
      const cap = (total, reserved, ceiling) => {
        if (!balance) return '0'
        const available = amount(total) - amount(reserved)
        return String(ceiling !== undefined && amount(ceiling) < available ? amount(ceiling) : available > 0n ? available : 0n)
      }
      request = { schema: 1, kind: 'tool_request', session_epoch, request_id, op, args,
        expires_tick: String(amount(tick) + 200n),
        cap_b: cap(balance?.vault_b, balance?.vault_reserved_b, this.capB),
        cap_e: cap(balance?.energy, balance?.energy_reserved, this.capE) }
      if (op === 'order_force' || op === 'bombard_point') {
        request.order_id = 'o' + request_id.slice(1)
        request.expected_rev = 0
      } else if (op === 'order_status' && args.action === 'cancel') {
        request.order_id = args.order_id
        request.expected_rev = args.expected_rev
      }
    }
    amount(request.expires_tick)
    check(Buffer.byteLength(JSON.stringify(request)) <= 65536)
    signal?.throwIfAborted()
    // Never reuse an old private receipt: force Java to re-authorize the replay.
    if (await regular(ticket, 1048576, true)) {
      check(prior)
      await retry(() => rename(ticket, ticket + '.' + randomUUID() + '.prior'))
    }
    if (!pending) await publish(target, request, join(inbox, request_id + '.tmp'), async () => {
      await this.verifySession()
      signal?.throwIfAborted()
    })
    const until = Date.now() + this.timeoutMs
    do {
      signal?.throwIfAborted()
      await this.verifySession()
      const r = await readJson(ticket, true)
      if (r) {
        check(r.schema === 1 && r.kind === 'tool_result' && r.session_epoch === session_epoch &&
          r.request_id === request_id && typeof r.accepted === 'boolean')
        amount(r.charged_b)
        amount(r.charged_e)
        await this.verifySession()
        return r
      }
      await delay(20, undefined, { signal })
    } while (Date.now() < until)
    throw new Error('pending_review')
  }
  async image(id, meta) {
    const h = await this.verifySession()
    check(h.renderer_status !== 'unavailable' && meta?.image_id === id && meta.mime === 'image/png' &&
      (meta.image_path_token === undefined || meta.image_path_token === id) &&
      (meta.expires_tick === undefined || amount(h.tick) < amount(meta.expires_tick)), 'not_available')
    const path = join(await directory(join(this.dir, 'images')), shortId(id) + '.png')
    await regular(path, 2000000)
    const png = await retry(() => readFile(path))
    check(png.length >= 45 && png.length <= 2000000 && png.toString('hex', 0, 16) === '89504e470d0a1a0a0000000d49484452')
    check(png.readUInt32BE(16) === meta.width && png.readUInt32BE(20) === meta.height)
    let offset = 8, data = false, end = false
    while (offset + 12 <= png.length && !end) {
      const n = png.readUInt32BE(offset), type = png.toString('ascii', offset + 4, offset + 8)
      const crc = offset + 8 + n
      check(crc + 4 <= png.length && crc32(png.subarray(offset + 4, crc)) === png.readUInt32BE(crc))
      data ||= type === 'IDAT' && n > 0
      end = type === 'IEND' && n === 0
      offset = crc + 4
    }
    check(data && end && offset === png.length, 'not_available')
    await this.verifySession()
    return { type: 'image', mimeType: 'image/png', data: png.toString('base64') }
  }
}
