import { fileURLToPath } from 'node:url'
import { dirname, join } from 'node:path'
import { mkdirSync } from 'node:fs'

const __dirname = dirname(fileURLToPath(import.meta.url))

/** 服务端口，避开 Web 端 28317 */
export const PORT = Number(process.env.PORT || 28318)

/** 监听地址：默认 0.0.0.0，允许局域网内其他设备用本机 IP 访问 */
export const HOST = process.env.HOST || '0.0.0.0'

/** 封面服务独立端口：与主 API 分属不同 origin，封面回源/缓存不占主端口连接池，列表 API 优先 */
export const COVER_PORT = Number(process.env.COVER_PORT || PORT + 1)

/** SQLite 单文件路径，目录自动创建 */
export const DATA_DIR = process.env.DATA_DIR || join(__dirname, '..', 'data')
mkdirSync(DATA_DIR, { recursive: true })
export const DB_PATH = process.env.DB_PATH || join(DATA_DIR, 'library.sqlite')

/** 封面海报本地缓存目录：按图址哈希落盘，命中后直接回源文件 */
export const COVER_DIR = join(DATA_DIR, 'covers')
mkdirSync(COVER_DIR, { recursive: true })

/** 下载视频落盘目录：客户端由后端队列直接保存到本机 */
export const DOWNLOAD_DIR = process.env.DOWNLOAD_DIR || join(DATA_DIR, 'downloads')
mkdirSync(DOWNLOAD_DIR, { recursive: true })

/** 单次采集默认最多翻页数；0 表示不限制（全量） */
export const DEFAULT_MAX_PAGES = Number(process.env.MAX_PAGES || 1)

/** 列表分页大小 */
export const PAGE_SIZE = Number(process.env.PAGE_SIZE || 24)

/** 采集分类级并发数；避免压垮上游源站 */
export const COLLECT_CONCURRENCY = Math.max(1, Number(process.env.COLLECT_CONCURRENCY || 3))
