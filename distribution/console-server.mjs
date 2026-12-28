import { schemas, takeControl } from './manual-executor.mjs'
import { createServer } from 'node:http'
import { randomBytes, timingSafeEqual } from 'node:crypto'
import { existsSync, readFileSync, statSync } from 'node:fs'
import { lstat, readdir, readFile, realpath, rename, unlink, writeFile } from 'node:fs/promises'
import { basename, dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { homedir } from 'node:os'
import { execFile, spawn } from 'node:child_process'
import { promisify } from 'node:util'
import { setTimeout as delay } from 'node:timers/promises'
import { readLocalSpectatorBundle, readLocalSpectatorImage, buildSampleSpectatorBundle } from './spectator-service.mjs'

const execFileAsync = promisify(execFile)
const here = dirname(fileURLToPath(import.meta.url))
export const defaultBase = existsSync(join(here, 'agent')) ? here : resolve(here, '..')

export const PROVIDER_PRESETS = {
  'opencode-go': {
    id: 'opencode-go',
    label: 'OpenCode Go',
    badge: '默认推荐 · 支持看图',
    model: 'deepseekv4.1-flash',
    baseUrl: 'https://opencode.ai/zen/go/v1',
    supportsImages: true
  },
  openai: {
    id: 'openai',
    label: 'OpenAI',
    badge: '原生接口',
    model: 'gpt-4.1-mini',
    baseUrl: '',
    supportsImages: 'auto'
  },
  anthropic: {
    id: 'anthropic',
    label: 'Anthropic',
    badge: '原生接口',
    model: 'claude-sonnet-4-6',
    baseUrl: '',
    supportsImages: 'auto'
  },
  gemini: {
    id: 'gemini',
    label: 'Gemini',
    badge: '原生多模态',
    model: 'gemini-2.5-flash',
    baseUrl: '',
    supportsImages: 'auto'
  },
  'openai-compatible': {
    id: 'openai-compatible',
    label: '自定义兼容接口',
    badge: 'Custom Base URL',
    model: '',
    baseUrl: '',
    supportsImages: 'auto'
  }
}

export const DEFAULT_LIMITS = {
  maxToolCallsPerTurn: 12,
  maxApiCallsPerHour: 120,
  dailyCostUsdCap: 2,
  requestTimeoutMs: 45000
}

export function isPlaceholderKey(key) {
  return typeof key !== 'string' || !key.trim() || /^YOUR_/i.test(key.trim())
}

export function maskApiKey(key) {
  if (isPlaceholderKey(key)) return ''
  const trimmed = key.trim()
  if (trimmed.length <= 6) return '••••'
  return '••••' + trimmed.slice(-4)
}

export function redactLogLine(line, secrets = []) {
  let out = String(line ?? '').replace(/[\r\n]+/g, ' ').trim()
  for (const secret of secrets) {
    if (typeof secret === 'string' && secret.trim().length >= 4) {
      out = out.split(secret.trim()).join('[REDACTED]')
    }
  }
  out = out.replace(/\bsk-[A-Za-z0-9_-]{8,}\b/g, '[REDACTED]')
  out = out.replace(/\bAIza[A-Za-z0-9_-]{10,}\b/g, '[REDACTED]')
  out = out.replace(/\bgh[pousr]_[A-Za-z0-9]{10,}\b/g, '[REDACTED]')
  out = out.replace(/\bBearer\s+[A-Za-z0-9._~+/-]{8,}/gi, 'Bearer [REDACTED]')
  out = out.replace(/(["']?(?:api[_-]?key|authorization|x-opencode-session|access_token|secret|token)["']?\s*[:=]\s*["']?)([^"'\s,}]+)/gi, '$1[REDACTED]')
  out = out.replace(/private_docs[\\/][^\s"']*/gi, '[REDACTED_PATH]')
  return out.slice(0, 400)
}

function readJsonFileSync(file) {
  return JSON.parse(readFileSync(file, 'utf8').replace(/^\uFEFF/, ''))
}

async function writeJsonAtomic(file, data) {
  const tmp = file + '.tmp-' + randomBytes(6).toString('hex')
  await writeFile(tmp, JSON.stringify(data, null, 2) + '\n', { encoding: 'utf8', mode: 0o600 })
  try {
    await rename(tmp, file)
  } catch (err) {
    await unlink(tmp).catch(() => {})
    throw err
  }
}

export function resolveConfigPath(base, configPath) {
  if (configPath) return resolve(configPath)
  const candidates = [join(here, 'config.local.json'), join(base, 'config.local.json'), join(base, 'agent', 'config.local.json')]
  const unique = [...new Set(candidates.map(p => resolve(p)))]
  const existing = unique.find(existsSync)
  return existing ?? resolve(base === here ? join(here, 'config.local.json') : join(base, 'distribution', 'config.local.json'))
}

export function loadExampleConfig(base) {
  const candidates = [join(here, 'config.example.json'), join(base, 'distribution', 'config.example.json'), join(base, 'agent', 'config.example.json')]
  for (const p of candidates) {
    if (existsSync(p)) return readJsonFileSync(p)
  }
  return {
    provider: 'opencode-go',
    model: 'deepseekv4.1-flash',
    baseUrl: 'https://opencode.ai/zen/go/v1',
    supportsImages: true,
    apiKey: 'YOUR_API_KEY_OR_USE_ENV_MW_API_KEY',
    limits: { ...DEFAULT_LIMITS },
    vision: { enabled: false, provider: '', model: '', apiKey: '' },
    mode: 'live'
  }
}

export function sanitizeConfigForClient(config, { configExists = false, configPath = '', envApiKeyActive = false } = {}) {
  const provider = Object.hasOwn(PROVIDER_PRESETS, config?.provider) ? config.provider : 'opencode-go'
  const preset = PROVIDER_PRESETS[provider]
  const rawLimits = config?.limits ?? {}
  const limits = {
    maxToolCallsPerTurn: Number.isFinite(rawLimits.maxToolCallsPerTurn) ? rawLimits.maxToolCallsPerTurn : DEFAULT_LIMITS.maxToolCallsPerTurn,
    maxApiCallsPerHour: Number.isFinite(rawLimits.maxApiCallsPerHour) ? rawLimits.maxApiCallsPerHour : DEFAULT_LIMITS.maxApiCallsPerHour,
    dailyCostUsdCap: Number.isFinite(rawLimits.dailyCostUsdCap) ? rawLimits.dailyCostUsdCap : DEFAULT_LIMITS.dailyCostUsdCap,
    requestTimeoutMs: Number.isFinite(rawLimits.requestTimeoutMs) ? rawLimits.requestTimeoutMs : DEFAULT_LIMITS.requestTimeoutMs
  }
  const hasApiKey = !isPlaceholderKey(config?.apiKey)
  const hasVisionKey = !isPlaceholderKey(config?.vision?.apiKey)
  return {
    provider,
    model: typeof config?.model === 'string' && config.model.trim() ? config.model.trim() : preset.model,
    baseUrl: typeof config?.baseUrl === 'string' ? config.baseUrl.trim() : (provider === 'opencode-go' ? preset.baseUrl : ''),
    supportsImages: [true, false, 'auto'].includes(config?.supportsImages) ? config.supportsImages : preset.supportsImages,
    worldDir: typeof config?.worldDir === 'string' ? config.worldDir : (typeof config?.world === 'string' ? config.world : ''),
    mode: config?.mode === 'mock' ? 'mock' : 'live',
    limits,
    vision: {
      enabled: Boolean(config?.vision?.enabled),
      provider: typeof config?.vision?.provider === 'string' ? config.vision.provider : '',
      model: typeof config?.vision?.model === 'string' ? config.vision.model : '',
      hasApiKey: hasVisionKey,
      apiKeyMask: maskApiKey(config?.vision?.apiKey)
    },
    hasApiKey,
    apiKeyMask: maskApiKey(config?.apiKey),
    envApiKeyActive: Boolean(envApiKeyActive),
    configExists: Boolean(configExists),
    configFile: configPath ? basename(configPath) : 'config.local.json'
  }
}

export function validateAndMergeConfig(input, existing = {}, example = {}) {
  if (!input || typeof input !== 'object' || Array.isArray(input)) {
    throw new Error('配置格式无效')
  }
  const provider = typeof input.provider === 'string' ? input.provider.trim() : ''
  if (!Object.hasOwn(PROVIDER_PRESETS, provider)) {
    throw new Error('不支持的模型服务商：' + (provider || '未填写'))
  }
  const model = typeof input.model === 'string' ? input.model.trim() : ''
  if (!model || model.length > 160) {
    throw new Error('请填写有效的模型 ID')
  }
  const mode = input.mode === 'mock' ? 'mock' : 'live'
  let baseUrl = typeof input.baseUrl === 'string' ? input.baseUrl.trim() : ''
  if (provider === 'opencode-go' && !baseUrl) baseUrl = PROVIDER_PRESETS['opencode-go'].baseUrl
  if (provider === 'openai-compatible' && !baseUrl) {
    throw new Error('自定义兼容接口必须填写 HTTPS 接口地址')
  }
  if (baseUrl) {
    let parsed
    try { parsed = new URL(baseUrl) } catch { throw new Error('接口地址格式无效，请使用完整的 https:// 地址') }
    if (parsed.protocol !== 'https:' || parsed.username || parsed.password || parsed.search || parsed.hash) {
      throw new Error('接口地址仅支持不含凭据与查询参数的 HTTPS 地址')
    }
    baseUrl = parsed.href.replace(/\/$/, '')
  }

  const supportsImages = [true, false, 'auto'].includes(input.supportsImages)
    ? input.supportsImages
    : PROVIDER_PRESETS[provider].supportsImages

  const rawLimits = input.limits ?? {}
  const limits = {
    maxToolCallsPerTurn: Number(rawLimits.maxToolCallsPerTurn ?? existing.limits?.maxToolCallsPerTurn ?? DEFAULT_LIMITS.maxToolCallsPerTurn),
    maxApiCallsPerHour: Number(rawLimits.maxApiCallsPerHour ?? existing.limits?.maxApiCallsPerHour ?? DEFAULT_LIMITS.maxApiCallsPerHour),
    dailyCostUsdCap: Number(rawLimits.dailyCostUsdCap ?? existing.limits?.dailyCostUsdCap ?? DEFAULT_LIMITS.dailyCostUsdCap),
    requestTimeoutMs: Number(rawLimits.requestTimeoutMs ?? existing.limits?.requestTimeoutMs ?? DEFAULT_LIMITS.requestTimeoutMs)
  }
  if (!Number.isInteger(limits.maxToolCallsPerTurn) || limits.maxToolCallsPerTurn < 1 || limits.maxToolCallsPerTurn > 100) {
    throw new Error('单回合最大工具数需为 1–100 的整数')
  }
  if (!Number.isInteger(limits.maxApiCallsPerHour) || limits.maxApiCallsPerHour < 1 || limits.maxApiCallsPerHour > 10000) {
    throw new Error('每小时最大调用次数需为 1–10000 的整数')
  }
  if (!Number.isFinite(limits.dailyCostUsdCap) || limits.dailyCostUsdCap < 0 || limits.dailyCostUsdCap > 10000) {
    throw new Error('每日估算费用上限需为 0–10000 之间的数字')
  }
  if (!Number.isInteger(limits.requestTimeoutMs) || limits.requestTimeoutMs < 5000 || limits.requestTimeoutMs > 300000) {
    throw new Error('单次请求超时需在 5 秒至 300 秒之间')
  }

  let worldDir = typeof input.worldDir === 'string' ? input.worldDir.trim().replace(/^"+|"+$/g, '') : ''
  if (worldDir) worldDir = resolve(worldDir)

  let apiKey
  if (input.clearApiKey === true) {
    apiKey = 'YOUR_API_KEY_OR_USE_ENV_MW_API_KEY'
  } else if (typeof input.apiKey === 'string' && input.apiKey.trim()) {
    apiKey = input.apiKey.trim()
  } else if (!isPlaceholderKey(existing.apiKey)) {
    apiKey = existing.apiKey
  } else {
    apiKey = example.apiKey || 'YOUR_API_KEY_OR_USE_ENV_MW_API_KEY'
  }

  const visionIn = input.vision && typeof input.vision === 'object' ? input.vision : {}
  const visionPrev = existing.vision && typeof existing.vision === 'object' ? existing.vision : {}
  const vision = {
    enabled: Boolean(visionIn.enabled ?? visionPrev.enabled ?? false),
    provider: typeof visionIn.provider === 'string' ? visionIn.provider.trim() : (visionPrev.provider || ''),
    model: typeof visionIn.model === 'string' ? visionIn.model.trim() : (visionPrev.model || ''),
    apiKey: visionIn.clearApiKey === true
      ? ''
      : (typeof visionIn.apiKey === 'string' && visionIn.apiKey.trim()
          ? visionIn.apiKey.trim()
          : (visionPrev.apiKey || ''))
  }

  const merged = {
    provider,
    model,
    ...(baseUrl ? { baseUrl } : {}),
    supportsImages,
    apiKey,
    ...(worldDir ? { worldDir } : {}),
    limits,
    vision,
    mode
  }
  if (existing.extraHeaders && typeof existing.extraHeaders === 'object' && provider === existing.provider) {
    merged.extraHeaders = existing.extraHeaders
  }
  if (existing.usdPerMillion && typeof existing.usdPerMillion === 'object' && provider === existing.provider) {
    merged.usdPerMillion = existing.usdPerMillion
  }
  if (typeof existing.thinkingLevel === 'string') {
    merged.thinkingLevel = existing.thinkingLevel
  }
  return merged
}

async function checkedRead(path, dir = false, lines = false) {
  const s = await lstat(path)
  if (
    s.isSymbolicLink() ||
    (dir ? !s.isDirectory() : !s.isFile() || s.nlink !== 1 || s.size > 1048576) ||
    /(^|[\\/])(private_docs|images)([\\/]|$)/i.test(path) ||
    (await realpath(path)).toLowerCase() !== path.toLowerCase()
  ) {
    throw new Error('unsafe_path')
  }
  if (lines) {
    const raw = await readFile(path, 'utf8')
    return raw.split(/\r?\n/).filter(Boolean).slice(-255)
  }
  if (!dir) return JSON.parse(await readFile(path, 'utf8'))
  return true
}

export async function inspectWorldDir(rawDir) {
  const cleaned = typeof rawDir === 'string' ? rawDir.trim().replace(/^"+|"+$/g, '') : ''
  if (!cleaned) {
    return {
      valid: false,
      exists: false,
      hasLevelDat: false,
      worldName: '',
      normalizedPath: '',
      bridgeStatus: 'empty',
      bridgeLabel: '未选择存档',
      detail: '请选择包含 level.dat 的 Minecraft 世界存档文件夹'
    }
  }
  const normalizedPath = resolve(cleaned)
  let st
  try {
    st = await lstat(normalizedPath)
  } catch {
    return {
      valid: false,
      exists: false,
      hasLevelDat: false,
      worldName: basename(normalizedPath),
      normalizedPath,
      bridgeStatus: 'missing',
      bridgeLabel: '目录不存在',
      detail: '找不到该路径，请确认目录存在且名称无误'
    }
  }
  if (st.isSymbolicLink() || !st.isDirectory()) {
    return {
      valid: false,
      exists: true,
      hasLevelDat: false,
      worldName: basename(normalizedPath),
      normalizedPath,
      bridgeStatus: 'invalid',
      bridgeLabel: '不是有效文件夹',
      detail: '请选择实际的存档目录（不支持文件或符号链接）'
    }
  }
  if (basename(normalizedPath).toLowerCase() === 'matriarchwill') {
    return {
      valid: false,
      exists: true,
      hasLevelDat: false,
      worldName: basename(dirname(normalizedPath)),
      normalizedPath,
      bridgeStatus: 'nested_bridge_dir',
      bridgeLabel: '多选了一层目录',
      detail: '请选择包含 level.dat 的上一级存档目录，不要直接选择 matriarchwill 子目录'
    }
  }
  const levelDatPath = join(normalizedPath, 'level.dat')
  let hasLevelDat = false
  let mtimeMs = st.mtimeMs
  try {
    const lst = await lstat(levelDatPath)
    if (lst.isFile() && !lst.isSymbolicLink()) {
      hasLevelDat = true
      mtimeMs = lst.mtimeMs
    }
  } catch {
    hasLevelDat = false
  }
  const worldName = basename(normalizedPath)
  const bridgeRoot = join(normalizedPath, 'matriarchwill')
  const sessionPath = join(bridgeRoot, 'session.json')
  let session = null
  try {
    await checkedRead(bridgeRoot, true)
    const parsed = await checkedRead(sessionPath, false)
    if (parsed && parsed.schema === 1 && typeof parsed.session_epoch === 'string') {
      session = parsed
    }
  } catch {
    session = null
  }

  if (!hasLevelDat && !session) {
    return {
      valid: false,
      exists: true,
      hasLevelDat: false,
      worldName,
      normalizedPath,
      mtimeMs,
      bridgeStatus: 'no_level_dat',
      bridgeLabel: '未找到 level.dat',
      detail: '该目录不包含 level.dat，请确认已选中具体世界存档（如 saves/世界名）'
    }
  }

  if (!session) {
    return {
      valid: true,
      exists: true,
      hasLevelDat,
      worldName,
      normalizedPath,
      mtimeMs,
      bridgeStatus: 'needs_setup',
      bridgeLabel: '待执行 /matriarchwill setup',
      reignMode: 'waiting_setup',
      requiresSetup: true,
      griefMode: '',
      tick: null,
      rendererStatus: '',
      detail: '存档结构有效。进入该世界并由管理员执行 /matriarchwill setup standard 后即可建立桥接。'
    }
  }

  const requiresSetup = session.requires_setup !== false
  const reignMode = typeof session.reign_mode === 'string' ? session.reign_mode : 'waiting_setup'
  const griefMode = typeof session.structure_grief_mode === 'string' ? session.structure_grief_mode : ''
  const rendererStatus = typeof session.renderer_status === 'string' ? session.renderer_status : ''
  const tick = session.tick !== undefined ? String(session.tick) : null

  if (requiresSetup) {
    return {
      valid: true,
      exists: true,
      hasLevelDat,
      worldName,
      normalizedPath,
      mtimeMs,
      bridgeStatus: 'needs_setup',
      bridgeLabel: '待执行 /matriarchwill setup',
      reignMode,
      requiresSetup: true,
      griefMode,
      tick,
      rendererStatus,
      detail: '已检测到游戏桥接目录，请在游戏内输入 /matriarchwill setup standard 完成一次性授权。'
    }
  }

  if (reignMode === 'active') {
    return {
      valid: true,
      exists: true,
      hasLevelDat,
      worldName,
      normalizedPath,
      mtimeMs,
      bridgeStatus: 'ready',
      bridgeLabel: '母皇已就绪',
      reignMode,
      requiresSetup: false,
      griefMode,
      tick,
      rendererStatus,
      detail: '已授权且母皇会话活跃（刻 ' + (tick ?? '0') + '），可直接启动母皇大脑。'
    }
  }

  return {
    valid: true,
    exists: true,
    hasLevelDat,
    worldName,
    normalizedPath,
    mtimeMs,
    bridgeStatus: 'waiting_matriarch',
    bridgeLabel: '已授权待诞生',
    reignMode,
    requiresSetup: false,
    griefMode,
    tick,
    rendererStatus,
    detail: '已完成开局授权，启动后将自动待命并在母皇自然诞生时接管战局。'
  }
}

export async function discoverMinecraftWorlds({ base = defaultBase, extraRoots = [] } = {}) {
  const started = Date.now()
  const maxDurationMs = 2500
  const maxDirs = 280
  let visitedDirs = 0
  const seenRoots = new Set()
  const seenWorlds = new Map()
  const skipNames = new Set([
    'node_modules', '.git', 'windows', 'program files', 'program files (x86)',
    'programdata', '$recycle.bin', 'system volume information', 'build', 'build-work',
    'output', 'runtime', 'logs', 'crash-reports', 'resourcepacks', 'shaderpacks', 'mods', 'libraries', 'assets'
  ])

  const candidateRoots = []
  const addRoot = (dir, depth = 3) => {
    if (!dir || typeof dir !== 'string') return
    const p = resolve(dir)
    const key = p.toLowerCase()
    if (seenRoots.has(key)) return
    seenRoots.add(key)
    candidateRoots.push({ dir: p, depth })
  }

  for (const r of extraRoots) addRoot(r, 3)

  // Dynamic environment roots (no hardcoded personal drive letters or usernames)
  if (process.env.APPDATA) {
    addRoot(join(process.env.APPDATA, '.minecraft'), 3)
    addRoot(join(process.env.APPDATA, 'PrismLauncher', 'instances'), 3)
    addRoot(join(process.env.APPDATA, 'ModrinthApp', 'profiles'), 3)
  }
  const home = homedir()
  if (home) {
    addRoot(join(home, '.minecraft'), 3)
    addRoot(join(home, 'Documents', 'CurseForge', 'minecraft', 'Instances'), 3)
    addRoot(join(home, 'curseforge', 'minecraft', 'Instances'), 3)
  }

  // Dynamic ancestor & sibling scan relative to current runtime directory
  let cur = resolve(base)
  for (let up = 0; up < 3; up++) {
    const parent = dirname(cur)
    if (!parent || parent === cur) break
    addRoot(join(parent, '.minecraft'), 3)
    addRoot(join(parent, 'saves'), 2)
    try {
      const siblings = await readdir(parent, { withFileTypes: true })
      for (const entry of siblings.slice(0, 48)) {
        if (!entry.isDirectory() || entry.isSymbolicLink()) continue
        const lower = entry.name.toLowerCase()
        if (skipNames.has(lower)) continue
        const sib = join(parent, entry.name)
        if (lower === '.minecraft' || lower === 'saves' || lower.includes('minecraft') || lower.includes('pcl') || lower.includes('hmcl') || lower.includes('mc')) {
          addRoot(sib, 4)
        } else {
          // Check one level inside sibling for .minecraft or saves without broad deep scan
          addRoot(join(sib, '.minecraft'), 3)
          addRoot(join(sib, 'saves'), 2)
        }
      }
    } catch { /* ignore unreadable parent */ }
    cur = parent
  }

  async function scanDir(dir, remainingDepth, versionHint = '') {
    if (remainingDepth < 0 || visitedDirs >= maxDirs || Date.now() - started > maxDurationMs) return
    let entries
    try {
      const st = await lstat(dir)
      if (st.isSymbolicLink() || !st.isDirectory()) return
      visitedDirs++
      entries = await readdir(dir, { withFileTypes: true })
    } catch {
      return
    }

    const hasLevel = entries.some(e => !e.isSymbolicLink() && e.isFile() && e.name.toLowerCase() === 'level.dat')
    if (hasLevel) {
      const key = dir.toLowerCase()
      if (!seenWorlds.has(key)) {
        const info = await inspectWorldDir(dir)
        if (info.valid) {
          seenWorlds.set(key, { ...info, versionLabel: versionHint || inferVersionLabel(dir) })
        }
      }
      return
    }

    if (remainingDepth === 0) return

    const dirName = basename(dir).toLowerCase()
    for (const entry of entries) {
      if (visitedDirs >= maxDirs || Date.now() - started > maxDurationMs) break
      if (entry.isSymbolicLink() || !entry.isDirectory()) continue
      const lower = entry.name.toLowerCase()
      if (skipNames.has(lower)) continue
      const child = join(dir, entry.name)
      if (dirName === 'saves') {
        await scanDir(child, 0, versionHint)
      } else if (dirName === 'versions' || dirName === 'instances' || dirName === 'profiles') {
        await scanDir(join(child, 'saves'), 1, entry.name)
        await scanDir(join(child, '.minecraft', 'saves'), 1, entry.name)
      } else if (lower === 'saves' || lower === 'versions' || lower === '.minecraft' || lower === 'instances' || lower === 'profiles') {
        await scanDir(child, remainingDepth - 1, versionHint)
      } else if (remainingDepth >= 2 && (lower.includes('minecraft') || lower.includes('spore') || lower.includes('forge'))) {
        await scanDir(child, remainingDepth - 1, versionHint)
      }
    }
  }

  for (const item of candidateRoots) {
    if (visitedDirs >= maxDirs || Date.now() - started > maxDurationMs) break
    await scanDir(item.dir, item.depth)
  }

  const priority = { ready: 0, waiting_matriarch: 1, needs_setup: 2 }
  return [...seenWorlds.values()]
    .sort((a, b) => {
      const pa = priority[a.bridgeStatus] ?? 9
      const pb = priority[b.bridgeStatus] ?? 9
      if (pa !== pb) return pa - pb
      return (b.mtimeMs ?? 0) - (a.mtimeMs ?? 0)
    })
    .slice(0, 24)
}

function inferVersionLabel(worldPath) {
  const parts = worldPath.replaceAll('\\', '/').split('/')
  const savesIdx = parts.map(p => p.toLowerCase()).lastIndexOf('saves')
  if (savesIdx >= 2) {
    const parent = parts[savesIdx - 1]
    const grand = parts[savesIdx - 2]
    if (grand.toLowerCase() === 'versions' || grand.toLowerCase() === 'instances' || grand.toLowerCase() === 'profiles') {
      return parent
    }
    if (parent.toLowerCase() === '.minecraft' && grand) {
      return grand
    }
    return parent
  }
  return '本地存档'
}

export async function openNativeFolderDialog(initialDir = '') {
  if (process.platform !== 'win32') {
    return {
      unsupported: true,
      cancelled: true,
      path: '',
      message: '当前操作系统不支持 Windows 原生目录选择器，请直接粘贴路径或使用“自动发现本机存档”。'
    }
  }
  const script = [
    '$ErrorActionPreference = "Stop"',
    '[Console]::OutputEncoding = [System.Text.Encoding]::UTF8',
    'Add-Type -AssemblyName System.Windows.Forms',
    '$owner = New-Object System.Windows.Forms.Form',
    '$owner.TopMost = $true',
    '$owner.StartPosition = [System.Windows.Forms.FormStartPosition]::CenterScreen',
    '$owner.ShowInTaskbar = $false',
    '$owner.Opacity = 0',
    '$owner.Width = 1; $owner.Height = 1',
    '$dlg = New-Object System.Windows.Forms.FolderBrowserDialog',
    '$dlg.Description = "选择包含 level.dat 的 Minecraft 世界存档目录"',
    '$dlg.ShowNewFolderButton = $false',
    'if ($env:MW_INIT_DIR -and (Test-Path -LiteralPath $env:MW_INIT_DIR -PathType Container)) { $dlg.SelectedPath = $env:MW_INIT_DIR }',
    '$owner.Show()',
    '$owner.Activate()',
    'try { $res = $dlg.ShowDialog($owner) } finally { $owner.Close(); $owner.Dispose() }',
    'if ($res -eq [System.Windows.Forms.DialogResult]::OK) { [Console]::Out.Write($dlg.SelectedPath) }'
  ].join('\n')

  const { stdout } = await execFileAsync(
    'powershell.exe',
    ['-NoProfile', '-NonInteractive', '-STA', '-Command', script],
    {
      timeout: 60000,
      windowsHide: true,
      env: { ...process.env, MW_INIT_DIR: initialDir && existsSync(initialDir) ? resolve(initialDir) : '' }
    }
  )
  const selected = String(stdout ?? '').trim()
  if (!selected) return { unsupported: false, cancelled: true, path: '' }
  return { unsupported: false, cancelled: false, path: resolve(selected) }
}

async function readLiveSnapshot(worldDir, panelsModule) {
  if (!worldDir) return null
  const root = resolve(worldDir, 'matriarchwill')
  await checkedRead(root, true)
  const header = () => checkedRead(join(root, 'session.json'))
  const h = await header()
  const epoch = h.session_epoch
  if (h.schema !== 1 || typeof epoch !== 'string' || !/^[a-z][\w-]{0,31}$/i.test(epoch)) {
    throw new Error('invalid_session')
  }
  const dir = join(root, epoch)
  await checkedRead(dir, true)
  const [state, desk] = await Promise.all(['state', 'desk'].map(name => checkedRead(join(dir, name + '.json'))))
  const rawHistory = await checkedRead(join(dir, 'replay.jsonl'), false, true).catch(() => [])
  const history = rawHistory.map(line => panelsModule.project(JSON.parse(line)))
  if (
    [state, desk, await header()].some(
      x => x.schema !== 1 || x.session_epoch !== epoch || x.queen_epoch !== h.queen_epoch || x.world_key !== h.world_key
    ) ||
    state.tick !== desk.tick
  ) {
    throw new Error('snapshot_mismatch')
  }
  const current = panelsModule.project({ ...state, ...desk })
  const previous = panelsModule.readDeskPanels(history.map(row => JSON.stringify(row)).join('\n'))
  return { ...panelsModule.readDeskPanels(current, previous), current, history }
}

function parseJsonBody(req, maxBytes = 65536) {
  return new Promise((resolveBody, rejectBody) => {
    const chunks = []
    let total = 0
    req.on('data', chunk => {
      total += chunk.length
      if (total > maxBytes) {
        rejectBody(Object.assign(new Error('请求体过大'), { statusCode: 413 }))
        req.destroy()
        return
      }
      chunks.push(chunk)
    })
    req.on('end', () => {
      const text = Buffer.concat(chunks).toString('utf8').trim()
      if (!text) return resolveBody({})
      try {
        resolveBody(JSON.parse(text))
      } catch {
        rejectBody(Object.assign(new Error('JSON 请求格式无效'), { statusCode: 400 }))
      }
    })
    req.on('error', err => rejectBody(err))
  })
}

function safeTokenEquals(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string') return false
  const ba = Buffer.from(a, 'utf8')
  const bb = Buffer.from(b, 'utf8')
  return ba.length === bb.length && timingSafeEqual(ba, bb)
}

function buildConsoleHtml({ base, csrfToken, port }) {
  const templateCandidates = [
    join(here, 'console-ui.html'),
    join(base, 'distribution', 'console-ui.html')
  ]
  const templatePath = templateCandidates.find(existsSync)
  if (!templatePath) throw new Error('缺少控制台页面模板 distribution/console-ui.html')
  const formatPath = join(base, 'dashboard', 'format.cjs')
  const viewerPath = join(base, 'dashboard', 'viewer.mjs')
  const manifestPath = join(base, 'shared', 'tools-manifest.json')
  const manifest = readJsonFileSync(manifestPath)
  const browserOps = manifest.tools.map(t => t.op)
  const formatCode = readFileSync(formatPath, 'utf8')
  const viewerCode = readFileSync(viewerPath, 'utf8')
  const template = readFileSync(templatePath, 'utf8')
  const injectedScript = [
    'window.__MW_CONSOLE__ = ' + JSON.stringify({ csrfToken, port, version: manifest.version, tools: manifest.tools.map(t => ({ op: t.op, group: t.group, layer: t.layer, description: t.description, default_cost_e: t.default_cost_e, default_cost_b: t.default_cost_b, pricing_mode: t.pricing_mode, requires_renderer: t.requires_renderer, mutates_state: t.mutates_state })) }) + ';',
    'const browserOps=' + JSON.stringify(browserOps) + ';',
    formatCode,
    template.includes('id="obs-world-name"') ? viewerCode : ''
  ].join('\n')
  return template.replace('<!--MW_RUNTIME_BUNDLE-->', () => '<script>\n' + injectedScript + '\n</script>')
}

export async function startConsoleServer(options = {}) {
  const base = resolve(options.base ?? defaultBase)
  const configPath = resolveConfigPath(base, options.configPath)
  const example = loadExampleConfig(base)
  const desiredPort = Number.isInteger(options.port) ? options.port : Number(options.port ?? 18765)
  const maxPortSpan = options.port === 0 ? 1 : 50
  const csrfToken = options.csrfToken || randomBytes(32).toString('hex')
  const panelsModule = await import(new URL((base === here ? './' : '../') + 'dashboard/panels.mjs', import.meta.url))
  const bridgeModule = await import(new URL((base === here ? './' : '../') + 'agent/bridge-client.mjs', import.meta.url))
  const browseFolder = options.browseFolder ?? openNativeFolderDialog
  const discoverWorlds = options.discoverWorlds ?? (opts => discoverMinecraftWorlds({ base, ...opts }))
  const spawnAgentFn = options.spawnAgent ?? defaultSpawnAgent

  const logs = []
  let activeConfig = existsSync(configPath) ? readJsonFileSync(configPath) : { ...example }
  let configExists = existsSync(configPath)

  const state = {
    status: 'stopped',
    label: '未启动',
    message: '尚未启动母皇大脑。完成左侧配置与游戏内授权后，点击“保存并启动母皇”。',
    advice: '',
    mode: activeConfig.mode === 'mock' ? 'mock' : 'live',
    pid: null,
    startedAt: null,
    sessionTick: null,
    reignMode: '',
    griefMode: '',
    rendererStatus: '',
    lastExitCode: null
  }

  let runToken = 0
  let stopController = null
  let childProc = null
  let manual = null, busy = false, controlId

  function currentSecrets() {
    const out = []
    if (!isPlaceholderKey(activeConfig?.apiKey)) out.push(activeConfig.apiKey)
    if (!isPlaceholderKey(activeConfig?.vision?.apiKey)) out.push(activeConfig.vision.apiKey)
    if (process.env.MW_KEEP_API_KEY === '1' && !isPlaceholderKey(process.env.MW_API_KEY)) {
      out.push(process.env.MW_API_KEY)
    }
    return out
  }

  function pushLog(level, text) {
    const clean = redactLogLine(text, currentSecrets())
    if (!clean) return
    logs.push({ ts: new Date().toISOString(), level, text: clean })
    if (logs.length > 120) logs.splice(0, logs.length - 120)
  }

  function setStatus(status, label, message, advice = '') {
    state.status = status
    state.label = label
    state.message = message
    state.advice = advice
  }

  function defaultSpawnAgent({ entry, configPath: cfgPath, worldDir, mode }) {
    const portableNode = join(base, 'runtime', 'node.exe')
    const bin = existsSync(portableNode) ? portableNode : process.execPath
    const env = { ...process.env }
    delete env.NODE_OPTIONS
    if (env.MW_KEEP_API_KEY !== '1') delete env.MW_API_KEY
    return spawn(bin, [entry, '--config', cfgPath, '--world', worldDir, '--mode', mode], {
      cwd: base,
      env,
      windowsHide: true,
      stdio: ['ignore', 'pipe', 'pipe']
    })
  }

  async function stopAgent(reason = '已手动停止母皇大脑。') {
    runToken++
    if (stopController) {
      stopController.abort()
      stopController = null
    }
    const proc = childProc
    if (proc?.killed && proc.exitCode === null && !proc.signalCode) throw Error('等待母皇进程退出')
    childProc = null
    if (proc && proc.exitCode === null && !proc.killed) {
      await new Promise(resolveStop => {
        const timer = setTimeout(() => {
          try { proc.kill('SIGKILL') } catch { /* keep the interlock until exit */ }
          if (proc.exitCode === null && !proc.signalCode) childProc = proc
          resolveStop()
        }, 3000)
        proc.once('exit', () => {
          if (childProc === proc) childProc = null
          clearTimeout(timer)
          resolveStop()
        })
        try { proc.kill('SIGTERM') } catch { clearTimeout(timer); childProc = proc; resolveStop() }
      })
    }
    if (childProc) throw Error('等待母皇进程退出')
    state.pid = null
    setStatus('stopped', '已停止', reason)
    pushLog('info', reason)
  }

  async function startAgent() {
    await stopAgent('正在重新初始化运行会话…')
    const cfg = activeConfig
    const mode = cfg.mode === 'mock' ? 'mock' : 'live'
    state.mode = mode
    const worldDir = cfg.worldDir || cfg.world
    if (!worldDir) {
      setStatus('error', '缺少存档目录', '请先选择有效的 Minecraft 世界存档目录。', '点击“浏览文件夹”或“自动发现本机存档”选择包含 level.dat 的目录。')
      throw new Error('请先选择有效的 Minecraft 存档目录')
    }
    const check = await inspectWorldDir(worldDir)
    if (!check.valid) {
      setStatus('error', '存档目录无效', check.detail, '请确认选中了具体的存档文件夹（内含 level.dat）。')
      throw new Error(check.detail)
    }
    const effectiveKey = (process.env.MW_KEEP_API_KEY === '1' ? process.env.MW_API_KEY : '') || cfg.apiKey
    if (mode !== 'mock' && isPlaceholderKey(effectiveKey)) {
      setStatus('error', '缺少有效 API Key', '实战模式需要配置有效的模型 API Key。', '在左侧模型配置中粘贴 API Key 后再启动，或切换至“离线演练（mock）”模式。')
      throw new Error('实战模式请先填写有效 API Key')
    }
    const entry = join(base, 'agent', 'main.mjs')
    if (!existsSync(entry)) {
      setStatus('error', '缺少 Agent 入口', '找不到 agent/main.mjs，请确认发行包完整。')
      throw new Error('缺少 agent/main.mjs')
    }
    if (!existsSync(configPath)) {
      await writeJsonAtomic(configPath, cfg)
      configExists = true
    }

    const myToken = ++runToken
    const controller = new AbortController()
    stopController = controller
    state.startedAt = new Date().toISOString()
    state.lastExitCode = null
    setStatus('waiting_setup', '检测桥接会话', '正在连接存档桥接目录并等待游戏会话就绪…')
    pushLog('info', '启动请求已受理（模式：' + mode + '，世界：' + check.worldName + '）')

    ;(async () => {
      let previous = null
      let lastWaitStage = ''
      try {
        while (!controller.signal.aborted && myToken === runToken) {
          const h = await bridgeModule.readSession(check.normalizedPath).catch(() => null)
          if (controller.signal.aborted || myToken !== runToken) return
          if (!h) {
            state.reignMode = ''
            state.sessionTick = null
            if (lastWaitStage !== 'no_session') {
              lastWaitStage = 'no_session'
              setStatus(
                'waiting_setup',
                '等待游戏内授权',
                '尚未检测到游戏会话。请进入存档并输入 /matriarchwill setup standard。',
                '请确认已将 mods/matriarchwill-0.2.0.jar 放入游戏 mods 目录并进入该世界。'
              )
              pushLog('info', '等待游戏会话初始化与 /matriarchwill setup 授权')
            }
            previous = null
          } else if (h.requires_setup !== false) {
            state.reignMode = h.reign_mode || 'waiting_setup'
            state.griefMode = h.structure_grief_mode || ''
            state.sessionTick = String(h.tick ?? '0')
            if (lastWaitStage !== 'requires_setup') {
              lastWaitStage = 'requires_setup'
              setStatus(
                'waiting_setup',
                '等待游戏内授权',
                '已连接存档，请在游戏聊天框执行 /matriarchwill setup standard 完成一次性授权。',
                '可直接点击右侧“一键复制”按钮粘贴到 Minecraft 聊天栏。'
              )
              pushLog('info', '检测到未授权会话，等待 /matriarchwill setup')
            }
            previous = null
          } else if (!bridgeModule.active(h)) {
            state.reignMode = h.reign_mode || 'waiting_matriarch'
            state.griefMode = h.structure_grief_mode || ''
            state.rendererStatus = h.renderer_status || ''
            state.sessionTick = String(h.tick ?? '0')
            if (lastWaitStage !== 'waiting_matriarch') {
              lastWaitStage = 'waiting_matriarch'
              setStatus(
                'waiting_matriarch',
                '等待母皇诞生',
                '游戏已授权，当前模式为 ' + state.reignMode + '。正在静候母皇自然诞生（此时 0 模型调用）。'
              )
              pushLog('info', '游戏已授权，等待母皇诞生（当前状态：' + state.reignMode + '）')
            }
            previous = null
          } else {
            state.reignMode = h.reign_mode
            state.griefMode = h.structure_grief_mode || ''
            state.rendererStatus = h.renderer_status || ''
            state.sessionTick = String(h.tick ?? '0')
            if (previous && previous.session_epoch === h.session_epoch && BigInt(h.tick) > BigInt(previous.tick)) {
              break
            }
            if (lastWaitStage !== 'waiting_tick') {
              lastWaitStage = 'waiting_tick'
              setStatus(
                'waiting_tick',
                '等待存档刻推进',
                '已发现活跃母皇会话（刻 ' + state.sessionTick + '），等待游戏继续运行推进存档刻后接管…',
                '如果 Minecraft 当前处于 ESC 暂停界面，请切回游戏继续运行 1 秒。'
              )
              pushLog('info', '检测到活跃母皇，等待存档刻推进（当前刻 ' + state.sessionTick + '）')
            }
            previous = h
          }
          await delay(options.pollMs ?? 800, undefined, { signal: controller.signal }).catch(() => {})
        }

        if (controller.signal.aborted || myToken !== runToken) return

        const proc = spawnAgentFn({ entry, configPath, worldDir: check.normalizedPath, mode })
        childProc = proc
        state.pid = proc.pid ?? null
        setStatus('running', '在线运转', '母皇大脑已接管战局，实时休眠与事件唤醒运转中。')
        pushLog('success', '母皇 Agent 进程已启动（PID ' + (proc.pid ?? '—') + '，模型 ' + cfg.provider + '/' + cfg.model + '）')

        let lastErrLine = ''
        const wireStream = (stream, level) => {
          if (!stream) return
          let buf = ''
          stream.setEncoding('utf8')
          stream.on('data', chunk => {
            buf += chunk
            const parts = buf.split(/\r?\n/)
            buf = parts.pop() ?? ''
            for (const line of parts) {
              const clean = redactLogLine(line, currentSecrets())
              if (clean) {
                if (level === 'error') lastErrLine = clean
                pushLog(level, clean)
              }
            }
          })
        }
        wireStream(proc.stdout, 'info')
        wireStream(proc.stderr, 'error')

        proc.on('error', () => {
          if (myToken !== runToken) return
          childProc = null
          state.pid = null
          setStatus('error', '进程启动失败', '无法拉起 Agent 进程，请检查 Node 运行时是否完整。', '请使用便携包自带的启动母皇.cmd，或确认系统 Node >= 22.19。')
          pushLog('error', 'Agent 子进程拉起失败')
        })

        proc.on('exit', code => {
          if (myToken !== runToken) return
          childProc = null
          state.pid = null
          state.lastExitCode = code
          if (controller.signal.aborted) return
          if (code === 0) {
            setStatus('stopped', '已正常退出', '母皇大脑已正常结束运行。')
            pushLog('info', 'Agent 进程正常退出（退出码 0）')
          } else {
            const advice = lastErrLine.includes('missing_api_key')
              ? '请检查 API Key 是否正确填写且未过期。'
              : lastErrLine.includes('manifest_mismatch')
                ? '游戏内 Mod 版本与 Agent 清单版本不一致，请确认使用同一发行包的 JAR 与 Agent。'
                : '请查看下方脱敏运行日志，确认模型配置、网络与游戏存档状态正常后点击重启。'
            setStatus('error', '运行异常停止', 'Agent 进程异常退出（退出码 ' + String(code ?? 1) + '）。', advice)
            pushLog('error', 'Agent 进程异常退出（退出码 ' + String(code ?? 1) + '）')
          }
        })
      } catch (err) {
        if (controller.signal.aborted || myToken !== runToken) return
        setStatus('error', '等待会话异常', '监控游戏会话时发生异常。', '请确认存档路径可读后点击重试。')
        pushLog('error', '会话监控异常：' + (err?.message || 'unknown'))
      }
    })()

    return { ok: true, status: state.status }
  }

  let actualPort = desiredPort
  let cachedHtml = ''

  const server = createServer(async (req, res) => {
    res.setHeader('Cache-Control', 'no-store')
    res.setHeader('X-Content-Type-Options', 'nosniff')
    res.setHeader('X-Frame-Options', 'DENY')
    res.setHeader('Referrer-Policy', 'no-referrer')

    const expectedHost = '127.0.0.1:' + actualPort
    if (req.headers.host !== expectedHost) {
      return res.writeHead(403, { 'Content-Type': 'application/json; charset=utf-8' })
        .end(JSON.stringify({ ok: false, error: 'forbidden_host' }))
    }

    const url = new URL(req.url || '/', 'http://' + expectedHost)
    const pathname = url.pathname

    // Mutating API guard: loopback Origin + Sec-Fetch-Site + per-session CSRF token
    const toolsRoute = pathname.startsWith('/api/tools/')
    if (toolsRoute || (req.method !== 'GET' && req.method !== 'HEAD')) {
      if (toolsRoute && (req.headers['sec-fetch-site'] !== 'same-origin' ||
          (req.method !== 'GET' && req.headers.origin !== 'http://' + expectedHost))) {
        return res.writeHead(403).end(JSON.stringify({ok:false,error:'forbidden_origin'}))
      }
      const origin = req.headers.origin
      if (origin !== undefined && origin !== 'http://' + expectedHost) {
        return res.writeHead(403, { 'Content-Type': 'application/json; charset=utf-8' })
          .end(JSON.stringify({ ok: false, error: 'forbidden_origin' }))
      }
      const fetchSite = req.headers['sec-fetch-site']
      if (fetchSite !== undefined && fetchSite !== 'same-origin' && fetchSite !== 'none') {
        return res.writeHead(403, { 'Content-Type': 'application/json; charset=utf-8' })
          .end(JSON.stringify({ ok: false, error: 'forbidden_fetch_site' }))
      }
      const tokenHeader = req.headers['x-mw-csrf']
      if (!safeTokenEquals(String(tokenHeader ?? ''), csrfToken)) {
        return res.writeHead(403, { 'Content-Type': 'application/json; charset=utf-8' })
          .end(JSON.stringify({ ok: false, error: 'invalid_csrf' }))
      }
    }

    const sendJson = (statusCode, payload) => {
      res.writeHead(statusCode, { 'Content-Type': 'application/json; charset=utf-8' })
      res.end(JSON.stringify(payload))
    }

    const exclusive = req.method === 'POST' && (toolsRoute || pathname.startsWith('/api/agent/') || pathname === '/api/config')
    if (exclusive && busy) return sendJson(409,{ok:false,error:'上一条操作尚未完成'})
    if (exclusive) busy = true
    try {
      if (req.method === 'GET' && pathname === '/api/tools/schemas') return sendJson(200,{ok:true,schemas})
      if (req.method === 'POST' && pathname === '/api/tools/mode') {
        const {mode,worldDir} = await parseJsonBody(req)
        if (childProc || (stopController && !['stopped','error'].includes(state.status))) return sendJson(409,{ok:false,error:'请先停止母皇大脑'})
        if (!['live','manual','mock'].includes(mode)) throw Error('未知模式')
        if (mode === 'manual') {
          const check = await inspectWorldDir(worldDir)
          if (!check.normalizedPath || !check.valid) throw Error('请选择有效的 MC 存档')
          manual = await takeControl(check.normalizedPath,activeConfig)
          stopController = null
          activeConfig = {...activeConfig,worldDir:check.normalizedPath}
        } else manual = null
        state.mode = mode
        controlId = manual ? randomBytes(16).toString('hex') : null
        return sendJson(200,{ok:true,mode,controlId})
      }
      if (req.method === 'POST' && pathname === '/api/tools/execute') {
        if (!manual || childProc || stopController) return sendJson(409,{ok:false,error:'当前仅可观战，请先停止大脑并接管'})
        const body = await parseJsonBody(req)
        if (body.controlId !== controlId) return sendJson(409,{ok:false,error:'接管已变更，请重新接管'})
        return sendJson(200,{ok:true,...await manual(body,currentSecrets())})
      }
      if (manual && exclusive) return sendJson(409,{ok:false,error:'请先退出手动指挥'})
      if (req.method === 'GET' && pathname === '/') {
        if (!cachedHtml) cachedHtml = buildConsoleHtml({ base, csrfToken, port: actualPort })
        res.writeHead(200, {
          'Content-Type': 'text/html; charset=utf-8',
          'Content-Security-Policy': "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; img-src 'self' data:"
        })
        return res.end(cachedHtml)
      }

      if (req.method === 'GET' && pathname === '/api/config') {
        if (!manual && existsSync(configPath)) {
          try {
            activeConfig = readJsonFileSync(configPath)
            configExists = true
          } catch { /* retain in-memory copy */ }
        }
        const envApiKeyActive = process.env.MW_KEEP_API_KEY === '1' && !isPlaceholderKey(process.env.MW_API_KEY)
        const config = sanitizeConfigForClient(activeConfig, { configExists, configPath, envApiKeyActive })
        const worldCheck = config.worldDir ? await inspectWorldDir(config.worldDir) : await inspectWorldDir('')
        return sendJson(200, { ok: true, config, worldCheck, presets: Object.values(PROVIDER_PRESETS) })
      }

      if (req.method === 'POST' && pathname === '/api/config') {
        const body = await parseJsonBody(req)
        const existing = existsSync(configPath) ? readJsonFileSync(configPath) : activeConfig
        const merged = validateAndMergeConfig(body, existing, example)
        await writeJsonAtomic(configPath, merged)
        activeConfig = merged
        configExists = true
        const envApiKeyActive = process.env.MW_KEEP_API_KEY === '1' && !isPlaceholderKey(process.env.MW_API_KEY)
        const config = sanitizeConfigForClient(activeConfig, { configExists, configPath, envApiKeyActive })
        const worldCheck = config.worldDir ? await inspectWorldDir(config.worldDir) : await inspectWorldDir('')
        pushLog('info', '本地配置已保存（服务商：' + config.provider + '，模型：' + config.model + '）')
        return sendJson(200, { ok: true, config, worldCheck })
      }

      if (req.method === 'GET' && pathname === '/api/status') {
        const worldDir = activeConfig.worldDir || activeConfig.world || ''
        const worldCheck = worldDir ? await inspectWorldDir(worldDir) : await inspectWorldDir('')
        return sendJson(200, {
          ok: true,
          status: state.status,
          label: state.label,
          message: state.message,
          advice: state.advice,
          mode: state.mode,
          pid: state.pid,
          startedAt: state.startedAt,
          sessionTick: state.sessionTick ?? worldCheck.tick ?? null,
          reignMode: state.reignMode || worldCheck.reignMode || '',
          griefMode: state.griefMode || worldCheck.griefMode || '',
          rendererStatus: state.rendererStatus || worldCheck.rendererStatus || '',
          lastExitCode: state.lastExitCode,
          worldCheck,
          logs
        })
      }

      if (req.method === 'POST' && pathname === '/api/world/inspect') {
        const body = await parseJsonBody(req)
        const worldCheck = await inspectWorldDir(body.worldDir)
        return sendJson(200, { ok: true, worldCheck })
      }

      if (req.method === 'POST' && pathname === '/api/world/browse') {
        const body = await parseJsonBody(req)
        const result = await browseFolder(typeof body.initialDir === 'string' ? body.initialDir : (activeConfig.worldDir || ''))
        const worldCheck = result.path ? await inspectWorldDir(result.path) : null
        return sendJson(200, { ok: true, ...result, worldCheck })
      }

      if (req.method === 'POST' && pathname === '/api/world/discover') {
        const worlds = await discoverWorlds()
        return sendJson(200, { ok: true, worlds })
      }

      if (req.method === 'POST' && pathname === '/api/agent/start') {
        const body = await parseJsonBody(req)
        if (body.config && typeof body.config === 'object') {
          const existing = existsSync(configPath) ? readJsonFileSync(configPath) : activeConfig
          const merged = validateAndMergeConfig(body.config, existing, example)
          await writeJsonAtomic(configPath, merged)
          activeConfig = merged
          configExists = true
          pushLog('info', '本地配置已更新并准备启动')
        }
        await startAgent()
        const envApiKeyActive = process.env.MW_KEEP_API_KEY === '1' && !isPlaceholderKey(process.env.MW_API_KEY)
        return sendJson(200, {
          ok: true,
          status: state.status,
          label: state.label,
          message: state.message,
          config: sanitizeConfigForClient(activeConfig, { configExists, configPath, envApiKeyActive })
        })
      }

      if (req.method === 'POST' && pathname === '/api/agent/stop') {
        await stopAgent('用户已停止母皇大脑。')
        return sendJson(200, { ok: true, status: state.status, label: state.label, message: state.message })
      }

      if (req.method === 'POST' && pathname === '/api/agent/restart') {
        await startAgent()
        return sendJson(200, { ok: true, status: state.status, label: state.label, message: state.message })
      }

      if (req.method === 'GET' && pathname === '/api/public') {
        const worldDir = activeConfig.worldDir || activeConfig.world || ''
        if (!worldDir) return sendJson(200, { ok: true, live: false, reason: 'no_world' })
        try {
          const snapshot = await readLiveSnapshot(worldDir, panelsModule)
          return sendJson(200, { ok: true, live: true, worldName: basename(resolve(worldDir)), snapshot })
        } catch {
          return sendJson(200, { ok: true, live: false, worldName: basename(resolve(worldDir)), reason: 'waiting_publish' })
        }
      }

      if (req.method === 'GET' && pathname === '/public') {
        const worldDir = activeConfig.worldDir || activeConfig.world || ''
        try {
          const snapshot = await readLiveSnapshot(worldDir, panelsModule)
          if (!snapshot) return res.writeHead(503).end()
          return sendJson(200, snapshot)
        } catch {
          return res.writeHead(503).end()
        }
      }

      if (req.method === 'GET' && pathname === '/api/sample') {
        const samplePath = join(base, 'dashboard', 'sample-replay.jsonl')
        const raw = await readFile(samplePath, 'utf8')
        const rows = raw.split(/\r?\n/).filter(Boolean).map(line => panelsModule.project(JSON.parse(line)))
        return sendJson(200, { ok: true, source: 'sample', rows })
      }

      if (req.method === 'GET' && pathname === '/api/spectator') {
        const worldDir = activeConfig.worldDir || activeConfig.world || ''
        const bundle = await readLocalSpectatorBundle(worldDir, panelsModule, currentSecrets())
        return sendJson(200, { ok: true, ...bundle })
      }

      if (req.method === 'GET' && pathname === '/api/spectator/sample') {
        return sendJson(200, buildSampleSpectatorBundle())
      }

      if (req.method === 'GET' && pathname.startsWith('/api/spectator/image/')) {
        const worldDir = activeConfig.worldDir || activeConfig.world || ''
        const imageId = decodeURIComponent(pathname.slice('/api/spectator/image/'.length))
        const png = await readLocalSpectatorImage(worldDir, imageId)
        res.writeHead(200, { 'Content-Type': 'image/png' })
        return res.end(png)
      }

      return sendJson(404, { ok: false, error: 'not_found' })
    } catch (err) {
      const statusCode = Number.isInteger(err?.statusCode) ? err.statusCode : 400
      return sendJson(statusCode, { ok: false, error: (toolsRoute && !/[一-龥]/.test(err?.message)) ? '会话失效或未授权，请重新接管' : redactLogLine(err?.message || '操作失败',currentSecrets()) })
    } finally { if (exclusive) busy = false }
  })

  // Listen on 127.0.0.1 with automatic port fallback when desiredPort is occupied
  let bound = false
  for (let offset = 0; offset < maxPortSpan; offset++) {
    const candidate = desiredPort === 0 ? 0 : desiredPort + offset
    try {
      await new Promise((resolveListen, rejectListen) => {
        const onError = err => {
          server.off('listening', onListening)
          rejectListen(err)
        }
        const onListening = () => {
          server.off('error', onError)
          resolveListen()
        }
        server.once('error', onError)
        server.once('listening', onListening)
        server.listen(candidate, '127.0.0.1')
      })
      actualPort = server.address().port
      bound = true
      break
    } catch (err) {
      if (err?.code !== 'EADDRINUSE' || offset === maxPortSpan - 1) throw err
    }
  }
  if (!bound) throw new Error('无法监听本地回环端口')

  const url = 'http://127.0.0.1:' + actualPort + '/'
  if (options.open && process.platform === 'win32') {
    spawn('explorer.exe', [url], { windowsHide: true, detached: true, stdio: 'ignore' }).unref()
  }

  let closing = false
  const close = async () => {
    if (closing) return
    closing = true
    await stopAgent('本地控制台已关闭，正在停止母皇大脑。')
    server.closeIdleConnections?.()
    server.closeAllConnections?.()
    await new Promise(resolveClose => server.close(() => resolveClose()))
  }

  return {
    server,
    port: actualPort,
    url,
    csrfToken,
    configPath,
    close
  }
}
