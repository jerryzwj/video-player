import { absolute, cleanText, playableLines, type Cat, type Drama } from './parse.js'
import * as repo from './repo.js'
import { COLLECT_CONCURRENCY } from './config.js'
import type { SourceRow } from './db.js'

const REQUEST_TIMEOUT = 10_000
const RETRY_TIMES = 2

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
  const url = `${api}?${qs.toString()}`
  const origin = new URL(api).origin
  let lastErr: unknown

  for (let attempt = 0; attempt <= RETRY_TIMES; attempt++) {
    const controller = new AbortController()
    const timer = setTimeout(() => controller.abort(), REQUEST_TIMEOUT)
    try {
      const resp = await fetch(url, {
        signal: controller.signal,
        headers: { Referer: origin, 'User-Agent': 'Mozilla/5.0' }
      })
      // 4xx 不重试；429/5xx 与网络/超时错误退避重试
      if (resp.status >= 400 && resp.status < 500) throw new Error(`HTTP ${resp.status}`)
      if (!resp.ok) throw new Error(`HTTP ${resp.status}`)
      const text = await resp.text()
      let json: unknown
      try {
        json = JSON.parse(text)
      } catch {
        throw new Error('响应非 JSON')
      }
      if (typeof json !== 'object' || json === null) throw new Error('响应结构异常')
      return json as Record<string, unknown>
    } catch (e) {
      lastErr = e
      const status = e instanceof Error ? e.message : ''
      const clientErr = /HTTP 4\d\d/.test(status)
      if (attempt === RETRY_TIMES || clientErr) break
      await new Promise((r) => setTimeout(r, 300 * 2 ** attempt))
    } finally {
      clearTimeout(timer)
    }
  }
  throw lastErr instanceof Error ? lastErr : new Error('请求失败')
}

export async function fetchRemoteCats(api: string): Promise<Cat[]> {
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
      time: str(v, 'vod_time'),
      timeAdd: toNum(v.vod_time_add),
      pubdate: str(v, 'vod_pubdate'),
      area: str(v, 'vod_area'),
      lang: str(v, 'vod_lang'),
      score: str(v, 'vod_score'),
      actors: cleanText(str(v, 'vod_actor')),
      intro: cleanText(str(v, 'vod_blurb') || str(v, 'vod_content')),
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
  skipped: number
  prunedVideos: number
  prunedCategories: number
  errors: string[]
}

/** 取影片更新时间戳（毫秒）；取不到返回 0，不参与日期过滤 */
function tsOf(drama: Drama): number {
  if (Number.isFinite(drama.timeAdd) && drama.timeAdd > 0) return drama.timeAdd * 1000
  if (drama.time) {
    const t = Date.parse(drama.time.replace(/-/g, '/'))
    if (!Number.isNaN(t)) return t
  }
  return 0
}

export interface CollectOptions {
  /** 每个分类最多翻页数；0 表示不限 */
  maxPages: number
  /** 只采集最近 N 天内更新的影片；0 表示全部 */
  days: number
}

/** 单个分类的局部采集计数 */
interface TargetStats {
  pages: number
  videosNew: number
  videosUpdated: number
  episodes: number
  skipped: number
  errors: string[]
}

/** 有限并发池：按 concurrency 并发执行 items，结果保持原顺序 */
async function runPool<T, R>(items: T[], concurrency: number, fn: (item: T) => Promise<R>): Promise<R[]> {
  const results: R[] = new Array(items.length)
  let cursor = 0
  const workers = Array.from({ length: Math.min(concurrency, items.length) }, async () => {
    while (cursor < items.length) {
      const i = cursor++
      results[i] = await fn(items[i])
    }
  })
  await Promise.all(workers)
  return results
}

/**
 * 采集单个源入库。
 * - maxPages > 0 限制每个分类翻页数；0 全量翻页
 * - days > 0 仅保留该天数内更新的影片；列表按时间倒序，遇旧片即提前结束该分类
 * 单页/单分类失败记入 errors，不中断整体。
 */
