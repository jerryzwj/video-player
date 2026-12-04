import express, { type Request, type Response, type NextFunction } from 'express'
import * as repo from './repo.js'
import { collectSource, fetchRemoteCats } from './collector.js'
import { parseSourceList } from './parse.js'
import * as downloader from './downloader.js'
import { DEFAULT_MAX_PAGES, PAGE_SIZE, COVER_DIR, COVER_PORT, DATA_DIR } from './config.js'
import { createHash } from 'node:crypto'
import {
  existsSync,
  readFileSync,
  writeFileSync,
  readdirSync,
  statSync,
  rmSync
} from 'node:fs'
import { join } from 'node:path'

type Handler = (req: Request, res: Response, next: NextFunction) => Promise<void> | void

/** 捕获 async 路由异常，统一交给错误中间件 */
function wrap(fn: Handler) {
  return (req: Request, res: Response, next: NextFunction) => {
    Promise.resolve(fn(req, res, next)).catch(next)
  }
}

/** 正在后台采集的源 ID 集合；同一源不重复触发 */
const runningSources = new Set<number>()

/** 把清单内的相对/绝对引用解析为上游绝对地址 */
function resolveAbs(base: string, ref: string): string {
  if (/^https?:\/\//i.test(ref)) return ref
  try {
    return new URL(ref, base).toString()
  } catch {
    return ref
  }
}

/** 上游绝对地址改写为本机同源代理地址，绕开 CORS 与防盗链 */
function toProxy(abs: string): string {
  return '/proxy?src=' + encodeURIComponent(abs)
}

/** 重写 m3u8 清单：分片 / 子清单 / 密钥地址一律走本机代理；注释行原样保留 */
function rewritePlaylist(body: string, base: string): string {
  return body
    .split(/\r?\n/)
    .map((raw) => {
      const line = raw.trim()
      if (!line) return raw
      if (line.startsWith('#EXT-X-KEY')) {
        return line.replace(/URI="([^"]+)"/, (_m: string, uri: string) => {
          return `URI="${toProxy(resolveAbs(base, uri))}"`
        })
      }
      if (line.startsWith('#')) return raw
      return toProxy(resolveAbs(base, line))
    })
    .join('\n')
}

/**
 * 封面独立服务：监听在 COVER_PORT，与主 API 分属不同 origin。
 * 封面回源/缓存走自己的连接池，不挤占主端口上的列表/详情/播放 API 连接。
 */
