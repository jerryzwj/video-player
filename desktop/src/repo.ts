import { db, type SourceRow, type CategoryRow, type VideoRow, type LineRow, type EpisodeRow } from './db.js'
import { normalize, type Line } from './parse.js'
import { DB_PATH } from './config.js'
import { existsSync, statSync } from 'node:fs'

/** 包裹单事务：任一语句失败整体回滚，避免崩溃留残行 */
function withTx<T>(fn: () => T): T {
  db.exec('BEGIN')
  try {
    const r = fn()
    db.exec('COMMIT')
    return r
  } catch (e) {
    db.exec('ROLLBACK')
    throw e
  }
}

/** WAL 回收：PASSIVE 不阻塞读写，TRUNCATE 落盘收缩 wal 文件 */
export function checkpoint(mode: 'PASSIVE' | 'TRUNCATE' = 'PASSIVE'): void {
  db.exec(`PRAGMA wal_checkpoint(${mode})`)
}

/** 清理 FTS 中指向已删影片的孤儿索引，返回清理条数 */
export function cleanupFtsOrphans(): number {
  const r = db.prepare(`DELETE FROM videos_fts WHERE video_id NOT IN (SELECT id FROM videos)`).run()
  return Number(r.changes)
}

// ---------- 源 ----------

export function listSources(): SourceRow[] {
  return db.prepare('SELECT * FROM sources ORDER BY id ASC').all() as unknown as SourceRow[]
}

export function getSource(id: number): SourceRow | undefined {
  return db.prepare('SELECT * FROM sources WHERE id = ?').get(id) as unknown as SourceRow | undefined
}

export function getSourceByUrl(url: string): SourceRow | undefined {
  return db.prepare('SELECT * FROM sources WHERE url = ?').get(url) as unknown as SourceRow | undefined
}

export function upsertSource(name: string, url: string): SourceRow {
  const existing = getSourceByUrl(url)
  if (existing) {
    db.prepare('UPDATE sources SET name = ? WHERE id = ?').run(name, existing.id)
    return getSource(existing.id)!
  }
  const r = db.prepare('INSERT INTO sources (name, url) VALUES (?, ?)').run(name, url)
  return getSource(Number(r.lastInsertRowid))!
}

export function deleteSource(id: number): void {
  // 先清该源影片的 FTS 索引，避免 CASCADE 删片后留下孤儿索引
  db.prepare(
    `DELETE FROM videos_fts WHERE video_id IN (SELECT v.id FROM videos v WHERE v.source_id = ?)`
  ).run(id)
  db.prepare('DELETE FROM sources WHERE id = ?').run(id)
}

/** 清空某源采集的分类 / 影片 / 选集与 FTS 索引，保留源配置；重置同步状态 */
export function clearSourceData(id: number): void {
  withTx(() => {
    db.prepare(
      `DELETE FROM videos_fts WHERE video_id IN (SELECT v.id FROM videos v WHERE v.source_id = ?)`
    ).run(id)
    db.prepare(
      `DELETE FROM episodes WHERE line_id IN (SELECT l.id FROM lines l WHERE l.video_id IN (SELECT v.id FROM videos v WHERE v.source_id = ?))`
    ).run(id)
    db.prepare(
      `DELETE FROM lines WHERE video_id IN (SELECT v.id FROM videos v WHERE v.source_id = ?)`
    ).run(id)
    db.prepare('DELETE FROM videos WHERE source_id = ?').run(id)
    db.prepare('DELETE FROM categories WHERE source_id = ?').run(id)
    db
      .prepare('UPDATE sources SET last_sync_at = NULL, status = NULL, message = NULL WHERE id = ?')
      .run(id)
  })
  checkpoint('TRUNCATE')
}

/** 修改源名称 / 地址；地址被其他源占用时返回冲突提示，不写库 */
export function updateSource(
  id: number,
  name: string,
  url: string
): { item: SourceRow | undefined; error?: string } {
  const existing = getSource(id)
  if (!existing) return { item: undefined, error: '源不存在' }
  const byUrl = getSourceByUrl(url)
  if (byUrl && byUrl.id !== id) return { item: undefined, error: '该地址已被其他源占用' }
  db.prepare('UPDATE sources SET name = ?, url = ? WHERE id = ?').run(name, url, id)
  return { item: getSource(id)! }
}

export interface SourceImportResult {
  added: number
  updated: number
  skipped: number
}

