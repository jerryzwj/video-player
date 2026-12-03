import { writeFile, mkdir } from 'node:fs/promises'
import { mkdirSync } from 'node:fs'
import { join, isAbsolute } from 'node:path'
import { DOWNLOAD_DIR } from './config.js'
import * as repo from './repo.js'

/**
 * 客户端下载队列：后端直接解析 m3u8 → 并发下载分片 → AES-128 解密 → 拼接落盘到本机目录。
 * 任务状态存内存；重启后未完成任务不保留（与浏览器版一致）。
 */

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
  error: string
  createdAt: number
  localPath: string
  abortBy?: 'pause' | 'cancel'
  controller?: AbortController
  buffers?: (ArrayBuffer | null)[]
}

const MAX_TASKS = 2
const SEG_CONCURRENCY = 5
const SEG_RETRY = 2
const REQUEST_TIMEOUT = 15_000

const tasks: DownloadTask[] = []
let workers = 0
let seq = 0

// 下载落盘目录：优先持久化的自定义目录，否则默认 data/downloads
const savedDir = repo.getSetting('download_dir')
let currentDir = savedDir || DOWNLOAD_DIR
mkdirSync(currentDir, { recursive: true })

const subtle = globalThis.crypto.subtle

// ---------- 工具 ----------

function resolveRef(base: string, ref: string): string {
  if (/^https?:\/\//i.test(ref)) return ref
  try {
    return new URL(ref, base).toString()
  } catch {
    return ref
  }
}

function safeName(name: string): string {
  return String(name || 'episode').replace(/[\\/:*?"<>|]/g, '_').slice(0, 80) || 'episode'
}

/** 按真实流类型判定保存后缀 */
function containerExt(url: string): string {
  const path = String(url || '').split(/[?#]/)[0].toLowerCase()
  if (/\.(mp4|m4v|mov|f4v)$/.test(path)) return 'mp4'
  if (/\.(mkv)$/.test(path)) return 'mkv'
  if (/\.(flv)$/.test(path)) return 'flv'
  return 'ts'
}

function hexToBytes(hex: string): Uint8Array {
  const clean = hex.replace(/^0x/i, '')
  const out = new Uint8Array(clean.length / 2)
  for (let i = 0; i < out.length; i++) out[i] = parseInt(clean.slice(i * 2, i * 2 + 2), 16)
  return out
}

function seqToIv(seq: number): Uint8Array {
  const iv = new Uint8Array(16)
  new DataView(iv.buffer).setUint32(12, seq)
  return iv
}

async function fetchText(url: string, signal?: AbortSignal): Promise<string> {
  const resp = await fetch(url, { signal, headers: { Referer: new URL(url).origin, 'User-Agent': 'Mozilla/5.0' } })
  if (!resp.ok) throw new Error(`HTTP ${resp.status}`)
  return resp.text()
}

async function fetchBuffer(url: string, signal?: AbortSignal): Promise<ArrayBuffer> {
  const resp = await fetch(url, { signal, headers: { Referer: new URL(url).origin, 'User-Agent': 'Mozilla/5.0' } })
  if (!resp.ok) throw new Error(`HTTP ${resp.status}`)
  return resp.arrayBuffer()
}

/** 分片下载：4xx 直接失败；5xx/429/网络错误退避重试 */
async function fetchBufferRetry(url: string, signal: AbortSignal): Promise<ArrayBuffer> {
  let lastErr: unknown
  for (let attempt = 0; attempt <= SEG_RETRY; attempt++) {
    if (signal.aborted) throw lastErr ?? new Error('已中止')
    try {
      return await fetchBuffer(url, signal)
    } catch (e) {
      lastErr = e instanceof Error ? e : new Error(String(e))
      const status = e instanceof Error ? e.message : ''
      const retryable = /HTTP 5\d\d|HTTP 429/.test(status)
      if (!retryable || attempt === SEG_RETRY) break
      await new Promise((r) => setTimeout(r, 300 * (attempt + 1)))
    }
  }
  throw lastErr
}

// ---------- 清单解析 ----------

interface Segment {
  url: string
  key?: CryptoKey
  iv?: Uint8Array
}

function pickVariant(body: string, base: string): string {
  const lines = body.split(/\r?\n/)
  let bestBandwidth = -1
  let bestUri = ''
  let pendingBandwidth = -1
  for (const raw of lines) {
    const line = raw.trim()
    if (line.startsWith('#EXT-X-STREAM-INF')) {
      pendingBandwidth = Number(/BANDWIDTH=(\d+)/.exec(line)?.[1] ?? 0)
    } else if (line && !line.startsWith('#')) {
      const uri = resolveRef(base, line)
      if (pendingBandwidth > bestBandwidth) {
        bestBandwidth = pendingBandwidth
        bestUri = uri
      }
      pendingBandwidth = -1
    }
  }
  return bestUri || base
}

async function preloadKeys(
  body: string,
  base: string,
  keyCache: Map<string, CryptoKey>,
  signal: AbortSignal
): Promise<void> {
  for (const raw of body.split(/\r?\n/)) {
    const line = raw.trim()
    if (!line.startsWith('#EXT-X-KEY')) continue
    const method = /METHOD=([^,]+)/.exec(line)?.[1]
    if (method === 'NONE') continue
    const uri = /URI="([^"]+)"/.exec(line)?.[1]
    if (!uri) continue
    const keyUrl = resolveRef(base, uri)
    if (keyCache.has(keyUrl)) continue
    const keyBuf = await fetchBuffer(keyUrl, signal)
    const key = await subtle.importKey('raw', keyBuf, { name: 'AES-CBC' }, false, ['decrypt'])
    keyCache.set(keyUrl, key)
  }
}

function parseMedia(body: string, base: string, keyCache: Map<string, CryptoKey>): Segment[] {
  const segments: Segment[] = []
  let currentKey: CryptoKey | undefined
  let currentIv: Uint8Array | undefined

  for (const raw of body.split(/\r?\n/)) {
    const line = raw.trim()
    if (!line) continue

    if (line.startsWith('#EXT-X-KEY')) {
      const method = /METHOD=([^,]+)/.exec(line)?.[1]
      if (method === 'NONE') {
        currentKey = undefined
        currentIv = undefined
        continue
      }
      const uri = /URI="([^"]+)"/.exec(line)?.[1]
      if (!uri) continue
      const keyUrl = resolveRef(base, uri)
      currentKey = keyCache.get(keyUrl)
      const ivHex = /IV=0x([0-9a-fA-F]+)/.exec(line)?.[1]
      currentIv = ivHex ? hexToBytes(ivHex) : undefined
      continue
    }

    if (line.startsWith('#')) continue
    segments.push({ url: resolveRef(base, line), key: currentKey, iv: currentIv ?? seqToIv(segments.length) })
  }
  return segments
}

// ---------- 单集下载 ----------

async function downloadSegments(
  task: DownloadTask,
  segments: Segment[],
  onProgress: (p: { done: number; total: number; bytes: number }) => void,
  signal: AbortSignal
): Promise<ArrayBuffer[]> {
  const buffers: (ArrayBuffer | null)[] = segments.map(() => null)
  task.buffers = buffers
  let done = 0
  let bytesLoaded = 0
  let cursor = 0

  async function worker() {
    while (!signal.aborted && cursor < segments.length) {
      const idx = cursor++
      if (buffers[idx]) continue
      const seg = segments[idx]
      try {
        const data = await fetchBufferRetry(seg.url, signal)
        let out: ArrayBuffer = data
        if (seg.key) {
          const plain = await subtle.decrypt({ name: 'AES-CBC', iv: seg.iv as BufferSource }, seg.key, data)
          out = plain
        }
        buffers[idx] = out
        bytesLoaded += out.byteLength
      } catch (e) {
        signal.throwIfAborted()
        throw new Error(`分片 ${idx + 1}/${segments.length}: ${e instanceof Error ? e.message : e}`)
      }
      done++
      onProgress({ done, total: segments.length, bytes: bytesLoaded })
    }
  }

  await Promise.all(Array.from({ length: SEG_CONCURRENCY }, worker))
  return buffers.filter((b): b is ArrayBuffer => Boolean(b))
}

async function downloadEpisode(
  task: DownloadTask,
  onProgress: (p: { done: number; total: number; bytes: number }) => void,
  signal: AbortSignal
): Promise<void> {
  const { url } = task
  const ext = containerExt(url)

  if (!/\.m3u8(\?|#|$)/i.test(url)) {
    const buf = await fetchBuffer(url, signal)
    onProgress({ done: 1, total: 1, bytes: buf.byteLength })
    const filePath = join(currentDir, `${safeName(task.dramaName + '-' + task.epName)}.${ext}`)
    await writeFile(filePath, Buffer.from(buf))
    task.localPath = filePath
    return
  }

  const body = await fetchText(url, signal)
  const keyCache = new Map<string, CryptoKey>()

  let mediaUrl = url
  let mediaBody = body
  if (body.includes('#EXT-X-STREAM-INF')) {
    mediaUrl = pickVariant(body, url)
    mediaBody = await fetchText(mediaUrl, signal)
  }
  await preloadKeys(mediaBody, mediaUrl, keyCache, signal)
  const segments = parseMedia(mediaBody, mediaUrl, keyCache)
  if (!segments.length) throw new Error('清单中没有可下载的分片')

  const parts = await downloadSegments(task, segments, onProgress, signal)
  const filePath = join(currentDir, `${safeName(task.dramaName + '-' + task.epName)}.${ext}`)
  await writeFile(filePath, Buffer.concat(parts.map((p) => Buffer.from(p))))
  task.localPath = filePath
}

// ---------- 队列调度 ----------

function pump(): void {
  while (workers < MAX_TASKS && tasks.some((t) => t.status === 'pending')) {
    workers++
    void runWorker()
  }
}

async function runWorker(): Promise<void> {
  try {
    for (;;) {
      const task = tasks.find((t) => t.status === 'pending')
      if (!task) break
      task.status = 'running'
      task.controller = new AbortController()
      const startedAt = Date.now()

      try {
        await downloadEpisode(
          task,
          (p) => {
            task.done = Math.max(task.done, p.done)
            task.total = p.total
            task.bytes = p.bytes
            const elapsed = (Date.now() - startedAt) / 1000
            task.speed = elapsed >= 0.5 && task.bytes > 0 ? task.bytes / elapsed : 0
          },
          task.controller.signal
        )
        task.status = 'done'
        if (!task.total) task.total = 1
        task.done = task.total
        task.speed = 0
      } catch (e) {
        if (task.abortBy === 'pause') {
          task.status = 'paused'
          task.error = ''
        } else if (task.abortBy === 'cancel') {
          task.status = 'canceled'
          task.error = '已取消'
        } else {
          task.status = 'error'
          task.error = e instanceof Error ? e.message : '下载失败'
        }
      } finally {
        task.controller = undefined
      }
    }
  } finally {
    workers--
  }
}

// ---------- 对外接口 ----------

export interface DownloadItem {
  dramaName: string
  epName: string
  lineName?: string
  url: string
}

export function enqueue(items: DownloadItem[]): number {
  let added = 0
  for (const it of items) {
    if (!it.url) continue
    const key = `${it.dramaName}||${it.epName}`
    const idx = tasks.findIndex((t) => `${t.dramaName}||${t.epName}` === key)
    if (idx >= 0) {
      const old = tasks[idx]
      if (old.status === 'running' || old.status === 'pending' || old.status === 'done') continue
      tasks.splice(idx, 1)
    }
    tasks.unshift({
      id: `${Date.now()}-${seq++}`,
      dramaName: it.dramaName,
      epName: it.epName,
      lineName: it.lineName || '',
      url: it.url,
      status: 'pending',
      done: 0,
      total: 0,
      bytes: 0,
      speed: 0,
      error: '',
      createdAt: Date.now(),
      localPath: ''
    })
    added++
  }
  pump()
  return added
}

/** 对外暴露的任务视图：去掉 controller / buffers 等内部字段 */
export function listTasks(): DownloadTask[] {
  return tasks.map(({ controller, buffers, ...rest }) => rest)
}

function find(id: string): DownloadTask | undefined {
  return tasks.find((t) => t.id === id)
}

export function pauseTask(id: string): boolean {
  const task = find(id)
  if (!task || task.status !== 'running') return false
  task.abortBy = 'pause'
  task.controller?.abort()
  return true
}

export function resumeTask(id: string): boolean {
  const task = find(id)
  if (!task) return false
  if (task.status !== 'paused' && task.status !== 'error' && task.status !== 'canceled') return false
  task.status = 'pending'
  task.buffers = []
  task.bytes = 0
  task.speed = 0
  task.error = ''
  task.abortBy = undefined
  pump()
  return true
}

export function cancelTask(id: string): boolean {
  const task = find(id)
  if (!task) return false
  if (task.status === 'running') {
    task.abortBy = 'cancel'
    task.controller?.abort()
  }
  tasks.splice(tasks.indexOf(task), 1)
  return true
}

export function clearFinished(): void {
  for (let i = tasks.length - 1; i >= 0; i--) {
    const t = tasks[i]
    if (t.status === 'done' || t.status === 'error' || t.status === 'canceled') tasks.splice(i, 1)
  }
}

export function getDownloadDir(): string {
  return currentDir
}

/** 切换下载落盘目录并持久化；拒绝空 / 相对路径，返回是否成功 */
export function setDownloadDir(dir: string): boolean {
  const d = (dir || '').trim()
  if (!d || !isAbsolute(d)) return false
  mkdirSync(d, { recursive: true })
  currentDir = d
  repo.setSetting('download_dir', d)
  return true
}

export { mkdir as ensureDownloadDir }
