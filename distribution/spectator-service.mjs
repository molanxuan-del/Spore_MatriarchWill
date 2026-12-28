import { existsSync } from 'node:fs'
import { lstat, mkdir, readdir, readFile, realpath, rename, unlink, writeFile } from 'node:fs/promises'
import { basename, join, resolve } from 'node:path'
import { randomBytes } from 'node:crypto'

const SHORT_ID = /^[a-zA-Z][a-zA-Z0-9_-]{0,31}$/

async function safeReadJson(path, maxBytes = 4 * 1024 * 1024) {
  const st = await lstat(path)
  if (st.isSymbolicLink() || !st.isFile() || st.nlink !== 1 || st.size > maxBytes) {
    throw new Error('unsafe_file')
  }
  const real = await realpath(path)
  if (real.toLowerCase() !== resolve(path).toLowerCase()) throw new Error('unsafe_realpath')
  return JSON.parse((await readFile(path, 'utf8')).replace(/^\uFEFF/, ''))
}

async function safeDir(path) {
  const st = await lstat(path)
  if (st.isSymbolicLink() || !st.isDirectory()) throw new Error('unsafe_dir')
  const real = await realpath(path)
  if (real.toLowerCase() !== resolve(path).toLowerCase()) throw new Error('unsafe_realpath')
  return path
}

export function scrubSecrets(value, secrets = []) {
  if (typeof value === 'string') {
    let out = value
    for (const s of secrets) {
      if (typeof s === 'string' && s.trim().length >= 4) out = out.split(s.trim()).join('[REDACTED]')
    }
    out = out.replace(/\bsk-[A-Za-z0-9_-]{8,}\b/g, '[REDACTED]')
    out = out.replace(/\bAIza[A-Za-z0-9_-]{10,}\b/g, '[REDACTED]')
    out = out.replace(/\bgh[pousr]_[A-Za-z0-9]{10,}\b/g, '[REDACTED]')
    return out
  }
  if (Array.isArray(value)) return value.slice(0, 200).map(v => scrubSecrets(v, secrets))
  if (value && typeof value === 'object') {
    const out = {}
    for (const [k, v] of Object.entries(value)) {
      if (/^(?:api[_-]?key|authorization|x-opencode-session|access_token)$/i.test(k)) continue
      out[k] = scrubSecrets(v, secrets)
    }
    return out
  }
  return value
}

async function writeAtomic(file, obj) {
  const tmp = file + '.tmp-' + randomBytes(5).toString('hex')
  await writeFile(tmp, JSON.stringify(obj), { encoding: 'utf8', mode: 0o600 })
  try {
    await rename(tmp, file)
  } catch (err) {
    await unlink(tmp).catch(() => {})
    throw err
  }
}

async function syncToolHistory(sessionDir, queenDocDir, secrets) {
  const cachePath = join(queenDocDir, 'spectator-tool-history.json')
  let history = []
  try {
    const saved = await safeReadJson(cachePath, 8 * 1024 * 1024)
    if (Array.isArray(saved)) history = saved
  } catch { /* fresh cache */ }

  const byId = new Map()
  for (const row of history) {
    if (row && typeof row.request_id === 'string') byId.set(row.request_id, row)
  }

  let dirty = false
  const receivedDir = join(sessionDir, 'received')
  const outboxDir = join(sessionDir, 'outbox')
  const files = await readdir(outboxDir).catch(() => [])
  for (const name of files) {
    if (!name.endsWith('.json')) continue
    const reqId = name.slice(0, -5)
    if (!SHORT_ID.test(reqId)) continue
    let resObj = null
    try { resObj = await safeReadJson(join(outboxDir, name), 262144) } catch { continue }
    let reqObj = null
    try { reqObj = await safeReadJson(join(receivedDir, name), 262144) } catch { /* ok if retired */ }
    const existing = byId.get(reqId)
    const entry = {
      request_id: reqId, session_epoch: basename(sessionDir),
      op: reqObj?.op ?? existing?.op ?? '',
      tick: String(resObj.received_tick ?? resObj.delivered_tick ?? existing?.tick ?? '0'),
      accepted: Boolean(resObj.accepted),
      delivered: Boolean(resObj.delivered),
      applied: resObj.applied === true,
      observed: resObj.observed === true,
      error: resObj.error ?? null,
      charged_b: String(resObj.charged_b ?? '0'),
      charged_e: String(resObj.charged_e ?? '0'),
      heat_delta: Number(resObj.heat_delta ?? 0),
      args: scrubSecrets(reqObj?.args ?? existing?.args ?? {}, secrets),
      public_result: scrubSecrets(resObj.public_result ?? {}, secrets),
      private_result: scrubSecrets(resObj.private_result ?? {}, secrets)
    }
    if (!entry.op) continue
    if (!existing || JSON.stringify(existing) !== JSON.stringify(entry)) {
      byId.set(reqId, entry)
      dirty = true
    }
  }

  const merged = [...byId.values()]
    .sort((a, b) => {
      const ta = /^\d+$/.test(a.tick) ? BigInt(a.tick) : 0n
      const tb = /^\d+$/.test(b.tick) ? BigInt(b.tick) : 0n
      if (ta !== tb) return ta < tb ? -1 : 1
      return a.request_id.localeCompare(b.request_id)
    })
    .slice(-200)

  if (dirty && existsSync(queenDocDir)) {
    await writeAtomic(cachePath, merged).catch(() => {})
  }
  const manual = await manualRows(queenDocDir)
  const combined = new Map(merged.map(row => [row.request_id,row]))
  for (const row of manual) {
    const receipt = combined.get(row.request_id)
    combined.set(row.request_id, row.error === 'pending_review' && receipt ? {...row,...receipt} : row)
  }
  return scrubSecrets([...combined.values()].sort((a,b)=>Number(a.tick)-Number(b.tick)).slice(-200), secrets)
}

