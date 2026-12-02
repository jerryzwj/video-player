/**
 * 本地存储占用统计。一期无数据库，数据全部落在浏览器 localStorage；
 * 内存里的列表 / 分类缓存刷新即失，不计入持久容量。
 */

/** 遍历 localStorage 估算占用字节（按 UTF-16 code unit ×2） */
export function localStorageBytes(): number {
  let bytes = 0
  for (let i = 0; i < localStorage.length; i++) {
    const key = localStorage.key(i)
    if (!key) continue
    const val = localStorage.getItem(key) ?? ''
    bytes += (key.length + val.length) * 2
  }
  return bytes
}

/** 字节数转可读格式 */
export function formatSize(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / 1024 / 1024).toFixed(2)} MB`
}