export function registerCoverRoutes(coverApp: express.Express): void {
  const MAX_COVER_BYTES = 2 * 1024 * 1024
  // 未命中上游的封面最多并发回源。压到 2：一屏只让两张同时占上游，其余在后端排队。
  const COVER_MAX_INFLIGHT = 2
  const coverKey = (src: string) => createHash('sha256').update(src).digest('hex')

  // 同图并发去重：同一 src 同时只回源一次，多个请求共享同一结果
  const coverInflight = new Map<string, Promise<{ ct: string; buf: Buffer; ok: boolean }>>()
  let coverRunning = 0
  const coverWaiters: Array<() => void> = []

  function acquireCoverSlot(): Promise<void> {
    if (coverRunning < COVER_MAX_INFLIGHT) {
      coverRunning++
      return Promise.resolve()
    }
    return new Promise((resolve) => coverWaiters.push(resolve))
  }

  function releaseCoverSlot() {
    const next = coverWaiters.shift()
    if (next) next()
    else coverRunning--
  }

  // 回源：超时/网络错误一律在内部收口为 ok=false，不向外抛 AbortError，避免未处理拒绝拖垮进程
  async function fetchCoverUpstream(src: string): Promise<{ ct: string; buf: Buffer; ok: boolean }> {
    const origin = new URL(src).origin
    const ctrl = new AbortController()
    const timer = setTimeout(() => ctrl.abort(), 6_000)
    try {
      const upstream = await fetch(src, {
        redirect: 'follow',
        headers: { Referer: origin, 'User-Agent': 'Mozilla/5.0' },
        signal: ctrl.signal
      })
      if (!upstream.ok || !upstream.body) return { ct: 'image/jpeg', buf: Buffer.alloc(0), ok: false }
      const ct = upstream.headers.get('content-type') || 'image/jpeg'
      const buf = Buffer.from(await upstream.arrayBuffer())
      return { ct, buf, ok: buf.length > 0 }
    } catch {
      return { ct: 'image/jpeg', buf: Buffer.alloc(0), ok: false }
    } finally {
      clearTimeout(timer)
    }
  }

  coverApp.get(
    '/cover',
    wrap(async (req, res) => {
      const src = String(req.query.src || '')
      if (!/^https?:\/\//i.test(src)) {
        res.status(400).json({ error: 'invalid src' })
        return
      }
      const key = coverKey(src)
      const file = join(COVER_DIR, key)
      const meta = `${file}.ct`

      // 命中本地缓存：直回缓存文件，不占用回源并发闸
      if (existsSync(file)) {
        const ct = existsSync(meta) ? readFileSync(meta, 'utf8') : 'image/jpeg'
        res.setHeader('content-type', ct)
        res.setHeader('Cache-Control', 'private, max-age=86400')
        res.sendFile(file)
        return
      }

      let task = coverInflight.get(src)
      if (!task) {
        task = (async () => {
          await acquireCoverSlot()
          try {
            return await fetchCoverUpstream(src)
          } finally {
            releaseCoverSlot()
          }
        })()
        coverInflight.set(src, task)
        task.catch(() => {})
        task.finally(() => coverInflight.delete(src))
      }

      const { ct, buf, ok } = await task
      if (ok && buf.length && buf.length <= MAX_COVER_BYTES && !existsSync(file)) {
        writeFileSync(file, buf)
        writeFileSync(meta, ct)
      }
      if (!ok) {
        res.status(502).json({ error: '封面拉取失败' })
        return
      }
      res.setHeader('content-type', ct)
      res.setHeader('Cache-Control', 'private, max-age=86400')
      res.send(buf)
    })
  )
}

