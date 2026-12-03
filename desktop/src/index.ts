import express from 'express'
import { fileURLToPath } from 'node:url'
import { dirname, join } from 'node:path'
import { registerRoutes } from './http.js'
import { PORT } from './config.js'

const __dirname = dirname(fileURLToPath(import.meta.url))
const publicDir = join(__dirname, '..', 'public')

const app = express()
app.use(express.json())

registerRoutes(app)

// 托管本地前端静态页面
app.use(express.static(publicDir))

// 统一错误兜底
// eslint-disable-next-line @typescript-eslint/no-unused-vars
app.use((err: unknown, _req: express.Request, res: express.Response, _next: express.NextFunction) => {
  console.error(err)
  res.status(500).json({ error: err instanceof Error ? err.message : '服务器错误' })
})

app.listen(PORT, () => {
  console.log(`简·影视库 本地端已启动：http://127.0.0.1:${PORT}`)
})
