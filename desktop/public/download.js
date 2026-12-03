/* 简·影视库 下载队列：浏览器侧解析 m3u8 → 分片有限并发下载 → AES-128 解密 → 按序拼接为单文件落盘。
   队列与历史存 localStorage；进行中任务刷新后不续传（Web 已知限制）。 */
'use strict'

const DL_KEY = 'jian_vd_dl_history'
const MAX_HISTORY = 100
/** 同时下载的集数 */
const MAX_TASKS = 2
/** 单集分片并发数 */
const SEG_CONCURRENCY = 5

const DL = {
  tasks: [],
  controllers: new Map(),
  listeners: [],
  workers: 0,
  seq: 0,
  panelOpen: false,
  panelEl: null,
  shellReady: false
}

// ---------- 持久化 ----------
function loadHistory() {
  try {
    const raw = localStorage.getItem(DL_KEY)
    return raw ? JSON.parse(raw) : []
  } catch {
    return []
  }
}

function persistHistory() {
  const recs = DL.tasks
    .filter((t) => !t.tombstone)
    .map((t) => ({
      dramaName: t.dramaName,
      epName: t.epName,
      lineName: t.lineName,
      url: t.url || '',
      // 进行中任务刷新后回填为暂停态；分片缓冲不跨刷新持久化，继续时重下未存部分
      status: t.status === 'running' || t.status === 'pending' || t.status === 'paused' ? 'paused' : t.status,
      error: t.error,
      createdAt: t.createdAt
    }))
  try {
    localStorage.setItem(DL_KEY, JSON.stringify(recs.slice(0, MAX_HISTORY)))
  } catch {
    // 存储满或被禁用：不阻断下载
  }
}

// 启动回填历史快照；进行中任务恢复为暂停态（缓冲不跨刷新保留）
for (const h of loadHistory()) {
  DL.tasks.push({
    id: `hist-${h.createdAt}-${DL.seq++}`,
    dramaName: h.dramaName,
    epName: h.epName,
    lineName: h.lineName,
    url: h.url || '',
    status: h.status === 'done' ? 'done' : h.status === 'error' ? 'error' : h.status === 'canceled' ? 'canceled' : 'paused',
    done: h.status === 'done' ? 1 : 0,
    total: 1,
    bytes: 0,
    speed: 0,
    startedAt: 0,
    buffers: [],
    error: h.error || '',
    createdAt: h.createdAt
  })
}

function notify() {
  for (const fn of DL.listeners) fn()
}

/** 进度更新合帧节流：分片并发下避免每片完成都全量重绘面板 */
let progressTimer = null
function scheduleProgressNotify() {
  if (progressTimer) return
  progressTimer = setTimeout(() => {
    progressTimer = null
    notify()
  }, 120)
}

