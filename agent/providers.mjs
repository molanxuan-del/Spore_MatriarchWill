import { randomUUID } from 'node:crypto'
import { createModels, createProvider, createAssistantMessageEventStream, envApiKeyAuth } from '@earendil-works/pi-ai'
import { openAICompletionsApi } from '@earendil-works/pi-ai/api/openai-completions.lazy'
import { openAIResponsesApi } from '@earendil-works/pi-ai/api/openai-responses.lazy'
import { anthropicMessagesApi } from '@earendil-works/pi-ai/api/anthropic-messages.lazy'
import { googleGenerativeAIApi } from '@earendil-works/pi-ai/api/google-generative-ai.lazy'
import { OPENAI_MODELS } from '@earendil-works/pi-ai/providers/openai.models'
import { ANTHROPIC_MODELS } from '@earendil-works/pi-ai/providers/anthropic.models'
import { GOOGLE_MODELS } from '@earendil-works/pi-ai/providers/google.models'
import { check, exclusive, publish, readJson } from './files.mjs'

export const defaults = { maxToolCallsPerTurn: 12, maxApiCallsPerHour: 120, dailyCostUsdCap: 2, requestTimeoutMs: 45000 }
const go = 'opencode-go'
const presets = {
  [go]: ['https://opencode.ai/zen/go/v1', 'deepseekv4.1-flash', 'openai-completions', openAICompletionsApi],
  'openai-compatible': [undefined, undefined, 'openai-completions', openAICompletionsApi],
  openai: ['https://api.openai.com/v1', 'gpt-4.1-mini', 'openai-responses', openAIResponsesApi, OPENAI_MODELS],
  anthropic: ['https://api.anthropic.com', 'claude-sonnet-4-6', 'anthropic-messages', anthropicMessagesApi, ANTHROPIC_MODELS],
  gemini: ['https://generativelanguage.googleapis.com/v1beta', 'gemini-2.5-flash', 'google-generative-ai', googleGenerativeAIApi, GOOGLE_MODELS]
}

export function createBackend(config, sessionId = randomUUID(), key = process.env.MW_API_KEY || config.apiKey) {
  const provider = config.provider || go
  check(Object.hasOwn(presets, provider))
  const [url, defaultModel, api, factory, catalog] = presets[provider]
  const id = config.model || defaultModel
  const baseUrl = new URL(config.baseUrl || url)
  check(!baseUrl.search && !baseUrl.hash && !baseUrl.username && !baseUrl.password &&
    ['https:', 'http:'].includes(baseUrl.protocol) && typeof id === 'string' && id.trim())
  const mock = config.mode === 'mock'
  check(mock || (typeof key === 'string' && key.trim() && !/^YOUR_/.test(key)), 'missing_api_key')
  const known = catalog && Object.hasOwn(catalog, id) ? catalog[id] : undefined
  const requested = config.supportsImages ?? 'auto'
  check([true, false, 'auto'].includes(requested))
  const supportsImages = requested === 'auto' ? provider === go || known?.input.includes('image') === true : requested
  const headers = new Headers(config.extraHeaders ?? {})
  if (provider === go) headers.set('x-opencode-session', sessionId)
  const cost = { ...(config.usdPerMillion ?? known?.cost ?? { input: 1, output: 4 }) }
  cost.cacheRead ??= cost.input
  cost.cacheWrite ??= cost.input
  check([cost.input, cost.output, cost.cacheRead, cost.cacheWrite].every(n => Number.isFinite(n) && n >= 0))
  check(mock || cost.input > 0 && cost.output > 0)
  const model = { ...known, id, provider, api, name: id, baseUrl: baseUrl.href.replace(/\/$/, ''),
    reasoning: known?.reasoning ?? (provider === go && id.startsWith('deepseek')),
    input: supportsImages ? ['text', 'image'] : ['text'], cost,
    maxTokens: Math.min(4096, known?.maxTokens ?? 4096), contextWindow: known?.contextWindow ?? 131072 }
  if (api === 'openai-completions') model.compat = {
    supportsDeveloperRole: false, supportsStore: false, maxTokensField: 'max_tokens', supportsStrictMode: false,
    ...(id.startsWith('deepseek') && { thinkingFormat: 'deepseek', requiresReasoningContentOnAssistantMessages: true })
  }
  const models = createModels({ authContext: { env: async () => undefined, fileExists: async () => false } })
  models.setProvider(createProvider({ id: provider, models: [model], api: factory(), auth: { apiKey: envApiKeyAuth(provider, []) } }))
  return {
    model, supportsImages,
    stream(context, options = {}) {
      check(!mock)
      return models.streamSimple(model, context, { ...options, headers: Object.fromEntries(headers),
        apiKey: key, cacheRetention: 'none', maxRetries: 0, maxTokens: model.maxTokens })
    }
  }
}