async function manualRows(dir) {
  return safeReadJson(join(dir,'manual-history.json'), 32*1024*1024).catch(()=>[])
}

export async function recordManual(bridge,row) {
  const dir = await safeDir(join(bridge.root,'private_docs',bridge.session.queen_epoch))
  const rows = await manualRows(dir)
  await writeAtomic(join(dir,'manual-history.json'),[...rows.slice(-199),row])
}

export async function readLocalSpectatorBundle(worldDir, panelsModule, secrets = []) {
  if (!worldDir) return { live: false, reason: 'no_world' }
  const resolvedWorld = resolve(worldDir)
  const worldName = basename(resolvedWorld)
  const root = join(resolvedWorld, 'matriarchwill')
  try { await safeDir(root) } catch { return { live: false, worldName, reason: 'no_bridge' } }

  let session
  try {
    session = await safeReadJson(join(root, 'session.json'), 65536)
  } catch {
    return { live: false, worldName, reason: 'no_session' }
  }
  if (!session || session.schema !== 1 || !SHORT_ID.test(session.session_epoch) || !SHORT_ID.test(session.queen_epoch)) {
    return { live: false, worldName, reason: 'invalid_session' }
  }

  const sessionDir = join(root, session.session_epoch)
  try { await safeDir(sessionDir) } catch { return { live: false, worldName, session, reason: 'no_session_dir' } }

  const [spectator, desk, state, wake] = await Promise.all([
    safeReadJson(join(sessionDir, 'spectator.json'), 8 * 1024 * 1024).catch(() => null),
    safeReadJson(join(sessionDir, 'desk.json'), 2 * 1024 * 1024).catch(() => null),
    safeReadJson(join(sessionDir, 'state.json'), 1024 * 1024).catch(() => null),
    safeReadJson(join(sessionDir, 'wake.json'), 256 * 1024).catch(() => null)
  ])

  const deskPanel = desk && state && panelsModule ? panelsModule.project({ ...state, ...desk }) : null

  // Images catalog + disk availability
  const imagesDir = join(sessionDir, 'images')
  const diskImages = new Set()
  try {
    const names = await readdir(imagesDir)
    for (const n of names) {
      if (n.endsWith('.png') && SHORT_ID.test(n.slice(0, -4))) diskImages.add(n.slice(0, -4))
    }
  } catch { /* no images dir yet */ }

  const metaImages = Array.isArray(spectator?.images) ? spectator.images : []
  const seenImg = new Set()
  const images = []
  for (const m of metaImages) {
    const id = typeof m?.image_id === 'string' && SHORT_ID.test(m.image_id) ? m.image_id : ''
    if (!id) continue
    seenImg.add(id)
    const hasFile = diskImages.has(id)
    images.push({
      ...m,
      has_file: hasFile,
      url: hasFile ? '/api/spectator/image/' + encodeURIComponent(id) : ''
    })
  }
  for (const id of diskImages) {
    if (seenImg.has(id)) continue
    images.push({ image_id: id, unit_ref: '—', captured_tick: null, expires_tick: null, read: false, has_file: true, url: '/api/spectator/image/' + encodeURIComponent(id) })
  }

  // Private docs (archive / debrief / skill) & math_sandbox algorithms
  const privateRoot = join(root, 'private_docs')
  const queenDocDir = join(privateRoot, session.queen_epoch)
  const docsDir = join(queenDocDir, 'docs')
  const docs = []
  try {
    await safeDir(docsDir)
    const files = await readdir(docsDir)
    for (const f of files) {
      if (!/^d[a-f0-9]{24}\.json$/.test(f)) continue
      try {
        const doc = await safeReadJson(join(docsDir, f), 2 * 1024 * 1024)
        docs.push(scrubSecrets({
          doc_id: doc.doc_id,
          title: doc.title,
          category: doc.category,
          tags: Array.isArray(doc.tags) ? doc.tags : [],
          rev: doc.rev,
          state: doc.state,
          updated_tick: String(doc.updated_tick ?? '0'),
          sections: Array.isArray(doc.sections) ? doc.sections : []
        }, secrets))
      } catch { /* skip unreadable doc */ }
    }
  } catch { /* no docs yet */ }
  docs.sort((a, b) => Number(BigInt(b.updated_tick || '0') - BigInt(a.updated_tick || '0')))

  let algorithms = []
  try {
    const alg = await safeReadJson(join(queenDocDir, 'algorithms.json'), 1024 * 1024)
    if (Array.isArray(alg)) algorithms = scrubSecrets(alg, secrets)
  } catch { /* no algorithms yet */ }

  let usage = null
  try {
    if (SHORT_ID.test(session.world_key)) {
      const rawUsage = await safeReadJson(join(privateRoot, 'usage-' + session.world_key + '.json'), 256 * 1024)
      const now = Date.now()
      usage = {
        day: rawUsage.day || '',
        usd: Number(rawUsage.usd || 0),
        callsLastHour: Array.isArray(rawUsage.calls) ? rawUsage.calls.filter(t => t > now - 3600000).length : 0
      }
    }
  } catch { /* no usage yet */ }

  if (!existsSync(queenDocDir) && existsSync(privateRoot)) {
    await mkdir(queenDocDir, { recursive: true }).catch(() => {})
  }
  const toolHistory = await syncToolHistory(sessionDir, queenDocDir, secrets)

  return {
    live: true,
    worldName,
    session,
    spectator,
    desk: deskPanel,
    wake,
    images,
    docs,
    algorithms,
    toolHistory,
    usage
  }
}

