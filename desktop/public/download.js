/* 简·影视库 下载队列：后端队列直接解析 m3u8、下载解密并落盘到本机目录。
   前端只负责提交任务、轮询同步进度与渲染面板。 */
'use strict'

const DL = {
  tasks: [],
  listeners: [],
  panelOpen: false,
  panelEl: null,
  shellReady: false,
  pollTimer: null
}

// ---------- 后端 API ----------
async function dlApi(path, options = {}) {
  const resp = await fetch('/api' + path, {
    method: options.method || 'GET',
    headers: options.body ? { 'Content-Type': 'application/json' } : undefined,
    body: options.body ? JSON.stringify(options.body) : undefined
  })
  const data = await resp.json().catch(() => ({}))
  if (!resp.ok) throw new Error(data.error || `HTTP ${resp.status}`)
  return data
}

function notify() {
  for (const fn of DL.listeners) fn()
}

function syncTasks() {
  return dlApi('/downloads')
    .then((data) => {
      DL.tasks = Array.isArray(data.items) ? data.items : []
      notify()
    })
    .catch(() => {})
}

// ---------- 队列操作 ----------
function enqueue(items) {
  return dlApi('/downloads', { method: 'POST', body: { items } })
    .then((data) => {
      DL.tasks = Array.isArray(data.items) ? data.items : []
      notify()
      return data.added || 0
    })
    .catch((err) => {
      toast(err.message)
      return 0
    })
}

function postAction(id, action) {
  return dlApi(`/downloads/${id}/${action}`)
    .then((data) => {
      DL.tasks = Array.isArray(data.items) ? data.items : []
      notify()
    })
    .catch(() => syncTasks())
}

function pauseTask(id) { postAction(id, 'pause') }
function resumeTask(id) { postAction(id, 'resume') }
function removeTask(id) { postAction(id, 'cancel') }
const cancelTask = removeTask

function cancelAll() {
  const active = DL.tasks.filter((t) => t.status === 'running' || t.status === 'pending')
  Promise.all(active.map((t) => postAction(t.id, 'cancel'))).then(() => syncTasks())
}

function clearFinished() {
  dlApi('/downloads/clear-finished')
    .then((data) => {
      DL.tasks = Array.isArray(data.items) ? data.items : []
      notify()
    })
    .catch(() => {})
}

// ---------- 查询辅助 ----------
function findTask(dramaName, epName) {
  return DL.tasks.find((t) => t.dramaName === dramaName && t.epName === epName)
}

function progressOf(t) {
  if (t.total <= 0) return 0
  return Math.min(100, Math.round((t.done / t.total) * 100))
}

function activeCount() {
  return DL.tasks.filter((t) => t.status === 'pending' || t.status === 'running').length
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

// ---------- 面板 ----------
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
      return btn('pause', '暂停') + btn('cancel', '删除', 'danger')
    case 'paused':
      return btn('resume', '继续') + btn('cancel', '删除', 'danger')
    case 'pending':
      return btn('cancel', '删除', 'danger')
    case 'error':
    case 'canceled':
      return btn('resume', '重试') + btn('cancel', '删除', 'danger')
    case 'done':
      return btn('open-dir', '打开目录') + btn('cancel', '删除', 'danger')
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
  if (t.status === 'running') {
    parts.push(`<span class="dl-speed">${formatSpeed(t.speed)}</span>`)
    if (t.bytes) parts.push(`<span class="dl-size">${formatSize(t.bytes)}</span>`)
  } else {
    parts.push(`<span class="dl-status">${STATUS_TEXT[t.status]}</span>`)
  }
  return parts.join('')
}

function rightBlock(t) {
  const showBar = t.status === 'running' || t.status === 'paused'
  const segLine =
    t.total > 0
      ? `<div class="dl-seg-line">分片 ${t.done}/${t.total}</div>`
      : ''
  if (showBar) {
    return `<div class="dl-right-col">
      <div class="dl-bar-row"><div class="dl-bar"><div class="dl-bar-fill" style="width:${progressOf(t)}%"></div></div><span class="dl-pct">${progressOf(t)}%</span></div>
      ${segLine}
    </div>`
  }
  return `<span class="dl-tag ${t.status}">${STATUS_TEXT[t.status]}</span>`
}

function listHtml() {
  const tasks = DL.tasks
  const items = tasks
    .map((t) => {
      return `<div class="dl-item ${t.status}">
        <div class="dl-item-row">
          <div class="dl-item-main">
            <div class="dl-item-name">${escapeHtml(t.dramaName)} · ${escapeHtml(t.epName)}</div>
            <div class="dl-item-sub">${subMeta(t)}</div>
          </div>
          <div class="dl-item-right">${rightBlock(t)}<div class="dl-actions">${actionButtons(t)}</div></div>
        </div>
        ${t.error ? `<div class="dl-item-error">${escapeHtml(t.error)}</div>` : ''}
        ${t.localPath ? `<div class="dl-item-path" title="${escapeHtml(t.localPath)}">${escapeHtml(t.localPath)}</div>` : ''}
      </div>`
    })
    .join('')
  return tasks.length ? items : '<div class="empty">暂无下载任务</div>'
}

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
      else if (action === 'cancel') removeTask(id)
      else if (action === 'open-dir') window.desktop?.openDownloadDir()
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
  // 轮询同步后端下载进度
  DL.pollTimer = setInterval(() => {
    if (DL.panelOpen || activeCount() > 0) syncTasks()
  }, 1000)
  syncTasks()
}

// ---------- 对外接口 ----------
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