/** 批量导入源：按 URL 去重，已存在则更新名称；整批单事务，失败回滚 */
export function importSources(items: { name: string; url: string }[]): SourceImportResult {
  let added = 0
  let updated = 0
  let skipped = 0
  withTx(() => {
    for (const it of items) {
      const url = (it.url || '').trim()
      if (!url) {
        skipped++
        continue
      }
      const name = (it.name || url).trim()
      const existing = getSourceByUrl(url)
      if (existing) {
        if (existing.name !== name) {
          db.prepare('UPDATE sources SET name = ? WHERE id = ?').run(name, existing.id)
          updated++
        } else {
          skipped++
        }
      } else {
        db.prepare('INSERT INTO sources (name, url) VALUES (?, ?)').run(name, url)
        added++
      }
    }
  })
  return { added, updated, skipped }
}

export function markSourceSync(id: number, status: string, message: string | null): void {
  db.prepare('UPDATE sources SET last_sync_at = ?, status = ?, message = ? WHERE id = ?').run(
    Date.now(),
    status,
    message,
    id
  )
}

/** 启动时清理上次进程异常退出残留的「采集中」状态 */
export function resetRunningSources(): void {
  db
    .prepare("UPDATE sources SET status = NULL, message = '上次采集未完成' WHERE status = 'running'")
    .run()
}

export interface SourceStat {
  videos: number
  episodes: number
  recordBytes: number
}

/** 按源聚合影片/选集数量与库内记录字节（媒体流不落库，字节为本地记录文本与地址的估算值） */
function sourceStats(): Map<number, SourceStat> {
  const map = new Map<number, SourceStat>()

  const vRows = db
    .prepare(
      `SELECT source_id AS sid, COUNT(*) AS videos,
         COALESCE(SUM(
           LENGTH(CAST(COALESCE(name, '') AS BLOB)) +
           LENGTH(CAST(COALESCE(pic, '') AS BLOB)) +
           LENGTH(CAST(COALESCE(remarks, '') AS BLOB)) +
           LENGTH(CAST(COALESCE(actors, '') AS BLOB)) +
           LENGTH(CAST(COALESCE(intro, '') AS BLOB)) +
           LENGTH(CAST(COALESCE(area, '') AS BLOB)) +
           LENGTH(CAST(COALESCE(lang, '') AS BLOB)) +
           LENGTH(CAST(COALESCE(score, '') AS BLOB))
         ), 0) AS vbytes
       FROM videos GROUP BY source_id`
    )
    .all() as { sid: number; videos: number; vbytes: number }[]

  const eRows = db
    .prepare(
      `SELECT v.source_id AS sid, COUNT(e.id) AS eps,
         COALESCE(SUM(
           LENGTH(CAST(COALESCE(e.url, '') AS BLOB)) +
           LENGTH(CAST(COALESCE(e.name, '') AS BLOB))
         ), 0) AS ebytes
       FROM episodes e
       JOIN lines l ON e.line_id = l.id
       JOIN videos v ON l.video_id = v.id
       GROUP BY v.source_id`
    )
    .all() as { sid: number; eps: number; ebytes: number }[]

  for (const r of vRows) {
    map.set(r.sid, { videos: r.videos, episodes: 0, recordBytes: r.vbytes })
  }
  for (const r of eRows) {
    const cur = map.get(r.sid) ?? { videos: 0, episodes: 0, recordBytes: 0 }
    cur.episodes = r.eps
    cur.recordBytes += r.ebytes
    map.set(r.sid, cur)
  }
  return map
}

export function listSourcesWithStats(): (SourceRow & SourceStat)[] {
  const stats = sourceStats()
  return listSources().map((s) => ({
    ...s,
    videos: stats.get(s.id)?.videos ?? 0,
    episodes: stats.get(s.id)?.episodes ?? 0,
    recordBytes: stats.get(s.id)?.recordBytes ?? 0
  }))
}

// ---------- 分类 ----------

export function upsertCategory(sourceId: number, typeId: string, name: string, pid: string): void {
  db.prepare(
    `INSERT INTO categories (source_id, type_id, name, pid) VALUES (?, ?, ?, ?)
     ON CONFLICT(source_id, type_id) DO UPDATE SET name = excluded.name, pid = excluded.pid`
  ).run(sourceId, typeId, name, pid)
}

