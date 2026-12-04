import { reactive, watch } from 'vue'
import type { Source } from '../api/parse'

/** 观影记录条目：收藏 / 历史共用，点它回详情续播 */
export interface ShelfItem {
  sourceUrl: string
  sourceName: string
  id: string
  name: string
  pic: string
  remarks: string
  epName?: string
  lineName?: string
  updatedAt: number
}

const PREFIX = 'jian_vw_'

function load<T>(key: string, fallback: T): T {
  try {
    const raw = localStorage.getItem(PREFIX + key)
    if (!raw) return fallback
    return JSON.parse(raw) as T
  } catch {
    return fallback
  }
}

function save(key: string, val: unknown): void {
  try {
    localStorage.setItem(PREFIX + key, JSON.stringify(val))
  } catch {
    // 存储满或被禁用：不阻断使用
  }
}

export const state = reactive({
  sources: load<Source[]>('sources', []),
  currentUrl: load<string>('currentUrl', ''),
  recentSearch: load<string[]>('recentSearch', []),
  favorites: load<ShelfItem[]>('favorites', []),
  history: load<ShelfItem[]>('history', []),
  activeCat: load<string>('activeCat', '')
})

watch(
  () => [state.sources, state.currentUrl, state.recentSearch, state.favorites, state.history, state.activeCat],
  () => {
    save('sources', state.sources)
    save('currentUrl', state.currentUrl)
    save('recentSearch', state.recentSearch)
    save('favorites', state.favorites)
    save('history', state.history)
    save('activeCat', state.activeCat)
  },
  { deep: true }
)

export function currentSource(): Source | undefined {
  return state.sources.find((s) => s.url === state.currentUrl)
}

export function addSource(name: string, url: string): void {
  const clean = url.trim()
  if (!clean) return
  const exists = state.sources.some((s) => s.url === clean)
  if (!exists) state.sources.push({ name: name.trim() || clean, url: clean })
  if (!state.currentUrl) state.currentUrl = clean
}

export function updateSource(oldUrl: string, name: string, url: string): void {
  const idx = state.sources.findIndex((s) => s.url === oldUrl)
  if (idx < 0) return
  state.sources[idx] = { name: name.trim() || url.trim(), url: url.trim() }
  if (state.currentUrl === oldUrl) state.currentUrl = url.trim()
}

export function removeSource(url: string): void {
  state.sources = state.sources.filter((s) => s.url !== url)
  if (state.currentUrl === url) state.currentUrl = state.sources[0]?.url ?? ''
}

export function addRecentSearch(kw: string): void {
  const k = kw.trim()
  if (!k) return
  state.recentSearch = [k, ...state.recentSearch.filter((x) => x !== k)].slice(0, 8)
}

export function isFavorite(sourceUrl: string, id: string): boolean {
  return state.favorites.some((f) => f.sourceUrl === sourceUrl && f.id === id)
}

export function toggleFavorite(item: ShelfItem): boolean {
  const idx = state.favorites.findIndex(
    (f) => f.sourceUrl === item.sourceUrl && f.id === item.id
  )
  if (idx >= 0) {
    state.favorites.splice(idx, 1)
    return false
  }
  state.favorites.unshift(item)
  return true
}

/** 清空全部本地用户数据（源 / 收藏 / 历史 / 搜索记录），不可恢复 */
export function resetAll(): void {
  state.sources = []
  state.currentUrl = ''
  state.recentSearch = []
  state.favorites = []
  state.history = []
  state.activeCat = ''
  localStorage.clear()
}

export function pushHistory(item: ShelfItem): void {
  const idx = state.history.findIndex(
    (h) => h.sourceUrl === item.sourceUrl && h.id === item.id
  )
  if (idx >= 0) state.history.splice(idx, 1)
  state.history.unshift({ ...item, updatedAt: Date.now() })
  if (state.history.length > 200) state.history.length = 200
}
