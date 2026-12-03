import express from 'express'
import { fileURLToPath } from 'node:url'
import { dirname, join } from 'node:path'
import { registerRoutes, registerCoverRoutes } from './http.js'
import * as repo from './repo.js'
import { PORT, HOST, COVER_PORT } from './config.js'

const __dirname = dirname(fileURLToPath(import.meta.url))
const publicDir = join(__dirname, '..', 'public')

const app = express()
app.use(express.json())

// 启动：清理 FTS 孤儿索引、回收一段 WAL、重置上次残留的采集中状态
repo.cleanupFtsOrphans()
repo.resetRunningSources()
repo.checkpoint('PASSIVE')

registerRoutes(app)

// 托管本地前端静态页面
app.use(express.static(publicDir))

// SPA 前端路由回退：非接口、非静态文件的 GET 请求返回 index.html，支持直接访问 /admin、/detail/:id 及刷新
app.get('*', (req, res, next) => {
  if (req.path.startsWith('/api/') || req.path.startsWith('/proxy/') || req.path === '/cover') return next()
  if (req.path.includes('.')) return next()
  res.sendFile(join(publicDir, 'index.html'))
})

// 统一错误兜底
// eslint-disable-next-line @typescript-eslint/no-unused-vars
app.use((err: unknown, _req: express.Request, res: express.Response, _next: express.NextFunction) => {
  console.error(err)
  res.status(500).json({ error: err instanceof Error ? err.message : '服务器错误' })
})

app.listen(PORT, HOST, () => {
  console.log(`简·影视库 本地端已启动：http://${HOST}:${PORT}`)
})

// 封面独立服务：独立端口/独立连接池，不挤占主 API 连接
const coverApp = express()
registerCoverRoutes(coverApp)
const coverServer = coverApp.listen(COVER_PORT, HOST, () => {
  console.log(`封面服务已启动：http://${HOST}:${COVER_PORT}`)
})
coverServer.on('error', (err: unknown) => {
  console.error('[cover] 封面服务启动失败：', err)
})