export function listCategories(sourceId?: number): CategoryRow[] {
  const base = `
    SELECT c.*, COUNT(v.id) AS count
    FROM categories c
    LEFT JOIN videos v ON v.source_id = c.source_id AND v.type_id = c.type_id
  `
  if (sourceId) {
    return db
      .prepare(base + ' WHERE c.source_id = ? GROUP BY c.id ORDER BY c.pid ASC, c.id ASC')
      .all(sourceId) as unknown as CategoryRow[]
  }
  return db
    .prepare(base + ' GROUP BY c.id ORDER BY c.source_id ASC, c.pid ASC, c.id ASC')
    .all() as unknown as CategoryRow[]
}

// ---------- 分类归并映射 ----------

export interface CategoryMapping {
  typeId: string
  /** 归并后的本地分类名；空字符串表示该上游分类不入库 */
  target: string
}

/** 读取某源的映射：type_id → 本地归并名（空串=不入库）；无映射的分类不在表内 */
export function listMappings(sourceId: number): Map<string, string> {
  const rows = db
    .prepare('SELECT type_id, target FROM category_mappings WHERE source_id = ?')
    .all(sourceId) as { type_id: string; target: string }[]
  const map = new Map<string, string>()
  for (const r of rows) map.set(r.type_id, r.target)
  return map
}

/** 整体替换某源的映射配置（事务）；未列出的上游分类回到默认（按原名入库） */
export function saveMappings(sourceId: number, items: CategoryMapping[]): void {
  withTx(() => {
    db.prepare('DELETE FROM category_mappings WHERE source_id = ?').run(sourceId)
    const stmt = db.prepare('INSERT INTO category_mappings (source_id, type_id, target) VALUES (?, ?, ?)')
    for (const it of items) {
      if (!it.typeId) continue
      stmt.run(sourceId, it.typeId, (it.target || '').trim())
    }
  })
}

// ---------- 键值设置 ----------

export function getSetting(key: string): string {
  const r = db.prepare('SELECT value FROM settings WHERE key = ?').get(key) as { value: string } | undefined
  return r?.value ?? ''
}

export function setSetting(key: string, value: string): void {
  db
    .prepare('INSERT INTO settings (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value')
    .run(key, value)
}

// ---------- 影片 / 线路 / 选集 ----------

export interface VideoInput {
  sourceId: number
  vodId: string
  typeId: string
  name: string
  pic: string
  remarks: string
  time: string
  timeAdd: number
  pubdate: string
  area: string
  lang: string
  score: string
  actors: string
  intro: string
  lines: Line[]
}

function replaceLines(videoId: number, lines: Line[]): void {
  const oldLines = db.prepare('SELECT id FROM lines WHERE video_id = ?').all(videoId) as unknown as LineRow[]
  for (const l of oldLines) {
    db.prepare('DELETE FROM episodes WHERE line_id = ?').run(l.id)
  }
  db.prepare('DELETE FROM lines WHERE video_id = ?').run(videoId)

  lines.forEach((line, sort) => {
    const lr = db.prepare('INSERT INTO lines (video_id, name, sort) VALUES (?, ?, ?)').run(
      videoId,
      line.name,
      sort
    )
    const lineId = Number(lr.lastInsertRowid)
    line.episodes.forEach((ep, epSort) => {
      db.prepare('INSERT INTO episodes (line_id, name, url, sort) VALUES (?, ?, ?, ?)').run(
        lineId,
        ep.name,
        ep.url,
        epSort
      )
    })
  })
}

function syncFts(videoId: number, name: string, actors: string, intro: string): void {
  db.prepare('DELETE FROM videos_fts WHERE video_id = ?').run(videoId)
  db.prepare('INSERT INTO videos_fts (video_id, name, actors, intro) VALUES (?, ?, ?, ?)').run(
    videoId,
    name,
    actors,
    intro
  )
}

