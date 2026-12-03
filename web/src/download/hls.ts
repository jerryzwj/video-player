/**
 * 单集下载：拉 m3u8 清单 → 逐片下载（有限并发）→ AES-128 前端解密 → 流式拼接落盘。
 * TS 分片直接拼接；mp4 等直链直接保存。关页面 / 切后台会中断，属 Web 已知限制。
 */

export interface DownloadProgress {
  done: number
  total: number
  bytes?: number
}

export interface DownloadTaskLike {
  url: string
  buffers?: (ArrayBuffer | null)[]
}

export interface DownloadEpisodeTask extends DownloadTaskLike {
  dramaName: string
  epName: string
}

const CONCURRENCY = 5

/** 按真实流类型判定保存后缀与 MIME：HLS/未知清单默认 TS；直链按扩展名识别 */
function containerOf(url: string): { ext: string; mime: string } {
  const path = String(url || '').split(/[?#]/)[0].toLowerCase()
  if (/\.(mp4|m4v|mov|f4v)$/.test(path)) return { ext: 'mp4', mime: 'video/mp4' }
  if (/\.(ts|m2t|m2ts)$/.test(path)) return { ext: 'ts', mime: 'video/mp2t' }
  if (/\.mkv$/.test(path)) return { ext: 'mkv', mime: 'video/x-matroska' }
  if (/\.flv$/.test(path)) return { ext: 'flv', mime: 'video/x-flv' }
  return { ext: 'ts', mime: 'video/mp2t' }
}

/** 加密解密依赖 WebCrypto；非安全上下文（非 HTTPS / 非 127.0.0.1）下 subtle 不可用 */
function requireSubtle(): SubtleCrypto {
  if (typeof crypto === 'undefined' || !crypto.subtle) {
    throw new Error('当前环境不支持加密解密，请用 HTTPS 或本地 127.0.0.1 访问')
  }
  return crypto.subtle
}

function resolveRef(base: string, ref: string): string {
  if (/^https?:\/\//i.test(ref)) return ref
  try {
    return new URL(ref, base).toString()
  } catch {
    return ref
  }
}

async function fetchText(url: string, signal?: AbortSignal): Promise<string> {
  const resp = await fetch(url, { signal })
  if (!resp.ok) throw new Error(`HTTP ${resp.status}`)
  return resp.text()
}

async function fetchBuffer(url: string, signal?: AbortSignal): Promise<ArrayBuffer> {
  const resp = await fetch(url, { signal })
  if (!resp.ok) throw new Error(`HTTP ${resp.status}`)
  return resp.arrayBuffer()
}

const SEG_RETRY = 2

/** 分片下载：4xx（含 404）直接失败；5xx/429/网络错误退避重试 */
async function fetchBufferRetry(url: string, signal?: AbortSignal): Promise<ArrayBuffer> {
  let lastErr: unknown
  for (let attempt = 0; attempt <= SEG_RETRY; attempt++) {
    if (signal?.aborted) throw lastErr ?? new Error('已中止')
    try {
      const resp = await fetch(url, { signal })
      if (resp.ok) return resp.arrayBuffer()
      lastErr = new Error(`HTTP ${resp.status}`)
      const retryable = resp.status >= 500 || resp.status === 429
      if (!retryable || attempt === SEG_RETRY) break
    } catch (e) {
      lastErr = e instanceof Error ? e : new Error(String(e))
      if (signal?.aborted || attempt === SEG_RETRY) break
    }
    await new Promise((r) => setTimeout(r, 300 * (attempt + 1)))
  }
  throw lastErr instanceof Error ? lastErr : new Error(String(lastErr))
}

interface Segment {
  url: string
  key?: CryptoKey
  iv?: Uint8Array
}

function hexToBytes(hex: string): Uint8Array {
  const clean = hex.replace(/^0x/i, '')
  const out = new Uint8Array(clean.length / 2)
  for (let i = 0; i < out.length; i++) {
    out[i] = parseInt(clean.slice(i * 2, i * 2 + 2), 16)
  }
  return out
}

function seqToIv(seq: number): Uint8Array {
  const iv = new Uint8Array(16)
  const view = new DataView(iv.buffer)
  view.setUint32(12, seq)
  return iv
}

async function parseMedia(
  body: string,
  base: string,
  keyCache: Map<string, CryptoKey>,
  signal?: AbortSignal
): Promise<Segment[]> {
  const lines = body.split(/\r?\n/)
  const segments: Segment[] = []
  let currentKey: CryptoKey | undefined
  let currentIv: Uint8Array | undefined
  let nextUri: string | undefined

  for (const raw of lines) {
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
      let key = keyCache.get(keyUrl)
      if (!key) {
        const keyBuf = await fetchBuffer(keyUrl, signal)
        key = await requireSubtle().importKey('raw', keyBuf, { name: 'AES-CBC' }, false, [
          'decrypt'
        ])
        keyCache.set(keyUrl, key)
      }
      currentKey = key
      const ivHex = /IV=0x([0-9a-fA-F]+)/.exec(line)?.[1]
      currentIv = ivHex ? hexToBytes(ivHex) : undefined
      continue
    }

    if (line.startsWith('#EXT-X-MEDIA-SEQUENCE')) {
      // 序号基准由片段顺序推导，这里不强制使用起始序号
      continue
    }

    if (line.startsWith('#')) continue

    nextUri = resolveRef(base, line)
    segments.push({
      url: nextUri,
      key: currentKey,
      iv: currentIv ?? seqToIv(segments.length)
    })
  }
  return segments
}

async function pickVariant(body: string, base: string): Promise<string> {
  // 主清单：选带宽最高的子清单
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

async function downloadSegments(
  task: DownloadTaskLike,
  segments: Segment[],
  onProgress: (p: DownloadProgress) => void,
  signal?: AbortSignal
): Promise<Blob> {
  // 续传：清单分片数与已存缓冲一致时复用，跳过已完成分片；不一致则整批重下
  const reused = Array.isArray(task.buffers) && task.buffers.length === segments.length
  const buffers: (ArrayBuffer | null)[] =
    reused && task.buffers ? task.buffers : new Array(segments.length).fill(null)
  task.buffers = buffers
  let done = buffers.filter(Boolean).length
  let cursor = 0
  let bytesLoaded = buffers.reduce((s, b) => s + (b ? b.byteLength : 0), 0)

  // 内部控制器：任一 worker 失败即中止其余在飞请求，避免后台僵尸回写进度
  const inner = new AbortController()
  if (signal?.aborted) inner.abort()
  signal?.addEventListener('abort', () => inner.abort())

  async function worker() {
    while (!inner.signal.aborted && cursor < segments.length) {
      const idx = cursor++
      if (buffers[idx]) continue
      const seg = segments[idx]
      try {
        const data = await fetchBufferRetry(seg.url, inner.signal)
        let out = data
        if (seg.key) {
          const iv = seg.iv ?? seqToIv(idx)
          out = await requireSubtle().decrypt(
            { name: 'AES-CBC', iv: iv as BufferSource },
            seg.key,
            data
          )
        }
        buffers[idx] = out
        bytesLoaded += out.byteLength
        done++
        onProgress({ done, total: segments.length, bytes: bytesLoaded })
      } catch (e) {
        inner.abort()
        throw e instanceof Error ? e : new Error(String(e))
      }
    }
  }

  await Promise.all(Array.from({ length: CONCURRENCY }, worker))
  const container = containerOf(task.url)
  return new Blob(buffers.filter((b): b is ArrayBuffer => Boolean(b)), { type: container.mime })
}

function triggerDownload(blob: Blob, filename: string): void {
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  document.body.appendChild(a)
  a.click()
  a.remove()
  setTimeout(() => URL.revokeObjectURL(url), 4000)
}

function safeName(name: string): string {
  return name.replace(/[\\/:*?"<>|]/g, '_').slice(0, 80) || 'episode'
}

export async function downloadEpisode(
  task: DownloadEpisodeTask,
  onProgress: (p: DownloadProgress) => void,
  signal?: AbortSignal
): Promise<void> {
  const { dramaName, epName, url } = task
  const container = containerOf(url)

  if (!/\.m3u8(\?|#|$)/i.test(url)) {
    // 直链（mp4 / ts 等）：后缀与 MIME 按真实扩展名
    const buf = await fetchBuffer(url, signal)
    onProgress({ done: 1, total: 1, bytes: buf.byteLength })
    triggerDownload(
      new Blob([buf], { type: container.mime }),
      `${safeName(`${dramaName}-${epName}`)}.${container.ext}`
    )
    return
  }

  const body = await fetchText(url, signal)
  const keyCache = new Map<string, CryptoKey>()

  let mediaUrl = url
  if (body.includes('#EXT-X-STREAM-INF')) {
    mediaUrl = await pickVariant(body, url)
  }
  const mediaBody = mediaUrl === url ? body : await fetchText(mediaUrl, signal)
  const segments = await parseMedia(mediaBody, mediaUrl, keyCache, signal)
  if (!segments.length) throw new Error('清单中没有可下载的分片')

  const blob = await downloadSegments(task, segments, onProgress, signal)
  triggerDownload(blob, `${safeName(`${dramaName}-${epName}`)}.ts`)
}
