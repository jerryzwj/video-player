import { absolute, cleanText, playableLines, type Cat, type Drama } from './parse.js'
import * as repo from './repo.js'
import type { SourceRow } from './db.js'

const REQUEST_TIMEOUT = 10_000

function str(o: Record<string, unknown>, key: string): string {
  const v = o[key]
  if (v === null || v === undefined) return ''
  return String(v).trim()
}

function toNum(v: unknown): number {
  if (v === null || v === undefined || v === '') return NaN
  const n = Number(v)
  return Number.isFinite(n) ? n : NaN
}

async function fetchJson(api: string, params: Record<string, string>): Promise<Record<string, unknown>> {
  const qs = new URLSearchParams(params)
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), REQUEST_TIMEOUT)
  try {
    const resp = await fetch(`${api}?${qs.toString()}`, { signal: controller.signal })
    if (!resp.ok) throw new Error(`HTTP ${resp.status}`)
    return (await resp.json()) as Record<string, unknown>
  } finally {
    clearTimeout(timer)
  }
}

async function fetchCats(api: string): Promise<Cat[]> {
  const o = await fetchJson(api, { ac: 'list', pg: '1' })
  const arr: unknown[] = Array.isArray(o.class) ? (o.class as unknown[]) : []
  const out: Cat[] = []
  for (const c of arr as Record<string, unknown>[]) {
    const id = str(c, 'type_id') || str(c, 'id')
    const name = str(c, 'type_name') || str(c, 'name')
    if (id && name) out.push({ id, pid: str(c, 'type_pid'), name })
  }
  return out
}

async function fetchList(api: string, pg: number, tid: string): Promise<{ items: Drama[]; pageCount: number }> {
  const params: Record<string, string> = { ac: 'detail', pg: String(pg) }
  if (tid) params.t = tid
  const o = await fetchJson(api, params)

  const arr: unknown[] = Array.isArray(o.list) ? (o.list as unknown[]) : []
  const items: Drama[] = []
  for (const v of arr as Record<string, unknown>[]) {
    const id = str(v, 'vod_id')
    if (!id) continue
    items.push({
      id,
      name: str(v, 'vod_name'),
      pic: absolute(str(v, 'vod_pic'), api),
      remarks: cleanText(str(v, 'vod_remarks')),
      lines: playableLines(str(v, 'vod_play_from'), str(v, 'vod_play_url'))
    })
  }

  let pageCount = toNum(o.pagecount ?? o.pageCount)
  if (!Number.isFinite(pageCount) || pageCount < 1) pageCount = 1
  return { items, pageCount: Math.floor(pageCount) }
}

export interface CollectResult {
  sourceId: number
  categories: number
  pages: number
  videosNew: number
  videosUpdated: number
  episodes: number
  errors: string[]
}

/**
 * 采集单个源入库。maxPages > 0 限制每个分类翻页数；0 表示全量。
 * 单页/单分类失败记入 errors，不中断整体。
 */
export async function collectSource(source: SourceRow, maxPages: number): Promise<CollectResult> {
  const result: CollectResult = {
    sourceId: source.id,
    categories: 0,
    pages: 0,
    videosNew: 0,
    videosUpdated: 0,
    episodes: 0,
    errors: []
  }

  let cats: Cat[] = []
  try {
    cats = await fetchCats(source.url)
  } catch (e) {
    result.errors.push(`分类拉取失败：${e instanceof Error ? e.message : String(e)}`)
  }

  for (const c of cats) {
    repo.upsertCategory(source.id, c.id, c.name, c.pid)
  }
  result.categories = cats.length

  // 无分类时按未分类拉一次
  const targets: { tid: string; name: string }[] =
    cats.length > 0 ? cats.map((c) => ({ tid: c.id, name: c.name })) : [{ tid: '', name: '全部' }]

  for (const target of targets) {
    let page = 1
    let pageCount = 1
    while (true) {
      if (maxPages > 0 && page > maxPages) break
      try {
        const { items, pageCount: pc } = await fetchList(source.url, page, target.tid)
        pageCount = pc
        result.pages++
        for (const drama of items) {
          const isNew = repo.upsertVideo({
            sourceId: source.id,
            vodId: drama.id,
            typeId: target.tid,
            name: drama.name,
            pic: drama.pic,
            remarks: drama.remarks,
            lines: drama.lines
          })
          if (isNew) result.videosNew++
          else result.videosUpdated++
          result.episodes += drama.lines.reduce((sum, l) => sum + l.episodes.length, 0)
        }
      } catch (e) {
        result.errors.push(`[${target.name}] 第 ${page} 页：${e instanceof Error ? e.message : String(e)}`)
      }
      if (page >= pageCount) break
      page++
    }
  }

  repo.markSourceSync(source.id, result.errors.length ? 'error' : 'ok', result.errors[0] ?? null)
  return result
}