/** 返回 true 表示新增，false 表示更新 */
export function upsertVideo(input: VideoInput): boolean {
  const now = Date.now()
  const norm = normalize(input.name)
  const year = input.pubdate ? input.pubdate.slice(0, 4) : ''

  return withTx(() => {
    const existing = db
      .prepare('SELECT * FROM videos WHERE source_id = ? AND vod_id = ?')
      .get(input.sourceId, input.vodId) as unknown as VideoRow | undefined

    if (existing) {
      db.prepare(
        `UPDATE videos SET type_id = ?, name = ?, norm_name = ?, pic = ?, remarks = ?,
           year = ?, area = ?, lang = ?, score = ?, actors = ?, intro = ?, vod_time = ?, vod_time_add = ?,
           last_seen_at = ?, updated_at = ?
         WHERE id = ?`
      ).run(
        input.typeId, input.name, norm, input.pic, input.remarks,
        year, input.area, input.lang, input.score, input.actors, input.intro,
        input.time, input.timeAdd, now, now, existing.id
      )
      replaceLines(existing.id, input.lines)
      syncFts(existing.id, input.name, input.actors, input.intro)
      return false
    }

    const r = db
      .prepare(
        `INSERT INTO videos (source_id, vod_id, type_id, name, norm_name, pic, remarks,
           year, area, lang, score, actors, intro, vod_time, vod_time_add, last_seen_at, first_seen_at, updated_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
      )
      .run(
        input.sourceId, input.vodId, input.typeId, input.name, norm, input.pic, input.remarks,
        year, input.area, input.lang, input.score, input.actors, input.intro,
        input.time, input.timeAdd, now, now, now
      )
    const videoId = Number(r.lastInsertRowid)
    replaceLines(videoId, input.lines)
    syncFts(videoId, input.name, input.actors, input.intro)
    return true
  })
}

export interface VideoQuery {
  wd?: string
  sourceId?: number
  typeId?: string
  area?: string
  year?: string
  scoreMin?: number
  sort?: string
  page: number
  size: number
}

export interface VideoList {
  items: VideoRow[]
  total: number
  page: number
  size: number
}

export function listVideos(q: VideoQuery): VideoList {
  const where: string[] = []
  const params: (string | number)[] = []

  if (q.sourceId) {
    where.push('v.source_id = ?')
    params.push(q.sourceId)
  }
  if (q.typeId) {
    where.push('v.type_id = ?')
    params.push(q.typeId)
  }
  if (q.area) {
    where.push('TRIM(v.area) = ?')
    params.push(q.area)
  }
  if (q.year) {
    where.push('TRIM(v.year) = ?')
    params.push(q.year)
  }
  if (typeof q.scoreMin === 'number' && Number.isFinite(q.scoreMin)) {
    where.push('CAST(v.score AS REAL) >= ?')
    params.push(q.scoreMin)
  }
  if (q.wd && q.wd.trim()) {
    const kw = `%${q.wd.trim()}%`
    where.push('(v.name LIKE ? OR v.norm_name LIKE ? OR v.actors LIKE ? OR v.intro LIKE ?)')
    params.push(kw, kw, kw, kw)
  }

  const whereSql = where.length ? `WHERE ${where.join(' AND ')}` : ''

  let orderBy = 'v.updated_at DESC, v.id DESC'
  if (q.sort === 'score') orderBy = 'CAST(v.score AS REAL) DESC, v.id DESC'
  else if (q.sort === 'year') orderBy = 'v.year DESC, v.id DESC'

  // 跨源同名聚合：同一归一化名取组内最小 id 的一条为主条目
  const group = `(SELECT norm_name, MIN(id) AS mid
                  FROM videos v ${whereSql} GROUP BY norm_name)`
  const total = (db.prepare(`SELECT COUNT(*) AS c FROM ${group}`).get(...params) as { c: number }).c

  const offset = (q.page - 1) * q.size
  const items = db
    .prepare(
      `SELECT v.* FROM videos v
       JOIN ${group} g ON v.norm_name = g.norm_name AND v.id = g.mid
       ${whereSql}
       ORDER BY ${orderBy} LIMIT ? OFFSET ?`
    )
    .all(...params, ...params, q.size, offset) as unknown as VideoRow[]

  return { items, total, page: q.page, size: q.size }
}

/** 可选筛选维度：库内出现过的地区与年份 */
export function listFilters(): { areas: string[]; years: string[] } {
  const areas = db
    .prepare("SELECT DISTINCT TRIM(area) AS area FROM videos WHERE TRIM(area) != '' ORDER BY area ASC")
    .all() as { area: string }[]
  const years = db
    .prepare("SELECT DISTINCT TRIM(year) AS year FROM videos WHERE TRIM(year) != '' ORDER BY year DESC")
    .all() as { year: string }[]
  return { areas: areas.map((a) => a.area), years: years.map((y) => y.year) }
}

export interface DetailLine {
  name: string
  episodes: EpisodeRow[]
}

export interface VideoDetail {
  video: VideoRow
  lines: DetailLine[]
}

export function getVideoDetail(id: number): VideoDetail | undefined {
  const video = db.prepare('SELECT * FROM videos WHERE id = ?').get(id) as unknown as VideoRow | undefined
  if (!video) return undefined

  const lines = db.prepare('SELECT * FROM lines WHERE video_id = ? ORDER BY sort ASC').all(id) as unknown as LineRow[]

  // 批量取全部选集，按线路分组，避免每条线路一次全表查询（N+1）
  const episodesByLine = new Map<number, EpisodeRow[]>()
  if (lines.length) {
    const placeholders = lines.map(() => '?').join(',')
    const allEps = db
      .prepare(`SELECT * FROM episodes WHERE line_id IN (${placeholders}) ORDER BY sort ASC`)
      .all(...lines.map((l) => l.id)) as unknown as EpisodeRow[]
    for (const ep of allEps) {
      const arr = episodesByLine.get(ep.line_id) ?? []
      arr.push(ep)
      episodesByLine.set(ep.line_id, arr)
    }
  }

  const detailLines: DetailLine[] = lines.map((line) => ({
    name: line.name,
    episodes: episodesByLine.get(line.id) ?? []
  }))

  return { video, lines: detailLines }
}

// ---------- 采集治理 ----------

/** 标记本次采集见到的影片最近出现时间（增量采集只更新时间，不删历史片） */
export function touchSeen(sourceId: number, vodIds: string[]): void {
  if (!vodIds.length) return
  const stmt = db.prepare('UPDATE videos SET last_seen_at = ? WHERE source_id = ? AND vod_id = ?')
  const now = Date.now()
  withTx(() => {
    for (const v of vodIds) stmt.run(now, sourceId, v)
  })
}

/** 全量采集后清理：删除该源本次未出现的影片（连带线路/选集与 FTS），返回删除条数 */
export function pruneUnseen(sourceId: number, seenVodIds: Set<string>): number {
  const rows = db
    .prepare('SELECT id, vod_id FROM videos WHERE source_id = ?')
    .all(sourceId) as { id: number; vod_id: string }[]
  const stale = rows.filter((r) => !seenVodIds.has(r.vod_id)).map((r) => r.id)
  if (!stale.length) return 0
  withTx(() => {
    const delFts = db.prepare('DELETE FROM videos_fts WHERE video_id = ?')
    const del = db.prepare('DELETE FROM videos WHERE id = ?')
    for (const id of stale) {
      delFts.run(id)
      del.run(id)
    }
  })
  return stale.length
}

/** 全量采集后清理：删除该源本次未返回的旧分类，返回删除条数 */
export function pruneCategories(sourceId: number, seenTypeIds: Set<string>): number {
  const rows = db
    .prepare('SELECT id, type_id FROM categories WHERE source_id = ?')
    .all(sourceId) as { id: number; type_id: string }[]
  const stale = rows.filter((r) => !seenTypeIds.has(r.type_id)).map((r) => r.id)
  if (!stale.length) return 0
  const del = db.prepare('DELETE FROM categories WHERE id = ?')
  withTx(() => {
    for (const id of stale) del.run(id)
  })
  return stale.length
}

function fileSize(p: string): number {
  try {
    return existsSync(p) ? statSync(p).size : 0
  } catch {
    return 0
  }
}

export function stats(): { sources: number; videos: number; episodes: number; dbSizeBytes: number } {
  const sources = (db.prepare('SELECT COUNT(*) AS c FROM sources').get() as { c: number }).c
  const videos = (db.prepare('SELECT COUNT(*) AS c FROM videos').get() as { c: number }).c
  const episodes = (db.prepare('SELECT COUNT(*) AS c FROM episodes').get() as { c: number }).c
  const dbSizeBytes = fileSize(DB_PATH) + fileSize(`${DB_PATH}-wal`) + fileSize(`${DB_PATH}-shm`)
  return { sources, videos, episodes, dbSizeBytes }
}

/** 清空本地采集库（源 / 分类 / 影片 / 选集 / FTS），单事务后收缩 WAL；不可恢复 */
export function resetLibrary(): void {
  withTx(() => {
    db.exec('DELETE FROM videos_fts')
    db.exec('DELETE FROM episodes')
    db.exec('DELETE FROM lines')
    db.exec('DELETE FROM videos')
    db.exec('DELETE FROM categories')
    db.exec('DELETE FROM category_mappings')
    db.exec('DELETE FROM sources')
  })
  checkpoint('TRUNCATE')
}
