import { parseArgs } from 'node:util'
import { fileURLToPath } from 'node:url'
import { resolve } from 'node:path'
import { check, readJson } from './files.mjs'
import { runService } from './pi-runner.mjs'

export async function main(argv = process.argv.slice(2)) {
  const string = { type: 'string' }
  const { values } = parseArgs({ args: argv, options: {
    config: string, world: string, mode: string, provider: string, model: string, once: { type: 'boolean' }
  } })
  const path = values.config || fileURLToPath(new URL('./config.local.json', import.meta.url))
  const config = await readJson(path, !values.config) ?? {}
  if (values.provider && values.provider !== config.provider) {
    config.provider = values.provider
    for (const k of ['baseUrl', 'model', 'apiKey', 'extraHeaders', 'supportsImages', 'usdPerMillion']) delete config[k]
  }
  config.worldDir = values.world || config.worldDir || config.world
  config.mode = values.mode || config.mode || 'live'
  if (values.model) config.model = values.model
  check(config.worldDir && ['mock', 'live'].includes(config.mode))
  const controller = new AbortController()
  const stop = () => controller.abort()
  process.once('SIGINT', stop)
  process.once('SIGTERM', stop)
  try {
    return await runService(config, { once: values.once, signal: controller.signal,
      status: code => console.log(code === 'requires_setup' ?
        '等待授权，请在游戏内执行 /matriarchwill setup [standard|hardcore|safe_base]' : code) })
  } finally {
    process.off('SIGINT', stop)
    process.off('SIGTERM', stop)
  }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main().then(result => {
    if (result?.stopped) process.exitCode = 1
  }).catch(error => {
    console.error(['missing_api_key', 'manifest_mismatch'].includes(error.message) ? error.message : 'agent_unavailable')
    process.exitCode = 1
  })
}
