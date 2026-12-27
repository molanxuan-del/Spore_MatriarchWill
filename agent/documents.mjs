import { randomBytes } from 'node:crypto'
import { readdir } from 'node:fs/promises'
import { join } from 'node:path'
import { check, exclusive, directory, publish, readJson, shortId, amount } from './files.mjs'

const fold = s => s.normalize('NFKC').toLowerCase()
const summary = ({ doc_id, title, category, tags, rev, state, updated_tick }) =>
  ({ doc_id, title, category, tags, rev, state, updated_tick })
const file = (dir, id) => join(dir, shortId(id) + '.json')
const maxDoc = 16 * 1024 * 1024

async function load(dir, id) {
  const doc = await readJson(file(dir, id), false, maxDoc)
  check(doc.doc_id === id)
  return doc
}
async function all(dir) {
  const docs = []
  for (const name of await readdir(dir)) {
    if (/^d[a-f0-9]{24}\.json$/.test(name)) docs.push(await load(dir, name.slice(0, -5)))
  }
  return docs.sort((a, b) => Number(amount(b.updated_tick) - amount(a.updated_tick)) ||
    a.doc_id.localeCompare(b.doc_id))
}
function validateText(value) {
  if (typeof value === 'object' && value !== null) Object.values(value).forEach(validateText)
  if (typeof value === 'string') {
    check(value.trim() && value.isWellFormed() &&
      !/[/\\]|\.\.|(?:^|\s)[a-z]:\S|[\u0000-\u0008\u000b\u000c\u000e-\u001f]/i.test(fold(value)))
  }
}

// The latest pointer only advances on an active, verified reign. Waiting sessions never inherit.
export async function openDocuments(bridge) {
  const { world_key, queen_epoch, memory_policy } = await bridge.verifySession()
  const base = await directory(join(bridge.root, 'private_docs'), true)
  const latest = join(base, 'last-' + shortId(world_key) + '.json')
  const home = await directory(join(base, shortId(queen_epoch)), true)
  const dir = await directory(join(home, 'docs'), true)
  const index = join(home, 'index.json')
  const current = await readJson(index, true)
  const verify = () => bridge.verifySession()
  if (current) {
    check(current.world_key === world_key && current.queen_epoch === queen_epoch)
  } else {
    const prior = await readJson(latest, true)
    if (memory_policy === 'inherit' && prior && prior.queen_epoch !== queen_epoch) {
      const parent = await directory(join(base, shortId(prior.queen_epoch)))
      const source = await readJson(join(parent, 'index.json'))
      check(source.world_key === world_key && source.queen_epoch === prior.queen_epoch)
      const saved = await readJson(join(parent, 'algorithms.json'), true)
      if (saved) await publish(join(home, 'algorithms.json'), saved, undefined, verify)
      for (const doc of await all(await directory(join(parent, 'docs')))) {
        if (doc.state === 'active') await publish(file(dir, doc.doc_id), { ...doc, history: [] }, undefined, verify)
      }
    }
    await publish(index, { schema: 1, world_key, queen_epoch }, undefined, verify)
  }
  await publish(latest, { queen_epoch }, undefined, verify)
  return new Documents(dir, verify)
}

