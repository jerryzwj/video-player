import { reactive } from 'vue'
import { downloadEpisode, type DownloadProgress } from '../download/hls'

export type DownloadStatus = 'pending' | 'running' | 'paused' | 'done' | 'error' | 'canceled'

export interface DownloadTask {
  id: string
  dramaName: string
  epName: string
  lineName: string
  url: string
  status: DownloadStatus
  done: number
  total: number
  bytes: number
  speed: number
  startedAt: number
  error: string
  createdAt: number
  /** 已下载分片缓冲（内存续传，不跨刷新持久化） */
  buffers: (ArrayBuffer | null)[]
  /** 中止原因：暂停可续传，取消即结束 */
  abortBy?: 'pause' | 'cancel'
}

const PREFIX = 'jian_vw_dl_history'
const MAX_HISTORY = 100
/** 同时下载的集数（多集并发） */
const MAX_TASKS = 2

interface HistoryRecord {
  dramaName: string
  epName: string
  lineName: string
  url: string
  status: 'done' | 'error' | 'canceled' | 'paused'
  error: string
  createdAt: number
}

function loadHistory(): HistoryRecord[] {
  try {
    const raw = localStorage.getItem(PREFIX)
    return raw ? (JSON.parse(raw) as HistoryRecord[]) : []
  } catch {
    return []
  }
}

function saveHistory(recs: HistoryRecord[]): void {
  try {
    localStorage.setItem(PREFIX, JSON.stringify(recs.slice(0, MAX_HISTORY)))
  } catch {
    // 存储满或被禁用：不阻断下载
  }
}

export const downloads = reactive({ tasks: [] as DownloadTask[] })

/** 下载面板开关（全局） */
export const downloadPanel = reactive({ open: false })

/** 每个进行中任务对应的中止控制器 */
const controllers = new Map<string, AbortController>()
let workers = 0
let seq = 0

// 启动回填历史；进行中任务恢复为暂停态（分片缓冲不跨刷新保留）
for (const h of loadHistory()) {
  downloads.tasks.push({
    id: `hist-${h.createdAt}-${seq++}`,
    dramaName: h.dramaName,
    epName: h.epName,
    lineName: h.lineName,
    url: h.url || '',
    status: h.status === 'done' ? 'done' : h.status === 'error' ? 'error' : h.status === 'canceled' ? 'canceled' : 'paused',
    done: h.status === 'done' ? 1 : 0,
    total: 1,
    bytes: 0,
    speed: 0,
    startedAt: 0,
    buffers: [],
    error: h.error,
    createdAt: h.createdAt
  })
}

export interface EnqueueItem {
  dramaName: string
  epName: string
  lineName: string
  url: string
}

/** 进行中（排队 + 下载中）数量，用于顶栏角标 */
export function activeCount(): number {
  return downloads.tasks.filter(
    (t) => t.status === 'pending' || t.status === 'running'
  ).length
}

/** 批量入队；按「影片 + 集名」去重，随后并发执行；失败/取消项允许重新入队重试 */
export function enqueueDownloads(items: EnqueueItem[]): number {
  let added = 0
  for (const it of items) {
    if (!it.url) continue
    const key = `${it.dramaName}||${it.epName}`
    const idx = downloads.tasks.findIndex((t) => `${t.dramaName}||${t.epName}` === key)
    if (idx >= 0) {
      const old = downloads.tasks[idx]
      if (old.status !== 'error' && old.status !== 'canceled') continue
      downloads.tasks.splice(idx, 1) // 失败 / 取消记录清除后重新排队
    }
    downloads.tasks.unshift({
      id: `${Date.now()}-${seq++}`,
      ...it,
      status: 'pending',
      done: 0,
      total: 0,
      bytes: 0,
      speed: 0,
      startedAt: 0,
      buffers: [],
      error: '',
      createdAt: Date.now()
    })
    added++
  }
  pump()
  return added
}

function pump(): void {
  while (workers < MAX_TASKS && downloads.tasks.some((t) => t.status === 'pending')) {
    workers++
    void runWorker()
  }
}

async function runWorker(): Promise<void> {
  try {
    while (true) {
      const task = downloads.tasks.find((t) => t.status === 'pending')
      if (!task) break
      task.status = 'running'

      const ctrl = new AbortController()
      controllers.set(task.id, ctrl)
      try {
        await downloadEpisode(
          task,
          (p: DownloadProgress) => {
            recordProgress(task, p)
          },
          ctrl.signal
        )
        task.status = 'done'
        if (!task.total) task.total = 1
        task.done = task.total
        task.speed = 0
        task.startedAt = 0
      } catch (e) {
        if (ctrl.signal.aborted) {
          if (task.abortBy === 'pause') {
            task.status = 'paused'
            task.error = ''
          } else {
            task.status = 'canceled'
            task.error = '已取消'
          }
        } else {
          task.status = 'error'
          task.error = e instanceof Error ? e.message : '下载失败'
        }
      } finally {
        controllers.delete(task.id)
      }
    }
  } finally {
    workers--
    persistHistory()
  }
}

