import { idbGet, idbSet, idbDel, idbEntries, idbClear, idbStats, STORE_IMAGES } from './index'

interface ImageRecord {
  blob: Blob
  at: number
}

/** 封面缓存上限；超出后按最旧淘汰，避免无限累积 */
const MAX_IMAGES = 5000

/** 归一化封面 key：去掉 hash，避免同一海报因碎片参数/尾部差异重复入库 */
function normKey(url: string): string {
  try {
    const u = new URL(url)
    u.hash = ''
    return u.origin + u.pathname + u.search
  } catch {
    return url
  }
}

/** 经同源代理下载封面，避开图片站 CORS / 防盗链限制 */
async function fetchProxy(url: string): Promise<Blob> {
  const q = new URLSearchParams({ src: url })
  const resp = await fetch(`/proxy?${q.toString()}`)
  if (!resp.ok) throw new Error(`HTTP ${resp.status}`)
  return resp.blob()
}

/** 读取已缓存的封面 Blob；未命中返回 undefined */
export async function getImage(url: string): Promise<Blob | undefined> {
  const r = await idbGet<ImageRecord>(STORE_IMAGES, normKey(url))
  return r?.blob
}

/** 下载并缓存封面；失败静默抛错，由调用方忽略 */
export async function saveImageFromUrl(url: string): Promise<void> {
  const blob = await fetchProxy(url)
  await idbSet(STORE_IMAGES, normKey(url), { blob, at: Date.now() })
  await evictImages()
}

/** 超出上限后删除最旧的封面记录 */
async function evictImages(): Promise<void> {
  const entries = await idbEntries<ImageRecord>(STORE_IMAGES)
  if (entries.length <= MAX_IMAGES) return
  entries.sort((a, b) => a.value.at - b.value.at)
  const drop = entries.length - MAX_IMAGES
  for (let i = 0; i < drop; i++) await idbDel(STORE_IMAGES, entries[i].key)
}

export async function clearImages(): Promise<void> {
  await idbClear(STORE_IMAGES)
}

export function imageStats(): Promise<{ count: number; bytes: number }> {
  return idbStats(STORE_IMAGES)
}
