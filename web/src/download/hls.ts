/**
 * 单集下载：拉 m3u8 清单 → 逐片下载（有限并发）→ AES-128 前端解密 → 流式拼接落盘。
 * TS 分片直接拼接；mp4 等直链直接保存。关页面 / 切后台会中断，属 Web 已知限制。
 */

export interface DownloadProgress {
  done: number
  total: number
  bytes?: number
}

const CONCURRENCY = 5

function proxyUrl(raw: string): string {
  const q = new URLSearchParams({ src: raw })
  return `/proxy?${q.toString()}`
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
  const resp = await fetch(proxyUrl(url), { signal })
  if (!resp.ok) throw new Error(`HTTP ${resp.status}`)
  return resp.text()
}

async function fetchBuffer(url: string, signal?: AbortSignal): Promise<ArrayBuffer> {
  const resp = await fetch(proxyUrl(url), { signal })
  if (!resp.ok) throw new Error(`HTTP ${resp.status}`)
  return resp.arrayBuffer()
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
        key = await crypto.subtle.importKey('raw', keyBuf, { name: 'AES-CBC' }, false, [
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
  segments: Segment[],
  onProgress: (p: DownloadProgress) => void,
  signal?: AbortSignal
): Promise<Blob> {
  const buffers: ArrayBuffer[] = new Array(segments.length)
  let done = 0
  let cursor = 0
  let bytesLoaded = 0

  async function worker() {
    while (cursor < segments.length) {
      const idx = cursor++
      const seg = segments[idx]
      const data = await fetchBuffer(seg.url, signal)
      let out = data
      if (seg.key) {
        const iv = seg.iv ?? seqToIv(idx)
        out = await crypto.subtle.decrypt(
          { name: 'AES-CBC', iv: iv as BufferSource },
          seg.key,
          data
        )
      }
      buffers[idx] = out
      bytesLoaded += out.byteLength
      done++
      onProgress({ done, total: segments.length, bytes: bytesLoaded })
    }
  }

  await Promise.all(Array.from({ length: CONCURRENCY }, worker))
  return new Blob(buffers, { type: 'video/mp2t' })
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
  episodeName: string,
  url: string,
  onProgress: (p: DownloadProgress) => void,
  signal?: AbortSignal
): Promise<void> {
  if (!/\.m3u8(\?|#|$)/i.test(url)) {
    // 直链（mp4 / ts 等）
    const buf = await fetchBuffer(url, signal)
    onProgress({ done: 1, total: 1, bytes: buf.byteLength })
    triggerDownload(new Blob([buf]), `${safeName(episodeName)}.mp4`)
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

  const blob = await downloadSegments(segments, onProgress, signal)
  triggerDownload(blob, `${safeName(episodeName)}.ts`)
}
