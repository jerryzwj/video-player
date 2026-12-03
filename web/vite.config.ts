import vue from '@vitejs/plugin-vue'
import { defineConfig, type Plugin } from 'vite'
import { readFileSync, writeFileSync } from 'node:fs'
import { URL } from 'node:url'

/**
 * 本地开发动态反代：浏览器直连采集源会被 CORS 拦截，统一走同源 `/proxy`。
 * 查询参数 `src` 是源接口地址，其余参数原样拼到上游；生产部署换成同逻辑的 Cloudflare Worker。
 */
const DEV_TIMEOUT_MS = 12_000
const DEV_MAX_RETRY = 2

function sleep(ms: number) {
  return new Promise((r) => setTimeout(r, ms))
}

async function devUpstreamFetch(target: string): Promise<Response> {
  const origin = new URL(target).origin
  let lastErr: unknown
  for (let attempt = 0; attempt <= DEV_MAX_RETRY; attempt++) {
    const ctrl = new AbortController()
    const timer = setTimeout(() => ctrl.abort(), DEV_TIMEOUT_MS)
    try {
      const resp = await fetch(target, {
        redirect: 'follow',
        headers: {
          'User-Agent':
            'Mozilla/5.0 (Linux; Android 9; BRAVIA 4K GB) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36',
          Referer: origin + '/'
        },
        signal: ctrl.signal
      })
      const retryable = resp.status >= 500 || resp.status === 429
      if (retryable && attempt < DEV_MAX_RETRY) {
        lastErr = new Error(`HTTP ${resp.status}`)
        await sleep(300 * (attempt + 1))
        continue
      }
      return resp
    } catch (e) {
      lastErr = e
      if (attempt < DEV_MAX_RETRY) {
        await sleep(300 * (attempt + 1))
        continue
      }
      throw e
    } finally {
      clearTimeout(timer)
    }
  }
  throw lastErr
}

function devProxy(): Plugin {
  return {
    name: 'vod-dev-proxy',
    configureServer(server) {
      server.middlewares.use('/proxy', async (req, res) => {
        try {
          const u = new URL(req.url ?? '/', 'http://localhost')
          const src = u.searchParams.get('src')
          if (!src) {
            res.statusCode = 400
            res.end('missing src')
            return
          }
          const rest = new URLSearchParams(u.searchParams)
          rest.delete('src')
          const sep = src.includes('?') ? '&' : '?'
          const target = src + sep + rest.toString()
          const upstream = await devUpstreamFetch(target)
          res.setHeader('Access-Control-Allow-Origin', '*')
          res.statusCode = upstream.status
          const ct = upstream.headers.get('content-type')
          if (ct) res.setHeader('Content-Type', ct)
          const buf = Buffer.from(await upstream.arrayBuffer())
          res.end(buf)
        } catch (e) {
          res.statusCode = 502
          res.setHeader('Content-Type', 'application/json; charset=utf-8')
          res.end(JSON.stringify({ code: 502, msg: e instanceof Error ? e.message : String(e) }))
        }
      })
    }
  }
}

/** 构建结束后把生产反代 Worker 写入产物根，作为 Pages 高级模式 `_worker.js` */
function emitPagesWorker(): Plugin {
  return {
    name: 'emit-pages-worker',
    closeBundle() {
      const src = new URL('./worker/worker.js', import.meta.url)
      const dest = new URL('./dist/_worker.js', import.meta.url)
      writeFileSync(dest, readFileSync(src))
    }
  }
}

export default defineConfig({
  plugins: [vue(), devProxy(), emitPagesWorker()],
  server: {
    port: 28317,
    host: true
  }
})