export async function readLocalSpectatorImage(worldDir, imageId) {
  if (!worldDir || !SHORT_ID.test(imageId)) throw Object.assign(new Error('invalid_image_id'), { statusCode: 400 })
  const root = join(resolve(worldDir), 'matriarchwill')
  const session = await safeReadJson(join(root, 'session.json'), 65536)
  if (!session || session.schema !== 1 || !SHORT_ID.test(session.session_epoch)) {
    throw Object.assign(new Error('no_session'), { statusCode: 404 })
  }
  const imgPath = join(root, session.session_epoch, 'images', imageId + '.png')
  const st = await lstat(imgPath)
  if (st.isSymbolicLink() || !st.isFile() || st.nlink !== 1 || st.size < 45 || st.size > 2 * 1024 * 1024) {
    throw Object.assign(new Error('invalid_image'), { statusCode: 404 })
  }
  const real = await realpath(imgPath)
  if (real.toLowerCase() !== resolve(imgPath).toLowerCase()) {
    throw Object.assign(new Error('unsafe_image'), { statusCode: 403 })
  }
  const buf = await readFile(imgPath)
  if (buf.subarray(0, 8).toString('hex') !== '89504e470d0a1a0a') {
    throw Object.assign(new Error('not_png'), { statusCode: 415 })
  }
  return buf
}

function makeSampleEyeDataUri(title, subtitle, coords, highlightLabel, tone) {
  const accent = tone === 'crimson' ? '#dc5850' : '#42ba85'
  const svg = [
    '<svg xmlns="http://www.w3.org/2000/svg" width="640" height="360" viewBox="0 0 640 360">',
    '<defs>',
    '<linearGradient id="sky" x1="0" y1="0" x2="0" y2="1"><stop offset="0%" stop-color="#111618"/><stop offset="55%" stop-color="#19211d"/><stop offset="100%" stop-color="#121411"/></linearGradient>',
    '<radialGradient id="glow" cx="50%" cy="46%" r="55%"><stop offset="0%" stop-color="' + accent + '" stop-opacity="0.22"/><stop offset="100%" stop-color="#0d0e0d" stop-opacity="0"/></radialGradient>',
    '</defs>',
    '<rect width="640" height="360" fill="url(#sky)"/>',
    '<rect width="640" height="360" fill="url(#glow)"/>',
    // Blocky Minecraft horizon terrain silhouette
    '<path d="M0 245 L70 245 L70 225 L145 225 L145 205 L220 205 L220 175 L265 175 L265 155 L340 155 L340 185 L415 185 L415 215 L520 215 L520 235 L640 235 L640 360 L0 360 Z" fill="#181c17" stroke="#2c3329" stroke-width="2"/>',
    // Fortress wall / machinery blocks
    '<rect x="235" y="162" width="38" height="38" fill="#2b2f2a" stroke="#474d44" stroke-width="2"/>',
    '<rect x="275" y="162" width="38" height="38" fill="#3a3326" stroke="#dca03a" stroke-width="2"/>',
    '<rect x="315" y="162" width="38" height="38" fill="#2b2f2a" stroke="#474d44" stroke-width="2"/>',
    '<rect x="275" y="202" width="38" height="38" fill="#2b2f2a" stroke="#474d44" stroke-width="2"/>',
    // Target reticle
    '<rect x="266" y="153" width="56" height="56" fill="none" stroke="' + accent + '" stroke-width="2" stroke-dasharray="6 4"/>',
    '<line x1="294" y1="142" x2="294" y2="153" stroke="' + accent + '" stroke-width="1.5"/>',
    '<line x1="294" y1="209" x2="294" y2="220" stroke="' + accent + '" stroke-width="1.5"/>',
    // Mycelial vignette & scanlines
    '<rect x="14" y="14" width="612" height="332" rx="6" fill="none" stroke="rgba(232,224,200,0.16)" stroke-width="1"/>',
    '<text x="28" y="42" fill="#ece7db" font-family="Segoe UI,Microsoft YaHei,sans-serif" font-size="16" font-weight="700">' + title + '</text>',
    '<text x="28" y="64" fill="#a49f91" font-family="Consolas,monospace" font-size="12">' + subtitle + '</text>',
    '<rect x="28" y="294" width="248" height="34" rx="5" fill="rgba(13,14,13,0.82)" stroke="' + accent + '" stroke-width="1"/>',
    '<text x="40" y="316" fill="' + accent + '" font-family="Segoe UI,Microsoft YaHei,sans-serif" font-size="13" font-weight="600">' + highlightLabel + '</text>',
    '<text x="612" y="318" text-anchor="end" fill="#a49f91" font-family="Consolas,monospace" font-size="12">' + coords + '</text>',
    '</svg>'
  ].join('')
  return 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(svg)
}