class Documents {
  constructor(dir, verify) {
    this.dir = dir
    this.verify = verify
  }
  async algorithms(write, operation) {
    const target = join(this.dir, '..', 'algorithms.json')
    const transact = async () => {
      await this.verify()
      const rows = await readJson(target,true) ?? []
      check(Array.isArray(rows) && rows.length <= 64, 'pending_review')
      const result = operation(rows)
      if (write) {
        check(Buffer.byteLength(JSON.stringify(rows)) <= 1048576, 'budget_limit')
        await publish(target,rows,undefined,this.verify)
      }
      return result
    }
    return write ? exclusive(target,transact) : transact()
  }
  async listSkillTitles() {
    await this.verify()
    return (await this.filter({ category: 'skill' })).map(({ doc_id, title, tags, rev }) =>
      ({ doc_id, title, tags, rev }))
  }
  async filter({ category, state = 'active', tag }) {
    return (await all(this.dir)).filter(d => d.state === state &&
      (!category || d.category === category) && (!tag || d.tags.includes(tag)))
  }
  async execute(op, args) {
    const { tick } = await this.verify()
    validateText(args)
    const { doc_id, page = 1, limit = 20, section, rev } = args
    if (op === 'doc_list') {
      const docs = await this.filter(args)
      return { docs: docs.slice((page - 1) * limit, page * limit).map(summary), page, has_more: docs.length > page * limit }
    }
    if (op === 'doc_search') {
      const hits = [], query = fold(args.query)
      for (const doc of await this.filter(args)) {
        const meta = [doc.title, ...doc.tags].some(t => fold(t).includes(query))
        for (const { heading, body } of doc.sections) {
          const pos = fold(body).indexOf(query)
          if (!meta && pos < 0 && !fold(heading).includes(query)) continue
          const start = Math.max(0, pos - 48)
          hits.push({ ...summary(doc), section: heading, snippet: body.slice(start, start + 192).toWellFormed() })
          if (hits.length >= limit) return { hits }
          if (meta) break
        }
      }
      return { hits }
    }
    if (op === 'doc_read') {
      const latest = await load(this.dir, doc_id)
      const doc = rev === undefined || latest.rev === rev ? latest : latest.history.find(d => d.rev === rev)
      check(doc, 'not_available')
      const pages = []
      for (const s of doc.sections) {
        if (section && s.heading !== section) continue
        const chars = Array.from(s.body)
        for (let i = 0; i < chars.length; i += 4096)
          pages.push({ ...s, body: chars.slice(i, i + 4096).join('') })
      }
      check(pages[page - 1], 'not_available')
      return { ...summary(doc), sections: [pages[page - 1]], page, has_more: pages.length > page }
    }
    check(['doc_write', 'doc_organize', 'doc_archive'].includes(op))
    const create = op === 'doc_write' && args.mode === 'create'
    if (create) check(!doc_id && !args.expected_rev)
    const id = create ? 'd' + randomBytes(12).toString('hex') : shortId(doc_id)
    const target = file(this.dir, id)
    // Serialize the read/compare/publish transaction even across two service processes.
    return exclusive(target, async () => {
      const { history, ...prior } = create
        ? { doc_id: id, title: section, category: 'archive', tags: [], rev: 0, state: 'active', sections: [], history: [] }
        : await load(this.dir, id)
      if (!create && prior.rev !== args.expected_rev)
        return { doc_id: id, rev: prior.rev, conflict: true, error: 'stale_order' }
      const doc = { ...structuredClone(prior), rev: prior.rev + 1, updated_tick: tick, history }
      if (!create) history.push(prior)
      if (op === 'doc_archive') {
        check(args.action === 'archive' || args.action === 'restore')
        doc.state = args.action === 'archive' ? 'archived' : 'active'
      } else {
        check(doc.state === 'active', 'not_available')
        for (const key of ['title', 'category', 'tags']) if (Object.hasOwn(args, key)) doc[key] = args[key]
        if (op === 'doc_write') {
          const i = doc.sections.findIndex(s => s.heading === section)
          const old = args.mode === 'append' ? doc.sections[i] : undefined
          const part = { heading: section, body: (old?.body ?? '') + args.body,
            evidence_grade: args.evidence_grade ?? old?.evidence_grade ?? 'hypothesis',
            evidence_refs: [...new Set([...(old?.evidence_refs ?? []), ...(args.evidence_refs ?? [])])],
            updated_tick: tick }
          doc.sections[i < 0 ? doc.sections.length : i] = part
        }
      }
      check(Buffer.byteLength(JSON.stringify(doc)) <= maxDoc, 'budget_limit')
      await publish(target, doc, undefined, this.verify)
      return { ...summary(doc), section, conflict: false }
    })
  }
}
