/**
 * 采集协议解析（FFZY / 苹果 CMS）。移植自 Web 端协议层，保持同一套取数与判定口径。
 * 本模块只含纯函数与类型，不依赖浏览器环境。
 */

export interface Source {
  name: string
  url: string
}

export interface Cat {
  id: string
  pid: string
  name: string
}

export interface Episode {
  name: string
  url: string
}

export interface Line {
  name: string
  episodes: Episode[]
}

export interface Drama {
  id: string
  name: string
  pic: string
  remarks: string
  time: string
  timeAdd: number
  pubdate: string
  area: string
  lang: string
  score: string
  actors: string
  intro: string
  lines: Line[]
}

export interface DetailResult {
  lines: Line[]
  intro: string
  meta: string
  actors: string
}

export interface ListResult {
  items: Drama[]
  page: number
  pageCount: number
  total: number
}

const MEDIA_EXTS = ['.ts', '.flv', '.mkv', '.mov', '.mpd', '.m4s', '.avi', '.wmv']

export function normalize(s: string): string {
  return s
    .toLowerCase()
    .replace(/[\s\p{P}\p{S}]+/gu, '')
}

/** 标题归一化后互相包含才算命中；短别名（≥2 字）被完整关键词包含也保留；关键词为空不拦截 */
export function matchesKeyword(name: string, kw: string): boolean {
  const n = normalize(name)
  const k = normalize(kw)
  if (n.length === 0 || k.length === 0) return true
  if (n.includes(k)) return true
  return k.includes(n) && n.length >= 2
}

export function parseEpisodes(raw: string): Episode[] {
  const out: Episode[] = []
  let n = 0
  for (const segRaw of raw.split('#')) {
    const seg = segRaw.trim()
    if (!seg) continue
    n++
    const idx = seg.lastIndexOf('$')
    if (idx > 0 && idx < seg.length - 1) {
      out.push({
        name: seg.substring(0, idx).trim() || `第${n}集`,
        url: seg.substring(idx + 1).trim()
      })
    } else {
      out.push({ name: `第${n}集`, url: seg })
    }
  }
  return out
}

/** vod_play_from 用 $$$ 分线路；vod_play_url 同样 $$$ 分线路 */
export function parseLines(from: string, playUrl: string): Line[] {
  if (!playUrl) return []
  const froms = from.split('$$$')
  const parts = playUrl.split('$$$')
  const lines: Line[] = []
  parts.forEach((part, i) => {
    const eps = parseEpisodes(part)
    if (!eps.length) return
    const rawName = froms[i]?.trim() ?? ''
    const name = rawName || `线路${i + 1}`
    lines.push({ name, episodes: eps })
  })
  return lines
}

function lowerPath(url: string): string {
  return url.split('?')[0].split('#')[0].toLowerCase()
}

export function isMediaUrl(url: string): boolean {
  if (!/^https?:\/\//i.test(url)) return false
  const path = lowerPath(url)
  return MEDIA_EXTS.some((ext) => path.endsWith(ext))
}

/** 优先 m3u8 > mp4 > 其他媒体扩展名；网页分享页等非媒体链接不计为可播 */
export function playableOf(line: Line): Episode[] {
  const m3u8 = line.episodes.filter((e) => lowerPath(e.url).endsWith('.m3u8'))
  if (m3u8.length) return m3u8
  const mp4 = line.episodes.filter((e) => lowerPath(e.url).endsWith('.mp4'))
  if (mp4.length) return mp4
  return line.episodes.filter((e) => isMediaUrl(e.url))
}

export function playableLines(from: string, playUrl: string): Line[] {
  return parseLines(from, playUrl).filter((l) => playableOf(l).length > 0)
}

export function absolute(url: string, api: string): string {
  if (!url) return ''
  if (url.startsWith('http://') || url.startsWith('https://')) return url
  if (url.startsWith('//')) return `https:${url}`
  try {
    const u = new URL(api)
    return `${u.protocol}//${u.host}/${url.replace(/^\//, '')}`
  } catch {
    return url
  }
}

export function cleanText(s: string): string {
  return s
    .replace(/<[^>]*>/g, ' ')
    .replace(/&nbsp;/g, ' ')
    .replace(/&amp;/g, '&')
    .replace(/&quot;/g, '"')
    .replace(/&#039;/g, "'")
    .replace(/\s+/g, ' ')
    .trim()
}

/** 解析源集合 JSON（数组或 {sources|list|sites:[...]}），元素可为字符串地址或 {url/api/path, name/title} */
export function parseSourceList(text: string): Source[] {
  let data: unknown
  try {
    data = JSON.parse(text)
  } catch {
    return []
  }
  const obj = data as Record<string, unknown>
  const raw: unknown = Array.isArray(data)
    ? data
    : (obj?.list ?? obj?.sources ?? obj?.sites ?? [])
  const arr = (Array.isArray(raw) ? raw : []) as Record<string, unknown>[]
  const out: Source[] = []
  for (const v of arr) {
    if (typeof v === 'string') {
      if (/^https?:\/\//i.test(v)) out.push({ name: v, url: v })
      continue
    }
    const url = String(v.url ?? v.api ?? v.path ?? '')
    const name = String(v.name ?? v.title ?? url)
    if (/^https?:\/\//i.test(url)) out.push({ name: name || url, url })
  }
  return out
}