// ---------- 清单解析 / 分片下载 ----------
/** 按真实流类型判定保存后缀与 MIME：HLS/未知清单默认 TS；直链按扩展名识别 */
function containerOf(url) {
  const path = String(url || '').split(/[?#]/)[0].toLowerCase()
  if (/\.(mp4|m4v|mov|f4v)$/.test(path)) return { ext: 'mp4', mime: 'video/mp4' }
  if (/\.(ts|m2t|m2ts)$/.test(path)) return { ext: 'ts', mime: 'video/mp2t' }
  if (/\.mkv$/.test(path)) return { ext: 'mkv', mime: 'video/x-matroska' }
  if (/\.flv$/.test(path)) return { ext: 'flv', mime: 'video/x-flv' }
  return { ext: 'ts', mime: 'video/mp2t' }
}

/** 加密解密依赖 WebCrypto；非安全上下文（非 HTTPS / 非 127.0.0.1）下 subtle 不可用，给出明确提示 */
function requireSubtle() {
  if (typeof crypto === 'undefined' || !crypto.subtle) {
    throw new Error('当前环境不支持加密解密，请用 HTTPS 或本地 127.0.0.1 访问')
  }
  return crypto.subtle
}

function resolveRef(base, ref) {
  if (/^https?:\/\//i.test(ref)) return ref
  try {
    return new URL(ref, base).toString()
  } catch {
    return ref
  }
}

async function fetchText(url, signal) {
  const resp = await fetch(url, { signal })
  if (!resp.ok) throw new Error(`HTTP ${resp.status}`)
  return resp.text()
}

async function fetchBuffer(url, signal) {
  const resp = await fetch(url, { signal })
  if (!resp.ok) throw new Error(`HTTP ${resp.status}`)
  return resp.arrayBuffer()
}

const SEG_RETRY = 2

/** 分片下载：4xx（含 404）直接失败；5xx/429/网络错误直连退避重试 */
async function fetchBufferRetry(url, signal) {
  let lastErr
  for (let attempt = 0; attempt <= SEG_RETRY; attempt++) {
    if (signal && signal.aborted) throw lastErr || new Error('已中止')
    try {
      const resp = await fetch(url, { signal })
      if (resp.ok) return resp.arrayBuffer()
      lastErr = new Error(`HTTP ${resp.status}`)
      const retryable = resp.status >= 500 || resp.status === 429
      if (!retryable || attempt === SEG_RETRY) break
    } catch (e) {
      lastErr = e instanceof Error ? e : new Error(String(e))
      if (signal && signal.aborted) break
      if (attempt === SEG_RETRY) break
    }
    await new Promise((r) => setTimeout(r, 300 * (attempt + 1)))
  }
  throw lastErr
}

function hexToBytes(hex) {
  const clean = hex.replace(/^0x/i, '')
  const out = new Uint8Array(clean.length / 2)
  for (let i = 0; i < out.length; i++) {
    out[i] = parseInt(clean.slice(i * 2, i * 2 + 2), 16)
  }
  return out
}

function seqToIv(seq) {
  const iv = new Uint8Array(16)
  new DataView(iv.buffer).setUint32(12, seq)
  return iv
}

function parseMedia(body, base, keyCache, signal) {
  const lines = body.split(/\r?\n/)
  const segments = []
  let currentKey
  let currentIv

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
        // 密钥异步在 parseMedia 外预取，这里占位
        throw new Error('missing key')
      }
      currentKey = key
      const ivHex = /IV=0x([0-9a-fA-F]+)/.exec(line)?.[1]
      currentIv = ivHex ? hexToBytes(ivHex) : undefined
      continue
    }

    if (line.startsWith('#')) continue

    segments.push({ url: resolveRef(base, line), key: currentKey, iv: currentIv ?? seqToIv(segments.length) })
  }
  return segments
}

