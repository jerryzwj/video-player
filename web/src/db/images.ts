import { idbClear, idbStats, STORE_IMAGES } from './index'

/**
 * 封面图不再做本地缓存：海报由浏览器 <img> 直连上游图床展示，
 * 不经本站代理、不写入 IndexedDB。这里仅保留清除/统计历史遗留封面缓存的能力。
 */

/** 清除历史遗留的封面图缓存 */
export async function clearImages(): Promise<void> {
  await idbClear(STORE_IMAGES)
}

/** 统计历史遗留封面缓存条目数与占用字节 */
export function imageStats(): Promise<{ count: number; bytes: number }> {
  return idbStats(STORE_IMAGES)
}
