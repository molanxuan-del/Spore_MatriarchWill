import { readFileSync } from 'node:fs'
import { createHash } from 'node:crypto'
import { mathSandbox } from './math-sandbox.mjs'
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
  getTurn = () => 1, beforeEffect, describeImage, secrets = [] }) {
  const tools = manifest.tools.map(spec => {
    const { op, layer, parameters, description } = spec
    check(parameters.additionalProperties === false)
    check(spec.group === 'B'
      ? layer === (op === 'math_sandbox' ? 'node_local' : 'node_local_docs')
      : layer === 'java_bridge' && op !== 'math_sandbox')
    const validator = Compile(parameters)
    function validate(args) {
      jsonOnly(args)
      if (!validator.Check(args)) throw Object.assign(new Error('invalid_request'), { code: 'INVALID_ARGUMENT', hint: 'INVALID_ARGUMENT' })
      if (op === 'bombard_point' && args.aim.kind !== 'XYZ') check(args.aim.range_min < args.aim.range_max)
      if (op === 'edit_behavior') for (const rule of args.rules ?? []) {
        for (const {id,params:p} of rule.conditions) {
          if (id === 'visible_target_dist_in' && p.min !== undefined && p.max !== undefined) check(p.min <= p.max)
          if (id === 'self_hp_ratio_lt' || id === 'self_hp_lt' && p.ratio) check(p.value <= 1)
        }
        for (const {id,params:p} of rule.actions) {
          if (id === 'kite_at_range') check(p.min_dist < p.max_dist)
          if (id === 'emit_alert') check(p.tag.length <= 64)
        }
      }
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
          await bridge.verifySession()
          const effect = (spec.mutates_state || spec.pricing_mode !== 'free') &&
            !(op === 'math_sandbox' && ['eval','run','list'].includes(args.action))
          const register = effect && beforeEffect ? () => beforeEffect(spec,callId) : undefined
          if (layer !== 'java_bridge') await register?.()
          if (layer === 'node_local') {
            const data = await mathSandbox(args, documents)
            await bridge.verifySession()
            return result({ ...zero, accepted: true, ...data })
          }
          if (layer === 'node_local_docs') {
            const data = await documents.execute(op, args)
            await bridge.verifySession()
            return result({ ...zero, accepted: !data.error, ...data })
          }
          // Java checks the current eye and image before reporting renderer availability.
          if (op === 'read_image' && supportsImages !== true && !describeImage)
            return result({ ...zero, accepted: false, error: 'capability_unavailable' })
          const receipt = await bridge.request(spec, args, getTurn(), callId, signal, async () => {
            await register?.()
            sent = true
          })
          const { session_epoch, request_id, private_result, ...publicPart } = receipt
          // Older persisted orders used ref for filtered members.
          if (op === 'order_force' && Array.isArray(private_result?.rejected)) {
            private_result.rejected = private_result.rejected.map(({ref,...member}) =>
              ref && !member.unit_ref ? {...member,unit_ref:ref} : member)
          }
          if (op !== 'read_image') return result({ ...publicPart, private_result })
          if (!receipt.accepted || receipt.error || receipt.delivered === false)
            return result({ ...publicPart, accepted: false, delivered: false, error: receipt.error ?? 'not_available' })
          try {
            const image = await bridge.image(args.image_id, private_result)
            signal?.throwIfAborted()
            if (!describeImage) return result({ ...publicPart, delivered: true }, image)
            const observation = await describeImage(image, signal)
            check(typeof observation === 'string' && observation.trim())
            signal?.throwIfAborted()
            await bridge.verifySession()
            return result({ ...publicPart, delivered: true, observation })
          } catch {
            // Java already committed this receipt. Preserve the actual bill, including heat.
            return result({ accepted: false, delivered: false, error: 'not_available',
              charged_b: receipt.charged_b, charged_e: receipt.charged_e, heat_delta: receipt.heat_delta,
              replay: receipt.replay })
          }
        } catch (e) {
          const error = manifest.public_errors.includes(e.message) ? e.message : sent ? 'pending_review' : 'not_available'
          return result({ ...(sent ? {} : zero), accepted: false, error, ...(e.hint && { hint:e.hint }),
            ...(e.code === 'INVALID_ARGUMENT' && { public_result: {reason: e.code} }), ...(error === 'stale_order' && { conflict: true }) })
        }
      }
    }
  })
  assertWhitelist(tools, manifest)
  return tools
}