// One usage ledger for both models and all reigns of this world. Reserve before I/O.
// Missing usage, aborts and crashes retain the reservation instead of silently billing zero.
export class Meter {
  constructor(limits = {}, file) {
    this.limits = { ...defaults, ...limits }
    this.file = file
    for (const k of Object.keys(defaults)) {
      const n = this.limits[k]
      check(Number.isFinite(n) && n >= 0 && (k === 'dailyCostUsdCap' || Number.isSafeInteger(n)))
    }
    check(this.limits.requestTimeoutMs > 0 && this.limits.requestTimeoutMs <= 2147483647)
  }
  async transaction(update) {
    const run = async () => {
      const old = this.file ? await readJson(this.file, true) : this.record
      const record = update(old)
      if (record && this.file) await publish(this.file, record)
      this.record = record ?? old
    }
    return this.file ? exclusive(this.file, run) : run()
  }
  async reserve(model, context) {
    const { cost, contextWindow, maxTokens } = model
    const inputs = context ? Math.min(contextWindow, 2048 + 2 * Buffer.byteLength(JSON.stringify(context))) : contextWindow
    const hold = (inputs * Math.max(cost.input, cost.cacheRead, cost.cacheWrite) + maxTokens * cost.output) / 1e6
    let day, settled = false
    await this.transaction(old => {
      const now = Date.now()
      day = new Date(now).toISOString().slice(0, 10)
      const calls = (old?.calls ?? []).filter(t => t > now - 3600000)
      const spent = old?.day === day ? old.usd : 0
      check(Number.isFinite(spent) && spent >= 0)
      check(calls.length < this.limits.maxApiCallsPerHour, 'hour_limit')
      check(spent + hold <= this.limits.dailyCostUsdCap, 'daily_limit')
      return { day, calls: [...calls,now], usd: spent + hold }
    })
    return async usage => {
      const total = usage?.cost?.total
      if (settled || !(usage?.totalTokens > 0 && Number.isFinite(total) && total > 0)) return
      settled = true
      await this.transaction(old => old?.day === day
        ? { ...old, usd: Math.max(0, old.usd - hold) + total } : undefined)
    }
  }
}

export function mockStream(model, context, steps = [{ op: 'balance' }, { op: 'catalog' }, { op: 'doc_list' }]) {
  const stream = createAssistantMessageEventStream()
  const index = context.messages.filter(m => m.role === 'toolResult').length
  const next = steps[index]
  const content = next ? [{ type: 'toolCall', id: 'mock_' + index, name: next.op, arguments: next.args ?? {} }]
    : [{ type: 'text', text: '模拟回合完成' }]
  const message = { role: 'assistant', model: model.id, api: model.api, provider: model.provider, content,
    timestamp: Date.now(), stopReason: next ? 'toolUse' : 'stop',
    usage: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, totalTokens: 0,
      cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } } }
  stream.push({ type: 'done', reason: message.stopReason, message })
  stream.end()
  return stream
}
