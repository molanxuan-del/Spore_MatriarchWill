import { readFileSync } from 'node:fs'
import { createHash } from 'node:crypto'
import { Compile } from 'typebox/schema'
import { check, shortId } from './files.mjs'

const forbidden = new Set(['read', 'write', 'edit', 'bash', 'grep', 'find', 'ls', 'shell', 'exec', 'apply_patch'])
export function loadManifest(path = new URL('../shared/tools-manifest.json', import.meta.url)) {
  const raw = readFileSync(path)
  const manifest = JSON.parse(new TextDecoder('utf8', { fatal: true }).decode(raw))
  check(manifest.schema === 1 && manifest.fixed_point_scale === 120000 && manifest.tools.length)
  return { ...manifest, sha256: createHash('sha256').update(raw).digest('hex') }
}
export function assertWhitelist(tools, manifest) {
  const expected = new Set(manifest.tools.map(t => shortId(t.op)))
  check(expected.size === manifest.tools.length && expected.size === tools.length)
  for (const { name } of tools) check(!forbidden.has(name.toLowerCase()) && expected.delete(name))
  check(expected.size === 0)
}
function jsonOnly(x, depth = 2) {
  if (typeof x === 'number') check(Number.isFinite(x))
  else if (typeof x === 'string') check(x.isWellFormed())
  else if (x !== null && typeof x === 'object') {
    check(depth <= 16 && (Array.isArray(x) || Object.getPrototypeOf(x) === Object.prototype))
    for (const [k, v] of Object.entries(x)) {
      check(!['__proto__', 'constructor', 'prototype'].includes(k) && k.isWellFormed())
      jsonOnly(v, depth + 1)
    }
  } else check(x === null || typeof x === 'boolean')
}
function result(details, image) {
  const content = [{ type: 'text', text: JSON.stringify(details) }]
  if (image) content.push(image)
  return { content, details }
}
const zero = { charged_b: '0', charged_e: '0' }
export function createTools({ manifest = loadManifest(), bridge, documents, supportsImages = false,
  getTurn = () => 1, describeImage, secrets = [] }) {
  const tools = manifest.tools.map(spec => {
    const { op, layer, parameters, description } = spec
    check(['java_bridge', 'node_local_docs'].includes(layer) && parameters.additionalProperties === false)
    const validator = Compile(parameters)
    function validate(args) {
      jsonOnly(args)
      check(validator.Check(args))
      if (secrets.length) {
        const data = JSON.stringify(args)
        check(!secrets.some(value => data.includes(value)))
      }
      return args
    }
    return {
      name: op, label: op, description, parameters,
      // Pi may coerce strings to numbers after prepareArguments. Reject the original input first.
      prepareArguments: validate,
      async execute(callId, args, signal) {
        let sent = false
        try {
          signal?.throwIfAborted()
          validate(args)
          const h = await bridge.verifySession()
          if (layer === 'node_local_docs') {
            const data = await documents.execute(op, args)
            await bridge.verifySession()
            return result({ ...zero, accepted: !data.error, ...data })
          }
          if (spec.requires_renderer && h.renderer_status === 'unavailable')
            return result({ ...zero, accepted: false, error: 'renderer_unavailable' })
          if (op === 'read_image' && supportsImages !== true && !describeImage)
            return result({ ...zero, accepted: false, error: 'capability_unavailable' })
          sent = true
          const receipt = await bridge.request(spec, args, getTurn(), callId, signal)
          const { session_epoch, request_id, private_result, ...publicPart } = receipt
          if (op !== 'read_image') return result({ ...publicPart, private_result })
          if (!receipt.accepted || receipt.error) return result(publicPart)
          try {
            const image = await bridge.image(args.image_id, private_result)
            signal?.throwIfAborted()
            if (!describeImage) return result(publicPart, image)
            const observation = await describeImage(image, signal)
            await bridge.verifySession()
            return result({ ...publicPart, observation })
          } catch {
            return result({ ...publicPart, error: 'not_available' })
          }
        } catch (e) {
          const error = manifest.public_errors.includes(e.message) ? e.message : sent ? 'pending_review' : 'not_available'
          return result({ ...(sent ? {} : zero), accepted: false, error, ...(error === 'stale_order' && { conflict: true }) })
        }
      }
    }
  })
  assertWhitelist(tools, manifest)
  return tools
}