export async function collectSource(source: SourceRow, opts: CollectOptions): Promise<CollectResult> {
  const { maxPages, days } = opts
  const result: CollectResult = {
    sourceId: source.id,
    categories: 0,
    pages: 0,
    videosNew: 0,
    videosUpdated: 0,
    episodes: 0,
    skipped: 0,
    prunedVideos: 0,
    prunedCategories: 0,
    errors: []
  }

  const cutoff = days > 0 ? Date.now() - days * 86_400_000 : 0
  const seenVodIds = new Set<string>()
  const seenTypeIds = new Set<string>()

  let cats: Cat[] = []
  let catsOk = true
  try {
    cats = await fetchRemoteCats(source.url)
  } catch (e) {
    catsOk = false
    result.errors.push(`分类拉取失败：${e instanceof Error ? e.message : String(e)}`)
  }

  // 归并映射：上游 type_id → 本地分类名；空 target 表示该上游分类不入库
  const mappings = repo.listMappings(source.id)

  interface Resolved {
    upTid: string
    localTypeId: string
    localName: string
  }
  let resolved: Resolved[]
  if (cats.length > 0) {
    resolved = []
    for (const c of cats) {
      if (mappings.has(c.id)) {
        const target = (mappings.get(c.id) || '').trim()
        if (!target) continue // 标记为不入库
        resolved.push({ upTid: c.id, localTypeId: target, localName: target })
      } else {
        resolved.push({ upTid: c.id, localTypeId: c.id, localName: c.name })
      }
    }
  } else {
    resolved = [{ upTid: '', localTypeId: '', localName: '全部' }]
  }

  // 本地分类入库（按归并后的本地分类去重）
  const seenLocal = new Set<string>()
  for (const t of resolved) {
    if (seenLocal.has(t.localTypeId)) continue
    seenLocal.add(t.localTypeId)
    repo.upsertCategory(source.id, t.localTypeId, t.localName, '')
    seenTypeIds.add(t.localTypeId)
  }
  result.categories = resolved.length

  const targetStats = await runPool(resolved, COLLECT_CONCURRENCY, async (target) => {
    const st: TargetStats = { pages: 0, videosNew: 0, videosUpdated: 0, episodes: 0, skipped: 0, errors: [] }
    let page = 1
    let pageCount = 1
    while (true) {
      if (maxPages > 0 && page > maxPages) break
      try {
        const { items, pageCount: pc } = await fetchList(source.url, page, target.upTid)
        pageCount = pc
        st.pages++
        let hadOld = false
        for (const drama of items) {
          const ts = tsOf(drama)
          if (cutoff > 0 && ts > 0 && ts < cutoff) {
            hadOld = true
            st.skipped++
            continue
          }
          // 无可播线路的空片不入库
          if (!drama.lines.length) {
            st.skipped++
            continue
          }
          const isNew = repo.upsertVideo({
            sourceId: source.id,
            vodId: drama.id,
            typeId: target.localTypeId,
            name: drama.name,
            pic: drama.pic,
            remarks: drama.remarks,
            time: drama.time,
            timeAdd: drama.timeAdd,
            pubdate: drama.pubdate,
            area: drama.area,
            lang: drama.lang,
            score: drama.score,
            actors: drama.actors,
            intro: drama.intro,
            lines: drama.lines
          })
          seenVodIds.add(drama.id)
          if (isNew) st.videosNew++
          else st.videosUpdated++
          st.episodes += drama.lines.reduce((sum, l) => sum + l.episodes.length, 0)
        }
        // 倒序列表：本页已出现过期片，后续更旧，结束该分类
        if (hadOld) break
      } catch (e) {
        st.errors.push(`[${target.localName}] 第 ${page} 页：${e instanceof Error ? e.message : String(e)}`)
      }
      if (page >= pageCount) break
      page++
    }
    return st
  })

  for (const st of targetStats) {
    result.pages += st.pages
    result.videosNew += st.videosNew
    result.videosUpdated += st.videosUpdated
    result.episodes += st.episodes
    result.skipped += st.skipped
    result.errors.push(...st.errors)
  }

  // 增量采集只更新最近见到时间；仅全量采集且分类拉取成功时清理失效片与旧分类
  repo.touchSeen(source.id, [...seenVodIds])
  const isFull = days === 0 && maxPages === 0
  if (isFull && catsOk) {
    result.prunedVideos = repo.pruneUnseen(source.id, seenVodIds)
    result.prunedCategories = repo.pruneCategories(source.id, seenTypeIds)
  }

  repo.markSourceSync(source.id, result.errors.length ? 'error' : 'ok', result.errors[0] ?? null)
  return result
}
