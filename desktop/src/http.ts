import express, { type Request, type Response, type NextFunction } from 'express'
import * as repo from './repo.js'
import { collectSource } from './collector.js'
import { DEFAULT_MAX_PAGES, PAGE_SIZE } from './config.js'

type Handler = (req: Request, res: Response, next: NextFunction) => Promise<void> | void

/** 捕获 async 路由异常，统一交给错误中间件 */
function wrap(fn: Handler) {
  return (req: Request, res: Response, next: NextFunction) => {
    Promise.resolve(fn(req, res, next)).catch(next)
  }
}

/** 把 m3u8 内的相对/绝对地址解析为上游绝对地址，再包一层同源代理，避免相对路径按页面 origin 解析导致 404 */
function proxyHref(href: string, base: string): string {
  const abs = new URL(href, base).href
  return '/proxy?src=' + encodeURIComponent(abs)
}

function rewriteM3u8(text: string, base: string): string {
  return text
    .split(/\r?\n/)
    .map((line) => {
      const t = line.trim()
      if (!t) return line
      // 标签行：改写其中的 URI="..."（加密密钥、音轨、关键帧索引等）
      if (t.startsWith('#')) {
        return line.replace(/URI="([^"]+)"/g, (_m, href: string) => `URI="${proxyHref(href, base)}"`)
      }
      // 媒体/子流地址行
      return proxyHref(t, base)
    })
    .join('\n')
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
      const upstream = await fetch(src, {
        redirect: 'follow',
        headers: { Referer: origin, 'User-Agent': 'Mozilla/5.0' }
      })
      res.status(upstream.status)
      const ct = upstream.headers.get('content-type')
      if (ct) res.setHeader('content-type', ct)

      const isM3u8 = /mpegurl|m3u8/i.test(ct || '') || /\.m3u8(\?|#|$)/i.test(src)
      if (isM3u8) {
        // 播放列表：读取文本、改写内部地址后返回，保证子流/分片都走同源代理
        const text = await upstream.text()
        res.setHeader('content-type', 'application/vnd.apple.mpegurl')
        res.send(rewriteM3u8(text, src))
        return
      }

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

  app.get('/api/health', (_req, res) => {
    res.json({ ok: true, stats: repo.stats() })
  })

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
      const result = await collectSource(source, { maxPages: limit, days: dayRange })
      repo.checkpoint('TRUNCATE')
      res.json({ result, stats: repo.stats() })
    })
  )

  app.get('/api/categories', (req, res) => {
    const sourceId = req.query.sourceId ? Number(req.query.sourceId) : undefined
    res.json({ items: repo.listCategories(sourceId) })
  })

  app.get('/api/videos', (req, res) => {
    const page = Math.max(1, Number(req.query.page) || 1)
    const size = Math.max(1, Number(req.query.size) || PAGE_SIZE)
    const sourceId = req.query.sourceId ? Number(req.query.sourceId) : undefined
    const typeId = req.query.typeId ? String(req.query.typeId) : undefined
    const wd = req.query.wd ? String(req.query.wd) : undefined
    res.json(repo.listVideos({ wd, sourceId, typeId, page, size }))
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
}
