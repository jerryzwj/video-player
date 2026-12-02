/**
 * IndexedDB 封装：存放较大的对象（列表/分类缓存、封面图 Blob）。
 * localStorage 只保留小体量的配置与文本记录。
 */

const DB_NAME = 'jian_vw_db'
const DB_VERSION = 1

export const STORE_CACHE = 'cache'
export const STORE_IMAGES = 'images'

let dbPromise: Promise<IDBDatabase> | null = null

function openDB(): Promise<IDBDatabase> {
  if (dbPromise) return dbPromise
  dbPromise = new Promise((resolve, reject) => {
    const req = indexedDB.open(DB_NAME, DB_VERSION)
    req.onupgradeneeded = () => {
      const db = req.result
      if (!db.objectStoreNames.contains(STORE_CACHE)) {
        db.createObjectStore(STORE_CACHE)
      }
      if (!db.objectStoreNames.contains(STORE_IMAGES)) {
        const images = db.createObjectStore(STORE_IMAGES)
        images.createIndex('at', 'at')
      }
    }
    req.onsuccess = () => resolve(req.result)
    req.onerror = () => reject(req.error)
  })
  return dbPromise
}

function store(
  name: string,
  mode: IDBTransactionMode
): Promise<IDBObjectStore> {
  return openDB().then((db) => db.transaction(name, mode).objectStore(name))
}

export function idbGet<T>(name: string, key: string): Promise<T | undefined> {
  return store(name, 'readonly').then(
    (s) =>
      new Promise<T | undefined>((resolve, reject) => {
        const r = s.get(key)
        r.onsuccess = () => resolve(r.result as T | undefined)
        r.onerror = () => reject(r.error)
      })
  )
}

export function idbSet(name: string, key: string, value: unknown): Promise<void> {
  return store(name, 'readwrite').then(
    (s) =>
      new Promise<void>((resolve, reject) => {
        const r = s.put(value, key)
        r.onsuccess = () => resolve()
        r.onerror = () => reject(r.error)
      })
  )
}

export function idbDel(name: string, key: string): Promise<void> {
  return store(name, 'readwrite').then(
    (s) =>
      new Promise<void>((resolve, reject) => {
        const r = s.delete(key)
        r.onsuccess = () => resolve()
        r.onerror = () => reject(r.error)
      })
  )
}

export function idbClear(name: string): Promise<void> {
  return store(name, 'readwrite').then(
    (s) =>
      new Promise<void>((resolve, reject) => {
        const r = s.clear()
        r.onsuccess = () => resolve()
        r.onerror = () => reject(r.error)
      })
  )
}

export function idbEntries<T = unknown>(
  name: string
): Promise<{ key: string; value: T }[]> {
  return store(name, 'readonly').then(
    (s) =>
      new Promise((resolve, reject) => {
        const r = s.getAll()
        r.onsuccess = () => {
          const values = (r.result ?? []) as T[]
          const keysReq = s.getAllKeys()
          keysReq.onsuccess = () => {
            const keys = (keysReq.result ?? []) as string[]
            resolve(values.map((value, i) => ({ key: keys[i], value })))
          }
          keysReq.onerror = () => reject(keysReq.error)
        }
        r.onerror = () => reject(r.error)
      })
  )
}

export function idbCount(name: string): Promise<number> {
  return store(name, 'readonly').then(
    (s) =>
      new Promise<number>((resolve, reject) => {
        const r = s.count()
        r.onsuccess = () => resolve(r.result)
        r.onerror = () => reject(r.error)
      })
  )
}

function recordBytes(value: unknown): number {
  if (value instanceof Blob) return value.size
  if (value && typeof value === 'object') {
    let blobSize = 0
    for (const v of Object.values(value as Record<string, unknown>)) {
      if (v instanceof Blob) blobSize += v.size
    }
    // 非二进制字段按 JSON 长度估算；Blob 字段从文本估算里剔除
    const textLen =
      JSON.stringify(value, (_k, val) => (val instanceof Blob ? undefined : val))?.length ?? 0
    return blobSize + textLen * 2
  }
  try {
    return JSON.stringify(value).length * 2
  } catch {
    return 0
  }
}

/** 请求浏览器将本站点存储标记为持久化，降低磁盘紧张时被自动回收的概率 */
export async function requestPersistentStorage(): Promise<boolean> {
  try {
    if (!navigator.storage?.persist) return false
    return await navigator.storage.persist()
  } catch {
    return false
  }
}

/** 查询当前站点存储是否已被浏览器标记为持久化 */
export async function isPersistent(): Promise<boolean> {
  try {
    if (!navigator.storage?.persisted) return false
    return await navigator.storage.persisted()
  } catch {
    return false
  }
}

/** 遍历记录估算条目数与占用字节 */
export async function idbStats(name: string): Promise<{ count: number; bytes: number }> {
  const s = await store(name, 'readonly')
  return new Promise((resolve, reject) => {
    const r = s.getAll()
    r.onsuccess = () => {
      const list = (r.result ?? []) as unknown[]
      resolve({
        count: list.length,
        bytes: list.reduce((sum: number, v) => sum + recordBytes(v), 0)
      })
    }
    r.onerror = () => reject(r.error)
  })
}
