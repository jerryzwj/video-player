/**
 * 生产反代：与本地 Vite 中间件同一套逻辑。
 * 浏览器直连采集源会被 CORS 拦截，前端一律走同源 `/proxy?src=<接口地址>&ac=...`。
 * 部署到 Cloudflare Pages 时作为 Functions 目录（functions/proxy.js）或独立 Worker 均可。
 */

const UA =
  'Mozilla/5.0 (Linux; Android 9; BRAVIA 4K GB) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36'

const TIMEOUT_MS = 12_000
const MAX_RETRY = 2

function sleep(ms) {
  return new Promise((r) => setTimeout(r, ms))
}

/** 回源 fetch：超时中断；网络错误 / 超时 / 5xx / 429 按退避重试，4xx 直接返回 */
async function upstreamFetch(target) {
  const origin = new URL(target).origin
  let lastErr
  for (let attempt = 0; attempt <= MAX_RETRY; attempt++) {
    const ctrl = new AbortController()
    const timer = setTimeout(() => ctrl.abort(), TIMEOUT_MS)
    try {
      const resp = await fetch(target, {
        redirect: 'follow',
        headers: { 'User-Agent': UA, Referer: origin + '/' },
        signal: ctrl.signal
      })
      const retryable = resp.status >= 500 || resp.status === 429
      if (retryable && attempt < MAX_RETRY) {
        lastErr = new Error(`HTTP ${resp.status}`)
        await sleep(300 * (attempt + 1))
        continue
      }
      return resp
    } catch (e) {
      lastErr = e
      if (attempt < MAX_RETRY) {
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

export default {
  async fetch(request, env) {
    const url = new URL(request.url)

    if (url.pathname === '/proxy' || url.pathname === '/proxy/') {
      const src = url.searchParams.get('src')
      if (!src) return new Response('missing src', { status: 400 })

      const rest = new URLSearchParams(url.searchParams)
      rest.delete('src')
      const sep = src.includes('?') ? '&' : '?'
      const target = src + sep + rest.toString()

      try {
        const upstream = await upstreamFetch(target)
        const ct = upstream.headers.get('content-type') || ''
        const isM3u8 = /mpegurl|m3u8/i.test(ct) || /\.m3u8(\?|#|$)/i.test(target)
        const isMedia =
          /\.(ts|m2t|m2ts|mp4|m4v|mov|mkv|flv|f4v)(\?|#|$)/i.test(target) ||
          /mp2t|mp4|matroska|x-matroska/i.test(ct)

        const cacheControl = isM3u8
          ? 'no-cache'
          : isMedia
            ? 'public, max-age=3600'
            : 'no-store'

        // 流式透传上游响应，不在 Worker 内整包缓冲；媒体分片允许边缘缓存
        return new Response(upstream.body, {
          status: upstream.status,
          headers: {
            'Access-Control-Allow-Origin': '*',
            'Content-Type': ct || 'application/json; charset=utf-8',
            'Cache-Control': cacheControl
          }
        })
      } catch (e) {
        return Response.json(
          { code: 502, msg: e instanceof Error ? e.message : String(e) },
          { status: 502 }
        )
      }
    }

    // 静态资源：Pages 静态绑定优先；独立 Worker 模式下可在此挂 ASSETS binding。
    if (env && env.ASSETS) return env.ASSETS.fetch(request)
    return new Response('Not Found', { status: 404 })
  }
}