export function buildSampleSpectatorBundle() {
  const img1 = makeSampleEyeDataUri('哨戒体 v01 · 东墙外围第一视角实拍', '640×360 无 HUD · 演示样例帧 · 刻 594', '机位 (296, 71, -182)', '观测焦点：露天机械动力机壳与石砖外墙', 'crimson')
  const img2 = makeSampleEyeDataUri('哨戒体 v02 · 河谷矿道入口实拍', '640×360 无 HUD · 演示样例帧 · 刻 582', '机位 (184, 65, -310)', '观测焦点：裸露铁矿脉与玩家巡逻路线', 'emerald')
  return {
    ok: true,
    live: false,
    source: 'sample',
    worldName: '演示战局（非实时）',
    session: {
      schema: 1, world_key: 'demo_w1', session_epoch: 'demo_s1', queen_epoch: 'demo_q1',
      tick: '600', reign_mode: 'active', requires_setup: false, renderer_status: 'local_client', memory_policy: 'wipe'
    },
    spectator: {
      schema: 1,
      kind: 'local_spectator',
      tick: '600',
      reign_mode: 'active',
      requires_setup: false,
      renderer_status: 'local_client',
      structure_grief_mode: 'standard',
      blind_species_discovery: false,
      allow_armed_nuke_bombard: false,
      queen_site: { dimension: 'minecraft:overworld', x: 128, y: 68, z: -240 },
      wake: {
        tick: '598',
        wake: true,
        reasons: ['mind_alert', 'block_contact_burst', 'mental_domain_exposure'],
        summary: '东线心智 m2 连续回报 4 次石墙受阻；精神领域检测到 1 名未戴防精神头盔玩家闯入；中继线 t2 遭半路截胡。',
        catalog_total: 18,
        new_count: 6
      },
      balance: {
        vault_b: '14400000', vault_cap_b: '216000000', vault_reserved_b: '1200000',
        energy: '2160000', energy_cap: '12000000', energy_regen_per_sec: '42000',
        heat: 67, heat_cap: 100, direct_used: 3, direct_cap: 8,
        active_hatch_slots: 8, max_hatch_slots: 12, hatch_queue_len: 12,
        active_cradles: 3, suspended_cradles: 1, cradle_energy_upkeep_per_min: '360000',
        refunded_b: '5760000', freed_energy_upkeep_per_min: '120000',
        in_transit_count: 1, transfer_review_count: 0, in_transit_b: '109201', relay_transfer_count: 1,
        last_tribute: { tick: '560', local_debited_b: '120000', vault_credited_b: '109200', distance_loss_b: '10800', route_mode: 'relay', relay_hops: 3 }
      },
      vent_heat: {
        heat_readable: true, heat: 67, heat_cap: 100, heat_opening: true, vent_state: 'open',
        surviving_tendril_groups: 3,
        tendrils: [{ alive: true }, { alive: true }, { alive: false }, { alive: true }],
        cooling_breakdown: { native_per_sec: 6, mind_bonus_per_sec: 4.5, chest_open_bonus_per_sec: 7.5, total_per_sec: 18 }
      },
      intel: {
        blind_mode: false,
        discovered_species: [
          'spore:inf_human', 'spore:knight', 'spore:griefer', 'spore:braiomil',
          'spore:stalker', 'spore:spitter', 'spore:howler', 'spore:scamper',
          'spore:vigil', 'spore:verva', 'spore:reconstructor', 'spore:sieger'
        ],
        anonymous_aliases: {},
        inbox: [
          { event_id: 'ev_598', kind: 'block_contact', source_ref: 'u03', node_ref: 'm2', species: 'spore:griefer', seen_tick: '598', received_tick: '598', expires_tick: '1798', read: false, payload: { method: 'breach_path', outcome: 'broken', coarse_hardness: 'medium', block_hint: 'create:andesite_casing' } },
          { event_id: 'ev_596', kind: 'damage', source_ref: 'u01', node_ref: 'm2', species: 'spore:knight', seen_tick: '596', received_tick: '596', expires_tick: '1796', read: true, payload: { net_hp_loss: 11.5, hp_after: 28.5, source: 'player_melee' } },
          { event_id: 'ev_594', kind: 'enemy', source_ref: 'v01', node_ref: 'm2', species: 'spore:vigil', seen_tick: '594', received_tick: '594', expires_tick: '1794', read: true, payload: { target_ref: 'p1', see_through: true, hp: 20, armor: ['minecraft:iron_chestplate', 'minecraft:iron_leggings'], held: 'minecraft:diamond_sword', effects: ['minecraft:strength'] } },
          { event_id: 'ev_591', kind: 'block_contact', source_ref: 'u05', node_ref: 'm3', species: 'spore:howitzer', seen_tick: '591', received_tick: '591', expires_tick: '1791', read: true, payload: { method: 'projectile', outcome: 'resisted', coarse_hardness: 'hard' } },
          { event_id: 'ev_586', kind: 'vibration', source_ref: 'u02', node_ref: 'm1', species: 'spore:stalker', seen_tick: '586', received_tick: '586', expires_tick: '1786', read: true, payload: { range_blocks: 16, bearing: 'east_north' } }
        ],
        mental_domain: [
          {
            target_ref: 'p1',
            seen_tick: '599',
            pos: { x: 268.4, y: 70.0, z: -195.2 },
            inventory: [
              { item_id: 'minecraft:diamond_sword', count: 1 },
              { item_id: 'minecraft:golden_apple', count: 6 },
              { item_id: 'minecraft:ender_pearl', count: 4 },
              { item_id: 'create:andesite_casing', count: 24 }
            ]
          }
        ],
        units: [
          { unit_ref: 'u01', species: 'spore:knight', tier: 'evolved', region_ref: 'm2', direct: true, elite: true, team_ref: 't1', order_id: 'o2', linked: true, observed: true, x: 282, y: 70, z: -190, hp: 28.5, max_hp: 40 },
          { unit_ref: 'u02', species: 'spore:stalker', tier: 'hyper', region_ref: 'm1', direct: true, elite: true, team_ref: 't1', order_id: 'o2', linked: true, observed: true, x: 245, y: 69, z: -204, hp: 58, max_hp: 65 },
          { unit_ref: 'u03', species: 'spore:griefer', tier: 'evolved', region_ref: 'm2', direct: false, elite: false, team_ref: 't1', order_id: 'o2', linked: true, observed: true, x: 291, y: 70, z: -186, hp: 31, max_hp: 36 },
          { unit_ref: 'u04', species: 'spore:spitter', tier: 'evolved', region_ref: 'm2', direct: true, elite: false, team_ref: 't1', order_id: 'o2', linked: true, observed: true, x: 274, y: 71, z: -198, hp: 22, max_hp: 26 },
          { unit_ref: 'u05', species: 'spore:howitzer', tier: 'calamity', region_ref: 'm3', direct: false, elite: true, team_ref: 't2', order_id: 'o1', linked: true, observed: true, x: 356, y: 74, z: -140, hp: 420, max_hp: 450 },
          { unit_ref: 'v01', species: 'spore:vigil', tier: 'organoid', region_ref: 'm2', direct: false, elite: false, linked: true, observed: true, x: 296, y: 71, z: -182, hp: 30, max_hp: 30 },
          { unit_ref: 'v02', species: 'spore:vigil', tier: 'organoid', region_ref: 'm1', direct: false, elite: false, linked: true, observed: true, x: 184, y: 65, z: -310, hp: 30, max_hp: 30 },
          { unit_ref: 's01', species: 'spore:sinker', tier: 'organoid', region_ref: 'm2', direct: false, elite: false, linked: true, observed: true, x: 286, y: 70, z: -188, hp: 20, max_hp: 20 },
          { unit_ref: 's02', species: 'spore:sinker', tier: 'organoid', region_ref: 'm3', direct: false, elite: false, linked: true, observed: true, x: 332, y: 69, z: -158, hp: 20, max_hp: 20 },
          { unit_ref: 'c01', species: 'spore:cradle', tier: 'organoid', region_ref: 'm1', direct: false, elite: false, linked: true, observed: true, x: 142, y: 68, z: -232, hp: 60, max_hp: 60 },
          { unit_ref: 'c02', species: 'spore:cradle', tier: 'organoid', region_ref: 'm1', direct: false, elite: false, linked: true, observed: true, x: 118, y: 68, z: -252, hp: 60, max_hp: 60 },
          { unit_ref: 'c03', species: 'spore:cradle', tier: 'organoid', region_ref: 'm2', direct: false, elite: false, linked: true, observed: true, x: 256, y: 69, z: -208, hp: 60, max_hp: 60 },
          { unit_ref: 'c04', species: 'spore:cradle', tier: 'organoid', region_ref: 'm3', direct: false, elite: false, linked: true, observed: true, x: 402, y: 70, z: -128, hp: 60, max_hp: 60 },
          { unit_ref: 'k01', species: 'spore:verva', tier: 'organoid', region_ref: 'm2', direct: false, elite: false, linked: true, observed: true, x: 262, y: 69, z: -205, hp: 40, max_hp: 40 },
          { unit_ref: 'k02', species: 'spore:reconstructor', tier: 'organoid', region_ref: 'm1', direct: false, elite: false, linked: true, observed: true, x: 146, y: 68, z: -224, hp: 180, max_hp: 180 }
        ]
      },
      minds: [
        {
          node_ref: 'm1', region_ref: 'r1', dimension: 'minecraft:overworld', pos: { x: 162, y: 68, z: -236 },
          online: true, loaded: true, lost: false, dormant: false, is_research: true,
          balance_b: '3600000', reserved_b: '600000', available_b: '3000000', sampled_tick: '600',
          distance_blocks: 34.2, zone_tier: 'queen_core', route_mode: 'direct', relay_hops: 0, relay_node_refs: [], loss_ratio: 0,
          cooling_bonus_per_sec: 1.5, hatch_slots_bonus: 2,
          rules: [{ rule_id: 'rule_1', rule_kind: 'low_balance_alert', status: 'active', uses_left: 99, condition: { below_b: '1200000' } }]
        },
        {
          node_ref: 'm2', region_ref: 'r2', dimension: 'minecraft:overworld', pos: { x: 288, y: 70, z: -192 },
          online: true, loaded: true, lost: false, dormant: false, is_research: false,
          balance_b: '4800000', reserved_b: '1200000', available_b: '3600000', sampled_tick: '600',
          distance_blocks: 167.0, zone_tier: 'queen_core', route_mode: 'direct', relay_hops: 0, relay_node_refs: [], loss_ratio: 0,
          cooling_bonus_per_sec: 1.5, hatch_slots_bonus: 2,
          rules: [
            { rule_id: 'rule_2', rule_kind: 'auto_capture', status: 'active', uses_left: 12, condition: { kind: 'damage', camera_ref: 'v01' } },
            { rule_id: 'rule_3', rule_kind: 'local_contingency', status: 'active', uses_left: 3, contingency_action: { kind: 'local_reinforce', species: 'spore:knight', count: 2 } }
          ]
        },
        {
          node_ref: 'm3', region_ref: 'r3', dimension: 'minecraft:overworld', pos: { x: 510, y: 72, z: -115 },
          online: true, loaded: true, lost: false, dormant: false, is_research: false,
          balance_b: '1800000', reserved_b: '0', available_b: '1800000', sampled_tick: '600',
          distance_blocks: 401.9, zone_tier: 'mind_zone', route_mode: 'relay', relay_hops: 1, relay_node_refs: ['m2'], loss_ratio: 0.03,
          cooling_bonus_per_sec: 1.5, hatch_slots_bonus: 2,
          rules: [{ rule_id: 'rule_4', rule_kind: 'alert', status: 'active', uses_left: 20, condition: { kind: 'block_contact', contact_burst_ge: 3 } }]
        },
        {
          node_ref: 'm4', region_ref: 'r4', dimension: 'minecraft:overworld', pos: { x: 1068, y: 66, z: 105 },
          online: false, loaded: false, lost: false, dormant: false, is_research: false,
          balance_b: '912000', reserved_b: '0', available_b: '912000', sampled_tick: '540',
          distance_blocks: 1001.3, zone_tier: 'mind_zone', route_mode: 'relay', relay_hops: 3, relay_node_refs: ['m1', 'm2', 'm3'], loss_ratio: 0.09,
          cooling_bonus_per_sec: 0, hatch_slots_bonus: 0,
          rules: []
        }
      ],
      transfers: {
        in_transit_count: 1, transfer_review_count: 0, in_transit_b: '109201', relay_transfer_count: 1,
        transfers: [
          { transfer_id: 't3', status: 'in_transit', tick: '595', start_tick: '595', arrive_tick: '845', from: 'vault', to: 'm4', route_mode: 'relay', distance_blocks: 1000, loss_ratio: 0.09, relay_hops: 3, relay_node_refs: ['m1', 'm2', 'm3'], origin_debited_b: '120001', distance_loss_b: '10800', in_transit_b: '109201', destination_credited_b: '0', abort_loss_b: '0', refund_b: '0', origin_refunded_b: '0' },
          { transfer_id: 't2', status: 'aborted', tick: '580', start_tick: '450', arrive_tick: '700', from: 'vault', to: 'm4', route_mode: 'relay', distance_blocks: 1000, loss_ratio: 0.09, relay_hops: 3, relay_node_refs: ['m1', 'm2', 'm3'], origin_debited_b: '120001', distance_loss_b: '10800', in_transit_b: '0', destination_credited_b: '0', abort_loss_b: '54601', refund_b: '54600', origin_refunded_b: '54600' },
          { transfer_id: 't1', status: 'arrived', tick: '501', start_tick: '1', arrive_tick: '501', from: 'vault', to: 'm4', route_mode: 'direct', distance_blocks: 1000, loss_ratio: 0.24, relay_hops: 0, relay_node_refs: [], origin_debited_b: '120001', distance_loss_b: '28800', in_transit_b: '0', destination_credited_b: '91201', abort_loss_b: '0', refund_b: '0', origin_refunded_b: '0' }
        ]
      },
      cradles: [
        { unit_ref: 'c01', order_index: 1, active: true, tribute_tier: 1, tribute_b_per_min: 6.0, energy_upkeep_per_min: 1.0 },
        { unit_ref: 'c02', order_index: 2, active: true, tribute_tier: 1, tribute_b_per_min: 6.0, energy_upkeep_per_min: 1.0 },
        { unit_ref: 'c03', order_index: 3, active: true, tribute_tier: 1, tribute_b_per_min: 6.0, energy_upkeep_per_min: 1.0 },
        { unit_ref: 'c04', order_index: 4, active: false, tribute_tier: 0, tribute_b_per_min: 0.0, energy_upkeep_per_min: 0.0 }
      ],
      production: {
        delivered_count: 14, failed_count: 1, pending_count: 2, offline_count: 0,
        slots: [
          { queue_id: 'ord_cal_1', line: 1, locked: true, priority: 10, hatch_ticks: 2400, remaining_ticks: 1380, species: 'spore:sieger', carrier_kind: 'spore:reconstructor', placement_mode: 'area', target_pos: { x: 146, y: 68, z: -224 } },
          { queue_id: 'ord_ev_2', line: 1, locked: true, priority: 50, hatch_ticks: 400, remaining_ticks: 120, species: 'spore:knight', carrier_kind: 'spore:verva', placement_mode: 'program', template_id: 'tpl_breach', template_ver: 3 },
          { queue_id: 'ord_ev_2', line: 2, locked: true, priority: 50, hatch_ticks: 400, remaining_ticks: 210, species: 'spore:griefer', carrier_kind: 'spore:verva', placement_mode: 'program', template_id: 'tpl_breach', template_ver: 3 },
          { queue_id: 'ord_hy_3', line: 1, locked: true, priority: 80, hatch_ticks: 800, remaining_ticks: 540, species: 'spore:stalker', carrier_kind: 'spore:verva', placement_mode: 'exact', target_pos: { x: 280, y: 70, z: -190 } },
          { queue_id: 'ord_nm_4', line: 1, locked: false, priority: 100, hatch_ticks: 200, remaining_ticks: 200, species: 'spore:inf_human', carrier_kind: 'spore:verva', placement_mode: 'program' },
          { queue_id: 'ord_nm_4', line: 2, locked: false, priority: 100, hatch_ticks: 200, remaining_ticks: 200, species: 'spore:inf_human', carrier_kind: 'spore:verva', placement_mode: 'program' }
        ],
        carriers: [
          { carrier_ref: 'k01', order_id: 'ord_ev_1', carrier_kind: 'spore:verva', species: 'spore:knight', status: 'pending', template_id: 'tpl_breach', template_ver: 3 },
          { carrier_ref: 'k02', order_id: 'ord_cal_0', carrier_kind: 'spore:reconstructor', species: 'spore:sieger', status: 'pending' }
        ]
      },
      forces: {
        rallies: [
          { rally_ref: 'rally_east', x: 278, y: 70, z: -194 },
          { rally_ref: 'rally_nest', x: 136, y: 68, z: -238 }
        ],
        direct_units: ['u01', 'u02', 'u04'],
        elite_units: ['u01', 'u02', 'u05'],
        teams: [
          { team_ref: 't1', leader_ref: 'u01', formation: 'line', members: ['u01', 'u02', 'u03', 'u04'] },
          { team_ref: 't2', leader_ref: 'u05', formation: 'reserve', members: ['u05'] }
        ],
        orders: [
          {
            order_id: 'o2', team_ref: 't1', order_type: 'expedition', expedition_mode: 'assault', state: 'in_position',
            stopped: false, indiscriminate: false, delivery_only: false, takeover: false, formation: 'line',
            start_tick: '540', end_tick: '6740', destination: { x: 295, y: 70, z: -184, radius: 12 },
            members: ['u01', 'u02', 'u03', 'u04'], focus_targets: ['p1'],
            accepted_count: 4, delivered_count: 4, applied_count: 4, observed_count: 3, blocked_count: 0, arrived_count: 3, unknown_count: 0,
            waypoints: [{ unit_ref: 'u01', x: 288, y: 70, z: -188 }, { unit_ref: 'u03', x: 293, y: 70, z: -185 }]
          }
        ]
      },
      bombards: [
        {
          order_id: 'o1', state: 'applied', stopped: false, aim_kind: 'XYZ',
          x: 294, y: 72, z: -180, max_rounds: 6, current_round: 4, rounds_fired: 3,
          allow_armed_nuke: false, start_tick: '588', end_tick: '988',
          shooters: ['u05'], retired_shooters: []
        }
      ],
      behavior: {
        templates: [
          {
            template_id: 'tpl_breach', version: 3, species: 'spore:griefer', withdrawn: false, reserved_slots: 4,
            rules: [
              {
                priority: 10,
                conditions: [{ id: 'self_hp_ratio_lt', params: { value: 0.3 } }],
                actions: [{ id: 'retreat_to_rally', params: { rally_ref: 'rally_east' } }, { id: 'emit_alert', params: { tag: 'low_hp_pullback' } }]
              },
              {
                priority: 20,
                conditions: [{ id: 'path_or_los_blocked', params: {} }],
                actions: [{ id: 'breach_path', params: { target_preference: 'specific_blocks', target_blocks: ['create:andesite_casing', '#forge:ores'] } }]
              }
            ]
          },
          {
            template_id: 'tpl_kite', version: 1, species: 'spore:spitter', withdrawn: false, reserved_slots: 2,
            rules: [
              {
                priority: 15,
                conditions: [{ id: 'target_in_range', params: { min: 0, max: 7 } }],
                actions: [{ id: 'kite_at_range', params: { preferred_blocks: 14 } }, { id: 'trigger_capture', params: {} }]
              }
            ]
          }
        ],
        trials: [
          {
            unit_ref: 'u03', species: 'spore:griefer', trial_only: true,
            rules: [
              {
                priority: 5,
                conditions: [{ id: 'mind_contact_burst_ge', params: { window_ticks: 120, count: 3 } }],
                actions: [{ id: 'breach_path', params: { target_preference: 'specific_blocks', target_blocks: ['create:andesite_casing'] } }]
              }
            ]
          }
        ],
        bindings: {
          u01: { template_id: 'tpl_breach', version: 3 },
          u04: { template_id: 'tpl_kite', version: 1 }
        }
      },
      mutations: [
        {
          node_ref: 'm1', batch_id: 'mut_b1', target_species: 'spore:knight',
          template_id: 'tpl_breach', template_ver: 3, level: 4,
          draws_remaining: 14, initial_draws: 20, slot_share: '21/36', template_total_cap: 0.5, expires_tick: '2400'
        }
      ]
    },
    images: [
      { image_id: 'img_v01_594', unit_ref: 'v01', captured_tick: '594', expires_tick: '1794', price_e: '0', read: true, has_file: true, url: img1 },
      { image_id: 'img_v02_582', unit_ref: 'v02', captured_tick: '582', expires_tick: '1782', price_e: '960000', read: false, has_file: true, url: img2 }
    ],
    docs: [
      {
        doc_id: 'd_skill_01', title: 'SOP · 东线机械堡垒破障与开胸散热窗口控制', category: 'skill',
        tags: ['破障', '散热', '补给反截胡'], rev: 4, state: 'active', updated_tick: '597',
        sections: [{
          heading: '核心执行守则',
          evidence_grade: 'sop',
          evidence_refs: ['ev_598', 'img_v01_594'],
          body: '1. 面对石砖与机械动力露天设施时，先用 tpl_breach 拆毁可见外露机壳，严禁在 standard 档下让爆破波及受保护箱子区。\n2. 连续施放炮击与远征导致热量突破 65 时，立刻调用 vent_heat(open) 吃满触手散热，但必须确认附近无高爆发玩家贴脸。\n3. 远距 1,000 格以上补给优先走三跳心智中继（9% 路损、250 刻到账），若中继心智掉血立刻派预备队护卫。'
        }]
      },
      {
        doc_id: 'd_archive_01', title: '玩家 p1 装备与防线档案', category: 'archive',
        tags: ['玩家情报', '精神领域'], rev: 3, state: 'active', updated_tick: '599',
        sections: [{
          heading: '已确认情报汇总',
          evidence_grade: 'observed',
          evidence_refs: ['ev_594'],
          body: '目标 p1 当前身着铁套胸甲与护腿、手持钻石剑并带有力量增益，尚未佩戴防精神头盔（spore:inf_up_helmet）。东墙外侧存在露天安山机壳与石砖外层，内层疑似藏有能源设施。'
        }]
      },
      {
        doc_id: 'd_debrief_01', title: '复盘 · t2 补给被半路截胡损失 50% 复盘', category: 'debrief',
        tags: ['后勤', '截胡'], rev: 1, state: 'active', updated_tick: '585',
        sections: [{
          heading: '失误与改进',
          evidence_grade: 'counterexample',
          evidence_refs: ['t2'],
          body: '第 450 刻发往 m4 的补给 t2 因中继节点防御空虚在半途被玩家打断，净额永久蒸发 50%。下次发大额调拨前，须先在沿途心智挂接 local_reinforce 本地应急预案。'
        }]
      }
    ],
    algorithms: [
      {
        name: 'ballistic_drop',
        description: '计算重炮在不同水平距离与高差下的抛物线落点与安全射界',
        params: ['dist', 'dy', 'speed'],
        expression: 'let t = dist / max(speed, 1); dy - 0.5 * 9.8 * t * t'
      },
      {
        name: 'cradle_roi_10m',
        description: '估算新建 1 座一档摇篮 10 分钟净生物质收益（扣除造价 80 质）',
        params: ['minutes', 'tier1_rate'],
        expression: 'minutes * tier1_rate - 80'
      }
    ],
    toolHistory: [
      { request_id: 'r_599', op: 'vent_heat', tick: '599', accepted: true, delivered: true, applied: true, observed: true, error: null, charged_b: '0', charged_e: '0', heat_delta: 0, args: { action: 'open', reason: '热量达 67，利用 3 组存活触手开胸急降' }, private_result: { vent_state: 'open', cooling_per_sec: 18, chest_open_bonus_per_sec: 7.5 } },
      { request_id: 'r_598', op: 'bombard_point', tick: '598', accepted: true, delivered: true, applied: true, observed: true, error: null, charged_b: '1440000', charged_e: '2880000', heat_delta: 12, args: { shooters: ['u05'], aim: { kind: 'XYZ', x: 294, y: 72, z: -180 }, max_rounds: 6 }, private_result: { order_id: 'o1', rounds_fired: 3, state: 'applied' } },
      { request_id: 'r_596', op: 'read_intel', tick: '596', accepted: true, delivered: true, applied: true, observed: true, error: null, charged_b: '0', charged_e: '120000', heat_delta: 0.5, args: { mode: 'mental_domain' }, private_result: { targets_found: 1, unhelmeted_refs: ['p1'] } },
      { request_id: 'r_595', op: 'transfer_biomass', tick: '595', accepted: true, delivered: true, applied: true, observed: false, error: null, charged_b: '120001', charged_e: '120000', heat_delta: 0.5, args: { transfers: [{ from: 'vault', to: 'm4', amount_b: '120001' }] }, private_result: { transfer_id: 't3', route_mode: 'relay', relay_hops: 3, arrive_tick: '845' } },
      { request_id: 'r_594', op: 'read_image', tick: '594', accepted: true, delivered: true, applied: true, observed: true, error: null, charged_b: '0', charged_e: '960000', heat_delta: 4.0, args: { image_id: 'img_v01_594' }, private_result: { image_id: 'img_v01_594', width: 640, height: 360, delivered: true } },
      { request_id: 'r_590', op: 'deploy_and_produce', tick: '590', accepted: true, delivered: true, applied: true, observed: true, error: null, charged_b: '1920000', charged_e: '240000', heat_delta: 1.0, args: { action: 'produce', species: 'spore:knight', count: 2, template_id: 'tpl_breach', template_ver: 3, placement: { mode: 'program' } }, private_result: { queue_id: 'ord_ev_2', hatch_ticks: 400, carrier_kind: 'spore:verva' } },
      { request_id: 'r_588', op: 'edit_behavior', tick: '588', accepted: true, delivered: true, applied: true, observed: true, error: null, charged_b: '5760000', charged_e: '2880000', heat_delta: 12.0, args: { action: 'template_update', template_id: 'tpl_breach', expected_rev: 2 }, private_result: { template_id: 'tpl_breach', rev: 3, available: true } },
      { request_id: 'r_586', op: 'math_sandbox', tick: '586', accepted: true, delivered: true, applied: true, observed: true, error: null, charged_b: '0', charged_e: '0', heat_delta: 0, args: { action: 'run', name: 'ballistic_drop', inputs: { dist: 48, dy: 4, speed: 22 } }, private_result: { name: 'ballistic_drop', value: -19.31 } },
      { request_id: 'r_584', op: 'order_force', tick: '584', accepted: true, delivered: true, applied: true, observed: true, error: null, charged_b: '0', charged_e: '1440000', heat_delta: 6.0, args: { order_type: 'expedition', expedition_mode: 'assault', scope: { team_ref: 't1' }, destination: { pos: { x: 295, y: 70, z: -184 }, area_radius: 12 } }, private_result: { order_id: 'o2', state: 'in_position' } },
      { request_id: 'r_580', op: 'doc_write', tick: '580', accepted: true, delivered: true, applied: true, observed: true, error: null, charged_b: '0', charged_e: '0', heat_delta: 0, args: { mode: 'replace', doc_id: 'd_skill_01', expected_rev: 3, section: '核心执行守则' }, private_result: { doc_id: 'd_skill_01', rev: 4, conflict: false } },
      { request_id: 'r_575', op: 'tune_mutation', tick: '575', accepted: true, delivered: true, applied: true, observed: true, error: null, charged_b: '14400000', charged_e: '4800000', heat_delta: 20.0, args: { action: 'bias', node_ref: 'm1', source_species: 'spore:inf_human', target_species: 'spore:knight', template_id: 'tpl_breach', template_ver: 3, level: 4 }, private_result: { batch_id: 'mut_b1', slot_share: '21/36', draws_remaining: 20 } },
      { request_id: 'r_570', op: 'query_minds', tick: '570', accepted: true, delivered: true, applied: true, observed: true, error: null, charged_b: '0', charged_e: '0', heat_delta: 0, args: {}, private_result: { online_count: 3, total_count: 4 } }
    ],
    usage: { day: '2026-12-27', usd: 0.18, callsLastHour: 14 }
  }
}
