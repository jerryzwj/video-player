import express from 'express'
import { registerRoutes } from './http.js'
import { PORT } from './config.js'

const app = express()
app.use(express.json())

registerRoutes(app)

// 统一错误兜底
// eslint-disable-next-line @typescript-eslint/no-unused-vars
app.use((err: unknown, _req: express.Request, res: express.Response, _next: express.NextFunction) => {
  console.error(err)
  res.status(500).json({ error: err instanceof Error ? err.message : '服务器错误' })
})

app.listen(PORT, () => {
  console.log(`简·影视库 本地端已启动：http://127.0.0.1:${PORT}`)
})
