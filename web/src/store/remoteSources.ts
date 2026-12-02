import type { Source } from '../api/parse'
import { state, addSource } from './state'

/** 内置隐藏入口：连点设置按钮 5 次导入的远程源清单地址 */
export const REMOTE_LIST_URL = 'https://cj.winjun.qzz.io'

/** 解析源集合 JSON（数组或 {sources|list|sites:[...]}），仅保留 https 接口 */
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
      if (/^https:\/\//.test(v)) out.push({ name: v, url: v })
      continue
    }
    const url = String(v.url ?? v.api ?? v.path ?? '')
    const name = String(v.name ?? v.title ?? url)
    if (/^https:\/\//.test(url)) out.push({ name: name || url, url })
  }
  return out
}

export interface ImportResult {
  added: number
  total: number
}

/** 经同源代理拉取远程清单并去重导入；返回新增数与解析总数 */
export async function importFromUrl(url: string): Promise<ImportResult> {
  const q = new URLSearchParams({ src: url })
  const resp = await fetch(`/proxy?${q.toString()}`)
  if (!resp.ok) throw new Error(`HTTP ${resp.status}`)
  const text = await resp.text()
  const parsed = parseSourceList(text)
  if (!parsed.length) throw new Error('未解析出可用源')

  let added = 0
  for (const s of parsed) {
    const before = state.sources.length
    addSource(s.name, s.url)
    if (state.sources.length > before) added++
  }
  return { added, total: parsed.length }
}