/** 暂停：中止当前请求，保留已下载分片缓冲，可继续 */
export function pauseTask(id: string): void {
  const task = downloads.tasks.find((t) => t.id === id)
  if (!task || task.status !== 'running') return
  task.abortBy = 'pause'
  controllers.get(id)?.abort()
}

/** 继续 / 重试：暂停、失败、取消后重新排队；保留内存分片缓冲 */
export function resumeTask(id: string): void {
  const task = downloads.tasks.find((t) => t.id === id)
  if (!task) return
  if (task.status !== 'paused' && task.status !== 'error' && task.status !== 'canceled') return
  if (!task.url) {
    task.status = 'error'
    task.error = '链接已失效，请重新进入详情下载'
    persistHistory()
    return
  }
  task.status = 'pending'
  if (!Array.isArray(task.buffers)) task.buffers = []
  task.bytes = 0
  task.speed = 0
  task.startedAt = 0
  task.error = ''
  task.abortBy = undefined
  pump()
}

/** 删除 / 取消单条：运行中先中止并标记为已取消；其余状态（排队/暂停/完成/失败/已取消）直接移除记录 */
export function cancelTask(id: string): void {
  const task = downloads.tasks.find((t) => t.id === id)
  if (!task) return
  if (task.status === 'running') {
    task.abortBy = 'cancel'
    controllers.get(id)?.abort()
    return
  }
  downloads.tasks = downloads.tasks.filter((t) => t.id !== id)
  persistHistory()
}

/** 取消全部：中止进行中，清空排队 */
export function cancelAll(): void {
  controllers.forEach((c) => c.abort())
  downloads.tasks = downloads.tasks.filter((t) => t.status !== 'pending')
}

function persistHistory(): void {
  const recs: HistoryRecord[] = downloads.tasks.map((t) => ({
    dramaName: t.dramaName,
    epName: t.epName,
    lineName: t.lineName,
    url: t.url || '',
    // 进行中任务刷新后回填为暂停态；分片缓冲不跨刷新持久化
    status: t.status === 'done' || t.status === 'error' || t.status === 'canceled' ? t.status : 'paused',
    error: t.error,
    createdAt: t.createdAt
  }))
  saveHistory(recs)
}

/** 清除已结束（完成 / 失败 / 取消）任务，保留进行中与暂停 */
export function clearFinished(): void {
  downloads.tasks = downloads.tasks.filter(
    (t) => t.status === 'pending' || t.status === 'running' || t.status === 'paused'
  )
  persistHistory()
}

/** 清除下载历史快照，保留进行中的任务 */
export function clearHistory(): void {
  downloads.tasks = downloads.tasks.filter(
    (t) => t.status === 'pending' || t.status === 'running' || t.status === 'paused'
  )
  localStorage.removeItem(PREFIX)
}

/** 清空全部下载任务与历史（中止进行中） */
export function clearAll(): void {
  controllers.forEach((c) => c.abort())
  controllers.clear()
  downloads.tasks = []
  localStorage.removeItem(PREFIX)
}

export function progressOf(t: DownloadTask): number {
  if (t.total <= 0) return 0
  return Math.min(100, Math.round((t.done / t.total) * 100))
}

/** 累计已下载字节并估算平均速度（B/s） */
function recordProgress(task: DownloadTask, p: DownloadProgress): void {
  // 失败 / 取消 / 暂停 / 完成后，忽略后台在飞请求的迟到回调，避免进度乱跳倒退
  if (task.status !== 'running' && task.status !== 'pending') return
  task.done = Math.max(task.done, p.done)
  task.total = p.total
  task.bytes = p.bytes || 0
  if (!task.startedAt) task.startedAt = Date.now()
  const elapsed = (Date.now() - task.startedAt) / 1000
  task.speed = elapsed >= 0.5 && task.bytes > 0 ? task.bytes / elapsed : 0
}

export function formatSpeed(bps: number): string {
  if (!bps || bps < 1) return '0 KB/s'
  if (bps >= 1024 * 1024) return (bps / 1024 / 1024).toFixed(1) + ' MB/s'
  return Math.round(bps / 1024) + ' KB/s'
}

export function formatSize(bytes: number): string {
  if (!bytes) return '0 MB'
  if (bytes >= 1024 * 1024) return (bytes / 1024 / 1024).toFixed(1) + ' MB'
  return Math.round(bytes / 1024) + ' KB'
}
