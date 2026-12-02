/**
 * 生产反代：与本地 Vite 中间件同一套逻辑。
 * 浏览器直连采集源会被 CORS 拦截，前端一律走同源 `/proxy?src=<接口地址>&ac=...`。
 * 部署到 Cloudflare Pages 时作为 Functions 目录（functions/proxy.js）或独立 Worker 均可。
 */

const UA =
  'Mozilla/5.0 (Linux; Android 9; BRAVIA 4K GB) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36'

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
        const origin = new URL(src).origin
        const upstream = await fetch(target, {
          headers: { 'User-Agent': UA, Referer: origin + '/' }
        })
        const body = await upstream.arrayBuffer()
        return new Response(body, {
          status: upstream.status,
          headers: {
            'Access-Control-Allow-Origin': '*',
            'Content-Type':
              upstream.headers.get('content-type') || 'application/json; charset=utf-8'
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