export function registerRoutes(app: express.Express): void {
  // 媒体反代：同源转发 m3u8/ts/mp4 等直链，绕开采集站 CORS 与防盗链
  app.get(
    '/proxy',
    wrap(async (req, res) => {
      const src = String(req.query.src || '')
      if (!/^https?:\/\//i.test(src)) {
        res.status(400).json({ error: 'invalid src' })
        return
      }
      const origin = new URL(src).origin

      // 上游请求加超时，避免挂起占用连接
      const ctrl = new AbortController()
      const timer = setTimeout(() => ctrl.abort(), 15_000)
      let upstream: Awaited<ReturnType<typeof fetch>>
      try {
        upstream = await fetch(src, {
          redirect: 'follow',
          headers: { Referer: origin, 'User-Agent': 'Mozilla/5.0' },
          signal: ctrl.signal
        })
      } catch {
        clearTimeout(timer)
        res.status(502).json({ error: '上游请求失败或超时' })
        return
      }
      clearTimeout(timer)

      const ct = upstream.headers.get('content-type') || ''
      const isM3u8 = /mpegurl|m3u8/i.test(ct) || /\.m3u8(\?|#|$)/i.test(src)
      const isMedia =
        /\.(ts|m2t|m2ts|mp4|m4v|mov|mkv|flv|f4v)(\?|#|$)/i.test(src) ||
        /mp2t|mp4|matroska|x-matroska/i.test(ct)

      res.status(upstream.status)
      if (ct) res.setHeader('content-type', ct)

      if (isM3u8) {
        // 播放列表：重写分片/子清单/密钥地址为本机代理，清单可变，不缓存
        res.setHeader('Cache-Control', 'no-cache')
        const text = await upstream.text()
        res.setHeader('content-type', 'application/vnd.apple.mpegurl')
        res.send(rewritePlaylist(text, src))
        return
      }

      // 媒体分片：URL 含日期/哈希、内容不可变，允许 CF 边缘缓存，避免每片重复回源
      if (isMedia) res.setHeader('Cache-Control', 'public, max-age=3600')
      else res.setHeader('Cache-Control', 'no-store')

      const body = upstream.body
      if (!body) {
        res.end()
        return
      }
      const reader = body.getReader()
      for (;;) {
        const { done, value } = await reader.read()
        if (done) break
        res.write(Buffer.from(value))
      }
      res.end()
    })
  )

  // 封面服务已拆分到 registerCoverRoutes（独立端口，见文件末尾）

  app.get('/api/cover-cache', (_req, res) => {
    let count = 0
    let bytes = 0
    for (const name of readdirSync(COVER_DIR)) {
      if (name.endsWith('.ct')) continue
      const p = join(COVER_DIR, name)
      try {
        const st = statSync(p)
        if (st.isFile()) {
          count++
          bytes += st.size
        }
      } catch {
        /* 跳过损坏条目 */
      }
    }
    res.json({ count, bytes })
  })

  app.post(
    '/api/cover-cache/clear',
    wrap((_req, res) => {
      for (const name of readdirSync(COVER_DIR)) {
        rmSync(join(COVER_DIR, name), { force: true })
      }
      res.json({ ok: true })
    })
  )

  app.get('/api/health', (_req, res) => {
    res.json({ ok: true, coverPort: COVER_PORT, stats: repo.stats() })
  })

  app.get('/api/data-dir', (_req, res) => {
    res.json({ dir: DATA_DIR })
  })

  app.post(
    '/api/reset-db',
    wrap((_req, res) => {
      repo.resetLibrary()
      res.json({ ok: true, stats: repo.stats() })
    })
  )

  app.get('/api/sources', (_req, res) => {
    res.json({ items: repo.listSourcesWithStats() })
  })

  app.post(
    '/api/sources',
    wrap((req, res) => {
      const { name, url } = (req.body ?? {}) as { name?: string; url?: string }
      if (!url || !url.trim()) {
        res.status(400).json({ error: 'url 不能为空' })
        return
      }
      const source = repo.upsertSource((name || url).trim(), url.trim())
      res.json({ item: source })
    })
  )

  app.delete(
    '/api/sources/:id',
    wrap((req, res) => {
      const id = Number(req.params.id)
      if (!Number.isFinite(id)) {
        res.status(400).json({ error: 'id 无效' })
        return
      }
      repo.deleteSource(id)
      res.json({ ok: true })
    })
  )

  app.post(
    '/api/sources/:id/clear-data',
    wrap((req, res) => {
      const id = Number(req.params.id)
      if (!Number.isFinite(id)) {
        res.status(400).json({ error: 'id 无效' })
        return
      }
      if (!repo.getSource(id)) {
        res.status(404).json({ error: '源不存在' })
        return
      }
      repo.clearSourceData(id)
      res.json({ ok: true, stats: repo.stats() })
    })
  )

  // 分类归并映射：拉取线上分类（失败退回库内分类），合并已有映射
  app.get(
    '/api/sources/:id/mappings',
    wrap(async (req, res) => {
      const id = Number(req.params.id)
      if (!Number.isFinite(id)) {
        res.status(400).json({ error: 'id 无效' })
        return
      }
      const source = repo.getSource(id)
      if (!source) {
        res.status(404).json({ error: '源不存在' })
        return
      }
      const mappings = repo.listMappings(id)
      const byId = new Map<string, { typeId: string; name: string; target: string }>()
      try {
        const remote = await fetchRemoteCats(source.url)
        for (const c of remote) {
          byId.set(c.id, { typeId: c.id, name: c.name, target: mappings.get(c.id) ?? '' })
        }
      } catch {
        // 线上拉取失败：用库内已有分类兜底
      }
      for (const c of repo.listCategories(id)) {
        if (!byId.has(c.type_id)) {
          byId.set(c.type_id, { typeId: c.type_id, name: c.name, target: mappings.get(c.type_id) ?? '' })
        }
      }
      // 已保存但分类名未知的映射也要回显，避免重开弹窗丢失
      for (const [tid, target] of mappings) {
        if (!byId.has(tid)) byId.set(tid, { typeId: tid, name: tid, target })
      }
      res.json({ items: [...byId.values()] })
    })
  )

  app.put(
    '/api/sources/:id/mappings',
    wrap((req, res) => {
      const id = Number(req.params.id)
      if (!Number.isFinite(id)) {
        res.status(400).json({ error: 'id 无效' })
        return
      }
      if (!repo.getSource(id)) {
        res.status(404).json({ error: '源不存在' })
        return
      }
      const list = (Array.isArray(req.body?.mappings) ? req.body.mappings : []) as {
        typeId?: string
        target?: string
      }[]
      const items = list
        .map((m) => ({ typeId: String(m.typeId || '').trim(), target: String(m.target || '').trim() }))
        .filter((m) => m.typeId)
      repo.saveMappings(id, items)
      res.json({ ok: true })
    })
  )

  app.put(
    '/api/sources/:id',
    wrap((req, res) => {
      const id = Number(req.params.id)
      if (!Number.isFinite(id)) {
        res.status(400).json({ error: 'id 无效' })
        return
      }
      const { name, url } = (req.body ?? {}) as { name?: string; url?: string }
      if (!url || !url.trim()) {
        res.status(400).json({ error: 'url 不能为空' })
        return
      }
      const r = repo.updateSource(id, (name || url).trim(), url.trim())
      if (r.error) {
        res.status(400).json({ error: r.error })
        return
      }
      res.json({ item: r.item })
    })
  )

  app.post(
    '/api/sources/import',
    wrap(async (req, res) => {
      const body = (req.body ?? {}) as { items?: unknown; remoteUrl?: string }
      let items: { name: string; url: string }[] = []

      if (Array.isArray(body.items)) {
        items = parseSourceList(JSON.stringify(body.items))
      } else if (body.remoteUrl) {
        const u = String(body.remoteUrl).trim()
        if (!/^https?:\/\//i.test(u)) {
          res.status(400).json({ error: '远程地址无效' })
          return
        }
        const ctrl = new AbortController()
        const timer = setTimeout(() => ctrl.abort(), 10000)
        try {
          const up = new URL(u)
          const resp = await fetch(u, {
            redirect: 'follow',
            signal: ctrl.signal,
            headers: { Referer: up.origin, 'User-Agent': 'Mozilla/5.0' }
          })
          const text = await resp.text()
          items = parseSourceList(text)
        } catch {
          res.status(502).json({ error: '远程清单拉取失败' })
          return
        } finally {
          clearTimeout(timer)
        }
      }

      if (!items.length) {
        res.status(400).json({ error: '未解析出可用源' })
        return
      }
      const result = repo.importSources(items)
      res.json({ result, total: items.length })
    })
  )

  app.post(
    '/api/collect',
    wrap(async (req, res) => {
      const { sourceId, maxPages, days } = (req.body ?? {}) as {
        sourceId?: number
        maxPages?: number
        days?: number
      }
      const source = repo.getSource(Number(sourceId))
      if (!source) {
        res.status(404).json({ error: '源不存在' })
        return
      }
      const limit = Number.isFinite(Number(maxPages)) ? Number(maxPages) : DEFAULT_MAX_PAGES
      const dayRange = Number.isFinite(Number(days)) ? Number(days) : 0
      const sid = source.id

      if (runningSources.has(sid)) {
        res.status(409).json({ error: '该源正在采集中，请稍候' })
        return
      }

      // 后台异步采集：立即返回，前端轮询源状态即可看到「采集中 → 成功/失败」
      runningSources.add(sid)
      repo.markSourceSync(sid, 'running', '采集中…')
      res.json({ status: 'running', sourceId: sid })

      void collectSource(source, { maxPages: limit, days: dayRange })
        .then(() => {
          repo.checkpoint('TRUNCATE')
        })
        .catch((e: unknown) => {
          repo.markSourceSync(sid, 'error', e instanceof Error ? e.message : String(e))
        })
        .finally(() => {
          runningSources.delete(sid)
        })
    })
  )

  app.get('/api/categories', (req, res) => {
    const sourceId = req.query.sourceId ? Number(req.query.sourceId) : undefined
    res.json({ items: repo.listCategories(sourceId) })
  })

  app.get('/api/filters', (_req, res) => {
    res.json(repo.listFilters())
  })

  app.get('/api/videos', (req, res) => {
    const page = Math.max(1, Number(req.query.page) || 1)
    const size = Math.max(1, Number(req.query.size) || PAGE_SIZE)
    const sourceId = req.query.sourceId ? Number(req.query.sourceId) : undefined
    const typeId = req.query.typeId ? String(req.query.typeId) : undefined
    const area = req.query.area ? String(req.query.area) : undefined
    const year = req.query.year ? String(req.query.year) : undefined
    const scoreRaw = req.query.score ? Number(req.query.score) : NaN
    const scoreMin = Number.isFinite(scoreRaw) ? scoreRaw : undefined
    const sort = req.query.sort ? String(req.query.sort) : undefined
    const wd = req.query.wd ? String(req.query.wd) : undefined
    res.json(repo.listVideos({ wd, sourceId, typeId, area, year, scoreMin, sort, page, size }))
  })

  app.get(
    '/api/videos/:id',
    wrap((req, res) => {
      const detail = repo.getVideoDetail(Number(req.params.id))
      if (!detail) {
        res.status(404).json({ error: '影片不存在' })
        return
      }
      res.json({ item: detail })
    })
  )

  // ---------- 下载队列（后端直接落盘） ----------
  app.get('/api/downloads/dir', (_req, res) => {
    res.json({ dir: downloader.getDownloadDir() })
  })

  app.put(
    '/api/downloads/dir',
    wrap((req, res) => {
      const dir = String(req.body?.dir || '')
      if (!downloader.setDownloadDir(dir)) {
        res.status(400).json({ error: '目录无效，请选择本机绝对路径文件夹' })
        return
      }
      res.json({ dir: downloader.getDownloadDir() })
    })
  )

  app.get('/api/downloads', (_req, res) => {
    res.json({ items: downloader.listTasks() })
  })

  app.post(
    '/api/downloads',
    wrap((req, res) => {
      const items = (req.body?.items ?? []) as downloader.DownloadItem[]
      if (!Array.isArray(items) || !items.length) {
        res.status(400).json({ error: '下载条目为空' })
        return
      }
      const added = downloader.enqueue(items)
      res.json({ added, items: downloader.listTasks() })
    })
  )

  app.post(
    '/api/downloads/:id/:action',
    wrap((req, res) => {
      const id = String(req.params.id)
      const action = String(req.params.action)
      let ok = false
      if (action === 'pause') ok = downloader.pauseTask(id)
      else if (action === 'resume') ok = downloader.resumeTask(id)
      else if (action === 'cancel') ok = downloader.cancelTask(id)
      else {
        res.status(400).json({ error: '未知操作' })
        return
      }
      if (!ok) {
        res.status(404).json({ error: '任务不存在或当前状态不可操作' })
        return
      }
      res.json({ items: downloader.listTasks() })
    })
  )

  app.post('/api/downloads/clear-finished', (_req, res) => {
    downloader.clearFinished()
    res.json({ items: downloader.listTasks() })
  })
}
