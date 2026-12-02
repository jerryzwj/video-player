/**
 * Cloudflare Pages Functions：同源反代，与本地 Vite 中间件、worker/worker.js 同一套逻辑。
 * 浏览器直连采集源会被 CORS 拦截，前端一律走同源 `/proxy?src=<接口地址>&ac=...`。
 * 部署到 Pages 时本文件自动识别为 `/proxy` 路由；静态产物由 Pages 静态绑定提供。
 */

const UA =
  'Mozilla/5.0 (Linux; Android 9; BRAVIA 4K GB) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36'

export async function onRequest(context) {
  const { request } = context
  const url = new URL(request.url)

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