async function pickVariant(body, base) {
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

async function downloadSegments(task, segments, onProgress, signal) {
  // 续传：清单分片数与已存缓冲一致时复用，跳过已完成分片；不一致（清单变动）则整批重下
  const reused = Array.isArray(task.buffers) && task.buffers.length === segments.length
  const buffers = reused ? task.buffers : new Array(segments.length).fill(null)
  task.buffers = buffers
  let done = buffers.filter(Boolean).length
  let cursor = 0
  let bytesLoaded = buffers.reduce((s, b) => s + (b ? b.byteLength : 0), 0)

  // 内部控制器：任一 worker 失败即中止其余在飞请求，避免后台僵尸回写进度
  const inner = new AbortController()
  if (signal && signal.aborted) inner.abort()
  if (signal) signal.addEventListener('abort', () => inner.abort())

  async function worker() {
    while (!inner.signal.aborted && cursor < segments.length) {
      const idx = cursor++
      if (buffers[idx]) continue
      const seg = segments[idx]
      try {
        const data = await fetchBufferRetry(seg.url, inner.signal)
        let out = data
        if (seg.key) {
          const subtle = requireSubtle()
          out = await subtle.decrypt({ name: 'AES-CBC', iv: seg.iv }, seg.key, data)
        }
        buffers[idx] = out
        bytesLoaded += out.byteLength
      } catch (e) {
        inner.abort()
        throw new Error(`分片 ${idx + 1}/${segments.length}: ${e instanceof Error ? e.message : e}`)
      }
      done++
      onProgress({ done, total: segments.length, bytes: bytesLoaded })
    }
  }

  await Promise.all(Array.from({ length: SEG_CONCURRENCY }, worker))
  task.buffers = buffers
  const container = containerOf(task.url)
  return new Blob(buffers.filter(Boolean), { type: container.mime })
}

function triggerDownload(blob, filename) {
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  document.body.appendChild(a)
  a.click()
  a.remove()
  setTimeout(() => URL.revokeObjectURL(url), 4000)
}

function safeName(name) {
  return String(name || 'episode').replace(/[\\/:*?"<>|]/g, '_').slice(0, 80) || 'episode'
}

/** 下载单集：m3u8 解析分片合并；直链直接保存。后缀/MIME 按真实流类型判定。 */
async function downloadEpisode(task, onProgress, signal) {
  const { dramaName, epName, url } = task
  const container = containerOf(url)

  if (!/\.m3u8(\?|#|$)/i.test(url)) {
    const buf = await fetchBuffer(url, signal)
    onProgress({ done: 1, total: 1, bytes: buf.byteLength })
    triggerDownload(new Blob([buf], { type: container.mime }), `${safeName(dramaName + '-' + epName)}.${container.ext}`)
    return
  }

  const body = await fetchText(url, signal)
  const keyCache = new Map()

  let mediaUrl = url
  if (body.includes('#EXT-X-STREAM-INF')) mediaUrl = await pickVariant(body, url)
  const mediaBody = mediaUrl === url ? body : await fetchText(mediaUrl, signal)

  // 先预取清单内出现的密钥，再解析分片
  await preloadKeys(mediaBody, mediaUrl, keyCache, signal)
  const segments = parseMedia(mediaBody, mediaUrl, keyCache, signal)
  if (!segments.length) throw new Error('清单中没有可下载的分片')

  const blob = await downloadSegments(task, segments, onProgress, signal)
  triggerDownload(blob, `${safeName(dramaName + '-' + epName)}.ts`)
}

async function preloadKeys(body, base, keyCache, signal) {
  for (const raw of body.split(/\r?\n/)) {
    const line = raw.trim()
    if (!line.startsWith('#EXT-X-KEY')) continue
    const method = /METHOD=([^,]+)/.exec(line)?.[1]
    if (method === 'NONE') continue
    const uri = /URI="([^"]+)"/.exec(line)?.[1]
    if (!uri) continue
    const keyUrl = resolveRef(base, uri)
    if (keyCache.has(keyUrl)) continue
    const keyBuf = await fetchBuffer(keyUrl, signal)
    const key = await requireSubtle().importKey('raw', keyBuf, { name: 'AES-CBC' }, false, ['decrypt'])
    keyCache.set(keyUrl, key)
  }
}

// ---------- 队列调度 ----------
function enqueue(items) {
  let added = 0
  for (const it of items) {
    if (!it.url) continue
    const key = `${it.dramaName}||${it.epName}`
    const idx = DL.tasks.findIndex((t) => `${t.dramaName}||${t.epName}` === key)
    if (idx >= 0) {
      const old = DL.tasks[idx]
      if (old.status === 'running' || old.status === 'pending' || old.status === 'done') continue
      DL.tasks.splice(idx, 1)
    }
    DL.tasks.unshift({
      id: `${Date.now()}-${DL.seq++}`,
      dramaName: it.dramaName,
      epName: it.epName,
      lineName: it.lineName,
      url: it.url,
      status: 'pending',
      done: 0,
      total: 0,
      bytes: 0,
      speed: 0,
      startedAt: 0,
      buffers: [],
      error: '',
      createdAt: Date.now()
    })
    added++
  }
  pump()
  notify()
  return added
}

function pump() {
  while (DL.workers < MAX_TASKS && DL.tasks.some((t) => t.status === 'pending')) {
    DL.workers++
    void runWorker()
  }
}

async function runWorker() {
  try {
    for (;;) {
      const task = DL.tasks.find((t) => t.status === 'pending')
      if (!task) break
      task.status = 'running'
      notify()

      const ctrl = new AbortController()
      DL.controllers.set(task.id, ctrl)
      try {
        await downloadEpisode(
          task,
          (p) => {
            recordProgress(task, p)
            scheduleProgressNotify()
          },
          ctrl.signal
        )
        task.status = 'done'
        if (!task.total) task.total = 1
        task.done = task.total
        task.speed = 0
        task.startedAt = 0
      } catch (e) {
        if (task.tombstone) {
          // 用户在下载中删除：不回写状态，由 removeTask 直接移除
        } else if (ctrl.signal.aborted) {
          if (task.abortBy === 'pause') {
            task.status = 'paused'
            task.error = ''
          } else {
            task.status = 'canceled'
            task.error = '已取消'
          }
        } else {
          task.status = 'error'
          task.error = e instanceof Error ? e.message : '下载失败'
        }
      } finally {
        DL.controllers.delete(task.id)
      }
      if (!task.tombstone) persistHistory()
      notify()
    }
  } finally {
    DL.workers--
  }
}

function pauseTask(id) {
  const task = DL.tasks.find((t) => t.id === id)
  if (!task || task.status !== 'running') return
  task.abortBy = 'pause'
  DL.controllers.get(id)?.abort()
  notify()
}

function resumeTask(id) {
  const task = DL.tasks.find((t) => t.id === id)
  if (!task) return
  if (task.status !== 'paused' && task.status !== 'error' && task.status !== 'canceled') return
  if (!task.url) {
    task.status = 'error'
    task.error = '链接已失效，请重新进入详情下载'
    persistHistory()
    notify()
    return
  }
  task.status = 'pending'
  if (!Array.isArray(task.buffers)) task.buffers = []
  task.bytes = 0
  task.speed = 0
  task.startedAt = 0
  task.error = ''
  task.abortBy = ''
  task.tombstone = false
  pump()
  notify()
}

function removeTask(id) {
  const task = DL.tasks.find((t) => t.id === id)
  if (!task) return
  if (task.status === 'running') {
    task.tombstone = true
    task.abortBy = 'cancel'
    DL.controllers.get(id)?.abort()
  }
  DL.tasks = DL.tasks.filter((t) => t.id !== id)
  persistHistory()
  notify()
}

// 兼容旧名：删除即取消
const cancelTask = removeTask

function cancelAll() {
  DL.tasks.forEach((t) => {
    if (t.status === 'running') {
      t.tombstone = true
      t.abortBy = 'cancel'
    }
  })
  DL.controllers.forEach((c) => c.abort())
  DL.tasks = DL.tasks.filter((t) => t.status !== 'pending' && t.status !== 'running')
  persistHistory()
  notify()
}

function clearFinished() {
  DL.tasks = DL.tasks.filter(
    (t) => t.status === 'pending' || t.status === 'running' || t.status === 'paused'
  )
  persistHistory()
  notify()
}

// ---------- 查询辅助 ----------
function progressOf(t) {
  if (t.total <= 0) return 0
  return Math.min(100, Math.round((t.done / t.total) * 100))
}

/** 累计已下载字节并估算平均速度（B/s） */
function recordProgress(task, p) {
  // 失败 / 取消 / 暂停 / 完成后，忽略后台在飞请求的迟到回调，避免进度乱跳倒退
  if (task.status !== 'running' && task.status !== 'pending') return
  task.done = Math.max(task.done, p.done)
  task.total = p.total
  task.bytes = p.bytes || 0
  if (!task.startedAt) task.startedAt = Date.now()
  const elapsed = (Date.now() - task.startedAt) / 1000
  task.speed = elapsed >= 0.5 && task.bytes > 0 ? task.bytes / elapsed : 0
}

function formatSpeed(bps) {
  if (!bps || bps < 1) return '0 KB/s'
  if (bps >= 1024 * 1024) return (bps / 1024 / 1024).toFixed(1) + ' MB/s'
  return Math.round(bps / 1024) + ' KB/s'
}

function formatSize(bytes) {
  if (!bytes) return '0 MB'
  if (bytes >= 1024 * 1024) return (bytes / 1024 / 1024).toFixed(1) + ' MB'
  return Math.round(bytes / 1024) + ' KB'
}

function activeCount() {
  return DL.tasks.filter((t) => t.status === 'pending' || t.status === 'running').length
}

function findTask(dramaName, epName) {
  return DL.tasks.find((t) => t.dramaName === dramaName && t.epName === epName)
}

// ---------- 下载面板 ----------
const STATUS_TEXT = {
  pending: '排队中',
  running: '下载中',
  paused: '已暂停',
  done: '已完成',
  error: '失败',
  canceled: '已取消'
}

function actionButtons(t) {
  const btn = (action, label, cls = '') =>
    `<button class="dl-btn ${cls}" data-dl-action="${action}" data-dl-id="${t.id}">${label}</button>`
  switch (t.status) {
    case 'running':
      return btn('pause', '暂停') + btn('remove', '删除', 'danger')
    case 'paused':
      return btn('resume', '继续') + btn('remove', '删除', 'danger')
    case 'pending':
      return btn('remove', '删除', 'danger')
    case 'error':
    case 'canceled':
      return btn('resume', '重试') + btn('remove', '删除', 'danger')
    case 'done':
      return btn('remove', '删除', 'danger')
    default:
      return ''
  }
}

function headActionsHtml(active, hasFinished) {
  return (
    (active ? '<button class="btn btn-ghost" id="dlCancelAll">全部取消</button>' : '') +
    (hasFinished ? '<button class="btn btn-ghost" id="dlClearFinished">清除已完成</button>' : '') +
    '<button class="dl-close" id="dlClose" aria-label="关闭">×</button>'
  )
}

function subMeta(t) {
  const parts = []
  if (t.lineName) parts.push(`<span class="dl-line">${escapeHtml(t.lineName)}</span>`)
  if (t.total > 0 && (t.status === 'running' || t.status === 'paused')) {
    parts.push(`<span class="dl-seg">分片 ${t.done}/${t.total}</span>`)
  }
  if (t.status === 'running') {
    parts.push(`<span class="dl-speed">${formatSpeed(t.speed)}</span>`)
    if (t.bytes) parts.push(`<span class="dl-size">${formatSize(t.bytes)}</span>`)
  } else {
    parts.push(`<span class="dl-status">${STATUS_TEXT[t.status]}</span>`)
  }
  return parts.join('')
}

function listHtml() {
  const tasks = DL.tasks
  const items = tasks
    .map((t) => {
      const right =
        t.status === 'running' || t.status === 'paused'
          ? `<div class="dl-bar"><div class="dl-bar-fill" style="width:${progressOf(t)}%"></div></div>
             <span class="dl-pct">${progressOf(t)}%</span>`
          : `<span class="dl-tag ${t.status}">${STATUS_TEXT[t.status]}</span>`
      return `<div class="dl-item ${t.status}">
        <div class="dl-item-row">
          <div class="dl-item-main">
            <div class="dl-item-name">${escapeHtml(t.dramaName)} · ${escapeHtml(t.epName)}</div>
            <div class="dl-item-sub">${subMeta(t)}</div>
          </div>
          <div class="dl-item-right">${right}<div class="dl-actions">${actionButtons(t)}</div></div>
        </div>
        ${t.error ? `<div class="dl-item-error">${escapeHtml(t.error)}</div>` : ''}
      </div>`
    })
    .join('')
  return tasks.length ? items : '<div class="empty">暂无下载任务</div>'
}

/** 面板骨架：只在首次打开 / 关闭重开时挂载一次，进度刷新不再重建，避免闪烁 */
function shellHtml() {
  return `
    <div class="dl-overlay" id="dlOverlay">
      <aside class="dl-panel">
        <header class="dl-head">
          <div class="dl-head-title">下载</div>
          <div class="dl-head-actions" id="dlHeadActions"></div>
        </header>
        <div class="dl-list" id="dlList"></div>
      </aside>
    </div>`
}

function escapeHtml(s) {
  return String(s ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

function renderPanel() {
  if (!DL.panelEl) return

  if (!DL.panelOpen) {
    DL.panelEl.innerHTML = ''
    DL.shellReady = false
    refreshBadge()
    return
  }

  if (!DL.shellReady) {
    DL.panelEl.innerHTML = shellHtml()
    DL.shellReady = true
    const overlay = document.getElementById('dlOverlay')
    if (overlay) {
      overlay.onclick = (e) => {
        if (e.target === overlay) togglePanel(false)
      }
    }
  }

  const active = activeCount()
  const hasFinished = DL.tasks.some((t) => t.status === 'done' || t.status === 'error' || t.status === 'canceled')
  const headActions = document.getElementById('dlHeadActions')
  if (headActions) headActions.innerHTML = headActionsHtml(active, hasFinished)
  const list = document.getElementById('dlList')
  if (list) list.innerHTML = listHtml()

  const close = document.getElementById('dlClose')
  if (close) close.onclick = () => togglePanel(false)
  const cancelAll = document.getElementById('dlCancelAll')
  if (cancelAll) cancelAll.onclick = () => cancelAll()
  const clearFinished = document.getElementById('dlClearFinished')
  if (clearFinished) clearFinished.onclick = () => clearFinished()
  DL.panelEl.querySelectorAll('[data-dl-action]').forEach((btn) => {
    btn.onclick = () => {
      const action = btn.dataset.dlAction
      const id = btn.dataset.dlId
      if (action === 'pause') pauseTask(id)
      else if (action === 'resume') resumeTask(id)
      else if (action === 'remove') removeTask(id)
    }
  })
  refreshBadge()
}

function refreshBadge() {
  const badge = document.getElementById('dlBadge')
  const entry = document.getElementById('dlEntry')
  const active = activeCount()
  if (badge) {
    badge.hidden = !active
    badge.textContent = active
  }
  if (entry) entry.classList.toggle('has-active', active > 0)
}

function togglePanel(open) {
  DL.panelOpen = typeof open === 'boolean' ? open : !DL.panelOpen
  renderPanel()
}

function initPanel() {
  DL.panelEl = document.createElement('div')
  document.body.appendChild(DL.panelEl)
  DL.listeners.push(renderPanel)
  renderPanel()
}

// ---------- 对外接口挂到 DL ----------
DL.enqueue = enqueue
DL.findTask = findTask
DL.progressOf = progressOf
DL.formatSpeed = formatSpeed
DL.activeCount = activeCount
DL.pauseTask = pauseTask
DL.resumeTask = resumeTask
DL.removeTask = removeTask
DL.cancelTask = cancelTask
DL.cancelAll = cancelAll
DL.clearFinished = clearFinished
DL.togglePanel = togglePanel

document.addEventListener('DOMContentLoaded', initPanel)
