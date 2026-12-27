import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { once } from 'node:events'
import { randomUUID } from 'node:crypto'
import { createBackend } from '../providers.mjs'
import { createTools } from '../tools.mjs'

const fixtures = {
  openai: [
    '/v1/responses',
    [{ type: 'response.completed', response: { id: 'resp_test', status: 'completed', output: [],
      usage: { input_tokens: 4, output_tokens: 1, total_tokens: 5 } } }]
  ],
  anthropic: [
    '/v1/messages',
    [{ type: 'message_start', message: { id: 'test', role: 'assistant', content: [], usage: { input_tokens: 4, output_tokens: 0 } } },
      { type: 'content_block_start', index: 0, content_block: { type: 'text', text: '' } },
      { type: 'content_block_delta', index: 0, delta: { type: 'text_delta', text: 'done' } },
      { type: 'content_block_stop', index: 0 },
      { type: 'message_delta', delta: { stop_reason: 'end_turn' }, usage: { output_tokens: 1 } },
      { type: 'message_stop' }]
  ],
  gemini: [
    '/v1beta/models/gemini-2.5-flash:streamGenerateContent',
    [{ candidates: [{ index: 0, content: { role: 'model', parts: [{ text: 'done' }] }, finishReason: 'STOP' }],
      usageMetadata: { promptTokenCount: 4, candidatesTokenCount: 1, totalTokenCount: 5 } }]
  ]
}
for (const [provider, [path, events]] of Object.entries(fixtures)) {
  test(provider + ' native stream SDK and tool declarations over loopback', async t => {
    let request
    const http = createServer(async (req, res) => {
      let input = ''
      for await (const chunk of req) input += chunk
      request = { path: req.url.split('?')[0], body: JSON.parse(input), header: req.headers['x-check'] }
      res.writeHead(200, { 'content-type': 'text/event-stream' })
      for (const e of events) res.write((e.type ? 'event: ' + e.type + '\n' : '') + 'data: ' + JSON.stringify(e) + '\n\n')
      res.end()
    })
    http.listen(0, '127.0.0.1')
    await once(http, 'listening')
    t.after(() => { http.closeAllConnections(); http.close() })
    const baseUrl = 'http://127.0.0.1:' + http.address().port + ({ openai: '/v1', anthropic: '', gemini: '/v1beta' })[provider]
    const backend = createBackend({ baseUrl, provider, extraHeaders: { 'x-check': 'ok' } }, randomUUID(), 'fixture-' + randomUUID())
    const response = await backend.stream({ tools: createTools({}), messages: [{ role: 'user', content: 'demo', timestamp: Date.now() }] },
      { signal: AbortSignal.timeout(10000) }).result()
    assert.equal(request?.path, path)
    assert.equal(request.header, 'ok')
    assert(request.body.tools.length > 0)
    assert.equal(response.stopReason, 'stop')
    assert.equal(response.usage.totalTokens, 5)
  })
}
