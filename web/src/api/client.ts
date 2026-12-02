import {
  absolute,
  cleanText,
  playableLines,
  type Cat,
  type DetailResult,
  type Drama,
  type ListResult
} from './parse'

function str(o: Record<string, unknown>, key: string): string {
  const v = o[key]
  if (v === null || v === undefined) return ''
  return String(v).trim()
}

/** 字符串/数字转有效有限数；空值、非法值返回 NaN，供上层兜底 */
function toNum(v: unknown): number {
  if (v === null || v === undefined || v === '') return NaN
  const n = Number(v)
  return Number.isFinite(n) ? n : NaN
}

function buildProxyUrl(api: string, params: Record<string, string>): string {
  const q = new URLSearchParams({ src: api, ...params })
  return `/proxy?${q.toString()}`
}

async function getJson(api: string, params: Record<string, string>): Promise<any> {
  const resp = await fetch(buildProxyUrl(api, params))
  if (!resp.ok) throw new Error(`HTTP ${resp.status}`)
  return resp.json()
}

/** 分类表：ac=list 的 class */
export async function fetchCats(api: string): Promise<Cat[]> {
  const o = await getJson(api, { ac: 'list', pg: '1' })
  const arr: any[] = Array.isArray(o.class) ? o.class : []
  const out: Cat[] = []
  for (const c of arr) {
    const id = str(c, 'type_id') || str(c, 'id')
    const name = str(c, 'type_name') || str(c, 'name')
    if (id && name) out.push({ id, pid: str(c, 'type_pid'), name })
  }
  return out
}

export async function fetchList(
  api: string,
  pg: number,
  tid: string,
  keyword: string
): Promise<ListResult> {
  const params: Record<string, string> = { ac: 'detail', pg: String(pg) }
  if (tid) params.t = tid
  if (keyword) params.wd = keyword
  const o = await getJson(api, params)

  const arr: any[] = Array.isArray(o.list) ? o.list : []
  const items: Drama[] = []
  for (const v of arr) {
    const id = str(v, 'vod_id')
    if (!id) continue
    items.push({
      id,
      name: str(v, 'vod_name'),
      pic: absolute(str(v, 'vod_pic'), api),
      remarks: str(v, 'vod_remarks'),
      lines: playableLines(str(v, 'vod_play_from'), str(v, 'vod_play_url'))
    })
  }
  const totalRaw = toNum(o.total)
  const limit = toNum(o.limit) || 20

  // 总页数：优先采信接口 pagecount（兼容驼峰 pageCount）；非法时用 total/limit 兜底
  let pageCount = toNum(o.pagecount ?? o.pageCount)
  if (!Number.isFinite(pageCount) || pageCount < 1) {
    pageCount =
      Number.isFinite(totalRaw) && totalRaw > 0 ? Math.max(1, Math.ceil(totalRaw / limit)) : 1
  }

  return {
    items,
    // 当前页以本地请求页为准，不被接口回传的 page 字段带偏
    page: pg,
    pageCount: Math.floor(pageCount),
    total: Number.isFinite(totalRaw) ? Math.floor(totalRaw) : items.length
  }
}

function metaOf(v: Record<string, unknown>): string {
  const bits: string[] = []
  const year = str(v, 'vod_year')
  if (year) bits.push(year)
  const area = str(v, 'vod_area')
  if (area) bits.push(area)
  const lang = str(v, 'vod_lang')
  if (lang) bits.push(lang)
  const score = str(v, 'vod_score')
  if (score && score !== '0' && score !== '0.0') bits.push(`评分 ${score}`)
  const remarks = str(v, 'vod_remarks')
  if (remarks) bits.push(remarks)
  return bits.join(' · ')
}

export async function fetchDetail(api: string, ids: string): Promise<DetailResult> {
  const o = await getJson(api, { ac: 'detail', ids })
  const arr: any[] = Array.isArray(o.list) ? o.list : []
  const v = arr[0]
  if (!v) return { lines: [], intro: '', meta: '', actors: '' }
  return {
    lines: playableLines(str(v, 'vod_play_from'), str(v, 'vod_play_url')),
    intro: cleanText(str(v, 'vod_content') || str(v, 'vod_blurb')),
    meta: metaOf(v),
    actors: cleanText(str(v, 'vod_actor')).replace(/,/g, '、')
  }
}

/** 采集源把关键词搜索关了时，把错误翻成一句人话 */
export function friendlyError(msg: string): string {
  const m = cleanText(msg)
  const noSearch =
    m.includes('不支持') || m.includes('禁止搜索') || m.toLowerCase().includes('forbids')
  if (noSearch) return '这个采集源不支持关键词搜索，换个采集源试试'
  return m || '网络错误'
}
