import type { Cat, Drama, ListResult } from '../api/parse'
import {
  idbGet,
  idbSet,
  idbDel,
  idbClear,
  idbEntries,
  STORE_CACHE
} from '../db'

/**
 * 本地持久缓存：分类表 / 列表结果存 IndexedDB，除非手动「清除缓存」否则一直保留。
 * 条目超上限按最旧淘汰；列表缓存剥离分集链接以省空间。
 */

const MAX_LISTS = 500
const LEGACY_CATS = 'jian_vw_cache_cats'
const LEGACY_LISTS = 'jian_vw_cache_lists'

interface Entry<T> {
  data: T
  at: number
}

const catKey = (api: string) => `cat::${api}`
const listKey = (api: string, tid: string, pg: number) => `list::${api}::${tid}::${pg}`

let migrated = false

/** 一次性把旧版 localStorage 缓存迁入 IndexedDB，随后删除旧键 */
async function migrateLegacy(): Promise<void> {
  if (migrated) return
  migrated = true
  try {
    const rawCats = localStorage.getItem(LEGACY_CATS)
    if (rawCats) {
      const store = JSON.parse(rawCats) as Record<string, Entry<Cat[]>>
      for (const [api, entry] of Object.entries(store)) {
        await idbSet(STORE_CACHE, catKey(api), entry)
      }
      localStorage.removeItem(LEGACY_CATS)
    }
    const rawLists = localStorage.getItem(LEGACY_LISTS)
    if (rawLists) {
      const store = JSON.parse(rawLists) as Record<string, Entry<ListResult>>
      for (const [k, entry] of Object.entries(store)) {
        const [api, tid, pg] = k.split('::')
        await idbSet(STORE_CACHE, listKey(api, tid, Number(pg)), entry)
      }
      localStorage.removeItem(LEGACY_LISTS)
    }
  } catch {
    // 迁移失败不阻断使用
  }
}

export async function getCachedCats(api: string): Promise<Cat[] | undefined> {
  await migrateLegacy()
  const e = await idbGet<Entry<Cat[]>>(STORE_CACHE, catKey(api))
  return e?.data
}

export async function setCachedCats(api: string, data: Cat[]): Promise<void> {
  await idbSet(STORE_CACHE, catKey(api), { data, at: Date.now() })
}

/** 卡片只需要名称 / 海报 / 备注，缓存时剥离分集链接，减少占用 */
function stripLines(items: Drama[]): Drama[] {
  return items.map((item) => ({ ...item, lines: [] }))
}

export async function getCachedList(
  api: string,
  tid: string,
  pg: number
): Promise<ListResult | undefined> {
  await migrateLegacy()
  const e = await idbGet<Entry<ListResult>>(STORE_CACHE, listKey(api, tid, pg))
  return e?.data
}

export async function setCachedList(
  api: string,
  tid: string,
  pg: number,
  data: ListResult
): Promise<void> {
  await idbSet(STORE_CACHE, listKey(api, tid, pg), {
    data: { ...data, items: stripLines(data.items) },
    at: Date.now()
  })
  await evictLists()
}

async function evictLists(): Promise<void> {
  const entries = await idbEntries<Entry<ListResult>>(STORE_CACHE)
  const lists = entries.filter((e) => e.key.startsWith('list::'))
  if (lists.length <= MAX_LISTS) return
  lists.sort((a, b) => a.value.at - b.value.at)
  const drop = lists.length - MAX_LISTS
  for (let i = 0; i < drop; i++) await idbDel(STORE_CACHE, lists[i].key)
}

/** 清空列表缓存（分类表保留） */
export async function clearListCache(): Promise<void> {
  const entries = await idbEntries(STORE_CACHE)
  for (const e of entries) {
    if (e.key.startsWith('list::')) await idbDel(STORE_CACHE, e.key)
  }
}

/** 清空全部本地缓存（分类表 + 列表结果） */
export async function clearAllCache(): Promise<void> {
  await idbClear(STORE_CACHE)
}
