/* 简·影视库 本地端前端：原生 JS + hash 路由，对接本地后端 API */
'use strict'

// ---------- 常量 ----------
const PAGE_SIZE = 24
const EP_SIZE = 24
const GITHUB_URL = 'https://github.com/jerryzwj/video-player'
const FAV_KEY = 'jian_vd_favs'
const HIST_KEY = 'jian_vd_hist'
const VIEW_KEY = 'jian_vd_view'

// ---------- 工具 ----------
const $view = document.getElementById('view')

function esc(s) {
  return String(s ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

function toast(msg) {
  const t = document.getElementById('toast')
  t.textContent = msg
  t.hidden = false
  clearTimeout(toast._timer)
  toast._timer = setTimeout(() => (t.hidden = true), 2200)
}

/** 封面直连远程源图床（img 标签跨域可直接加载） */
function coverUrl(pic) {
  return pic || ''
}

function timeAgo(ts) {
  if (!ts) return '从未同步'
  const d = new Date(Number(ts))
  if (Number.isNaN(d.getTime())) return '从未同步'
  const diff = Date.now() - d.getTime()
  const min = Math.floor(diff / 60000)
  if (min < 1) return '刚刚'
  if (min < 60) return `${min} 分钟前`
  const hr = Math.floor(min / 60)
  if (hr < 24) return `${hr} 小时前`
  const day = Math.floor(hr / 24)
  return `${day} 天前`
}

function fmtSize(bytes) {
  if (!bytes || bytes <= 0) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB']
  let i = 0
  let n = bytes
  while (n >= 1024 && i < units.length - 1) {
    n /= 1024
    i++
  }
  return `${n.toFixed(i === 0 ? 0 : 1)} ${units[i]}`
}

async function api(path, options) {
  const res = await fetch(path, {
    headers: { 'Content-Type': 'application/json' },
    ...options
  })
  let data = null
  const text = await res.text()
  if (text) {
    try {
      data = JSON.parse(text)
    } catch {
      data = { error: text }
    }
  }
  if (!res.ok) {
    throw new Error((data && data.error) || `请求失败 ${res.status}`)
  }
  return data
}

// ---------- 本地观影记录（收藏 / 历史） ----------
function loadStore(key, fallback) {
  try {
    const raw = localStorage.getItem(key)
    return raw ? JSON.parse(raw) : fallback
  } catch {
    return fallback
  }
}

function saveStore(key, val) {
  localStorage.setItem(key, JSON.stringify(val))
}

function getFavs() {
  return loadStore(FAV_KEY, [])
}

function getHist() {
  return loadStore(HIST_KEY, [])
}

function isFav(id) {
  return getFavs().some((f) => f.id === id)
}

function toggleFav(item) {
  let favs = getFavs()
  if (favs.some((f) => f.id === item.id)) {
    favs = favs.filter((f) => f.id !== item.id)
    toast('已取消收藏')
  } else {
    favs.unshift({ ...item, updatedAt: Date.now() })
    toast('已收藏')
  }
  saveStore(FAV_KEY, favs)
  return !isFav(item.id)
}

function pushHistory(item) {
  let hist = getHist().filter((h) => h.id !== item.id)
  hist.unshift({ ...item, updatedAt: Date.now() })
  hist = hist.slice(0, 100)
  saveStore(HIST_KEY, hist)
}

function clearHist() {
  saveStore(HIST_KEY, [])
}

// ---------- 公共渲染 ----------
function posterCard(v) {
  const sub = [v.year, v.area].filter(Boolean).join(' · ') || v.remarks || ''
  return `<a class="poster" href="/detail/${v.id}">
    <div class="poster-pic">
      ${v.pic ? `<img src="${coverUrl(v.pic)}" alt="" loading="lazy" onerror="this.style.display='none'">` : ''}
      <div class="pic-fallback"></div>
      ${v.remarks ? `<span class="poster-remarks">${esc(v.remarks)}</span>` : ''}
      <div class="poster-overlay">
        <div class="poster-title">${esc(v.name)}</div>
        ${sub ? `<div class="poster-sub">${esc(sub)}</div>` : ''}
      </div>
    </div>
  </a>`
}

function pagerHtml(page, size, total) {
  const pages = Math.max(1, Math.ceil(total / size))
  if (pages <= 1) return ''
  return `<div class="pager">
    <button class="btn" ${page <= 1 ? 'disabled' : ''} data-page="${page - 1}">‹ 上一页</button>
    <span class="page-info">${page} / ${pages} · 共 ${total} 部</span>
    <button class="btn" ${page >= pages ? 'disabled' : ''} data-page="${page + 1}">下一页 ›</button>
  </div>`
}

function loadingRow() {
  return `<div class="loading-row"><span class="spinner"></span> 加载中…</div>`
}

function emptyRow(text) {
  return `<div class="empty">${esc(text)}</div>`
}

// ---------- 路由 ----------
const savedView = loadStore(VIEW_KEY, {})
const state = {
  // 首页
  typeId: savedView.typeId || '',
  sourceId: savedView.sourceId || '',
  area: savedView.area || '',
  year: savedView.year || '',
  score: savedView.score || '',
  sort: savedView.sort || '',
  page: 1,
  // 详情
  detail: null,
  activeLine: 0,
  activeEp: 0,
  epPage: 0,
  hls: null
}

function saveView() {
  saveStore(VIEW_KEY, {
    sourceId: state.sourceId,
    typeId: state.typeId,
    area: state.area,
    year: state.year,
    score: state.score,
    sort: state.sort
  })
}

function parseRoute() {
  const pathPart = location.pathname.replace(/^\/+/, '') || ''
  const queryPart = location.search.replace(/^\?/, '')
  const query = {}
  if (queryPart) {
    for (const pair of queryPart.split('&')) {
      if (!pair) continue
      const [k, v] = pair.split('=')
      query[decodeURIComponent(k)] = decodeURIComponent(v || '')
    }
  }
  const segs = pathPart.split('/').filter(Boolean)
  return { segs, query }
}

function navigate(path) {
  history.pushState(null, '', path)
  render()
}

function setNavActive(segs) {
  const map = { home: 'home', shelf: 'shelf', admin: 'admin', sources: 'admin', settings: 'settings' }
  const key = segs[0] || 'home'
  document.querySelectorAll('.nav-link').forEach((a) => {
    a.classList.toggle('active', a.dataset.nav === map[key])
  })
}

// 源管理页轮询：存在采集中的源时定时刷新状态，切走页面即清除
let sourcePollTimer = null

function clearSourcePoll() {
  if (sourcePollTimer) {
    clearTimeout(sourcePollTimer)
    sourcePollTimer = null
  }
}

// 源管理页是否正在交互（展开了内联编辑框，或有输入控件处于聚焦）：
// 轮询刷新若此时整页重建 innerHTML，会销毁正在输入的输入框、丢失光标与已输入内容。
function sourceViewInteracting() {
  if (!$view) return false
  if ($view.querySelector('.source-edit:not([hidden])')) return true
  const ae = document.activeElement
  return !!(ae && $view.contains(ae) && /^(INPUT|TEXTAREA|SELECT)$/.test(ae.tagName))
}

function scheduleSourcePoll() {
  clearSourcePoll()
  sourcePollTimer = setTimeout(() => {
    const { segs } = parseRoute()
    if (segs[0] === 'admin' || segs[0] === 'sources') renderSources()
    else sourcePollTimer = null
  }, 3000)
}

function destroyPlayer() {
  if (state.hls) {
    state.hls.destroy()
    state.hls = null
  }
  const video = document.querySelector('.player-video')
  if (video) {
    video.onended = null
    video.removeAttribute('src')
    video.load()
  }
}

async function render() {
  destroyPlayer()
  clearSourcePoll()
  closeAddSourceModal()
  const { segs, query } = parseRoute()
  setNavActive(segs)
  const root = segs[0] || 'home'

  if (root === 'detail') {
    await renderDetail(Number(segs[1]))
  } else if (root === 'search') {
    await renderSearch(query.wd || '')
  } else if (root === 'admin' || root === 'sources') {
    renderSources()
  } else if (root === 'settings') {
    renderSettings()
  } else if (root === 'shelf') {
    renderShelf()
  } else {
    await renderHome()
  }
}

// ---------- 首页 ----------
async function renderHome() {
  $view.innerHTML = loadingRow()
  try {
    const sources = await api('/api/sources')
    const sourceList = sources.items
    // 主页只展示已采集到影片的源；尚未采集（0 部）的源不在主页出现
    const activeSources = sourceList.filter((s) => Number(s.videos) > 0)

    // 恢复的源若已被删除或尚未采集，回退到全部源
    if (state.sourceId && !activeSources.some((s) => String(s.id) === state.sourceId)) {
      state.sourceId = ''
      state.typeId = ''
    }

    // 分类随源走：只有选中具体源时才拉取并展示它自己的分类；全部源下 type_id 跨源不通用，不展示分类条
    // 筛选维度与分类并行拉取，避免串行等待叠加
    const [filters, cats] = await Promise.all([
      api('/api/filters'),
      state.sourceId
        ? api('/api/categories?sourceId=' + encodeURIComponent(state.sourceId))
        : Promise.resolve({ items: [] })
    ])

    // 已选地区 / 年份若已不在库内，回退到全部
    if (state.area && !filters.areas.includes(state.area)) state.area = ''
    if (state.year && !filters.years.includes(state.year)) state.year = ''

    // 有效分类：有影片且名称非空；当前选中分类若已失效则回退到全部
    const validCats = cats.items.filter((c) => c.count > 0 && String(c.name || '').trim())
    const validTypeIds = new Set(validCats.map((c) => String(c.type_id)))
    if (state.typeId && !validTypeIds.has(state.typeId)) state.typeId = ''

    saveView()

    const params = new URLSearchParams()
    if (state.typeId) params.set('typeId', state.typeId)
    if (state.sourceId) params.set('sourceId', state.sourceId)
    if (state.area) params.set('area', state.area)
    if (state.year) params.set('year', state.year)
    if (state.score) params.set('score', state.score)
    if (state.sort) params.set('sort', state.sort)
    params.set('page', String(state.page))
    params.set('size', String(PAGE_SIZE))
    const list = await api('/api/videos?' + params.toString())

    const sourceChips = [
      `<button class="chip ${state.sourceId === '' ? 'active' : ''}" data-source="">全部源</button>`,
      ...activeSources.map(
        (s) =>
          `<button class="chip ${state.sourceId === String(s.id) ? 'active' : ''}" data-source="${s.id}">${esc(s.name)}</button>`
      )
    ].join('')

    const catChips = state.sourceId
      ? [
          `<button class="chip ${state.typeId === '' ? 'active' : ''}" data-type="">全部</button>`,
          ...validCats.map(
            (c) =>
              `<button class="chip ${state.typeId === String(c.type_id) ? 'active' : ''}" data-type="${esc(c.type_id)}">${esc(c.name)}</button>`
          )
        ].join('')
      : ''

    const filterBar = `
      <div class="filter-bar">
        <select class="btn" id="filterArea">
          <option value="">全部地区</option>
          ${filters.areas.map((a) => `<option value="${esc(a)}" ${state.area === a ? 'selected' : ''}>${esc(a)}</option>`).join('')}
        </select>
        <select class="btn" id="filterYear">
          <option value="">全部年份</option>
          ${filters.years.map((y) => `<option value="${esc(y)}" ${state.year === y ? 'selected' : ''}>${esc(y)}</option>`).join('')}
        </select>
        <select class="btn" id="filterScore">
          <option value="">不限评分</option>
          <option value="7" ${state.score === '7' ? 'selected' : ''}>7 分以上</option>
          <option value="8" ${state.score === '8' ? 'selected' : ''}>8 分以上</option>
          <option value="9" ${state.score === '9' ? 'selected' : ''}>9 分以上</option>
        </select>
        <select class="btn" id="filterSort">
          <option value="" ${state.sort === '' ? 'selected' : ''}>最新入库</option>
          <option value="score" ${state.sort === 'score' ? 'selected' : ''}>评分最高</option>
          <option value="year" ${state.sort === 'year' ? 'selected' : ''}>年份最新</option>
        </select>
      </div>`

    $view.innerHTML = `
      <div class="cat-bar source-bar">${sourceChips}</div>
      ${catChips ? `<div class="cat-bar">${catChips}</div>` : ''}
      ${filterBar}
      ${list.items.length ? `<div class="grid">${list.items.map(posterCard).join('')}</div>` : emptyRow('库内暂无影片，先到「源管理」添加并采集')}
      ${pagerHtml(list.page, list.size, list.total)}
    `

    bindFilterBarEvents()
  } catch (e) {
    $view.innerHTML = emptyRow(e.message)
  }
}

/** 横向分类条：鼠标按住拖拽滚动、滚轮横向滚动；拖拽位移后抑制误触点击选中 */
function enableDragScroll(bar) {
  let startX = 0
  let startScroll = 0
  let dragging = false
  let moved = false

  bar.addEventListener('pointerdown', (e) => {
    if (e.pointerType !== 'mouse') return
    dragging = true
    moved = false
    startX = e.clientX
    startScroll = bar.scrollLeft
    bar.classList.add('grabbing')
  })
  bar.addEventListener('pointermove', (e) => {
    if (!dragging) return
    const dx = e.clientX - startX
    if (Math.abs(dx) > 4) moved = true
    bar.scrollLeft = startScroll - dx
  })
  const endDrag = () => {
    dragging = false
    bar.classList.remove('grabbing')
  }
  bar.addEventListener('pointerup', endDrag)
  bar.addEventListener('pointercancel', endDrag)
  bar.addEventListener('pointerleave', endDrag)

  bar.addEventListener(
    'click',
    (e) => {
      if (moved) {
        e.stopPropagation()
        e.preventDefault()
        moved = false
      }
    },
    true
  )

  bar.addEventListener(
    'wheel',
    (e) => {
      if (e.deltaY === 0) return
      e.preventDefault()
      bar.scrollLeft += e.deltaY
    },
    { passive: false }
  )
}

function bindFilterBarEvents() {
  const map = { filterArea: 'area', filterYear: 'year', filterScore: 'score', filterSort: 'sort' }
  for (const [id, key] of Object.entries(map)) {
    const el = document.getElementById(id)
    if (!el) continue
    el.onchange = () => {
      state[key] = el.value
      state.page = 1
      saveView()
      renderHome()
    }
  }
  $view.querySelectorAll('.cat-bar').forEach(enableDragScroll)
}

// ---------- 搜索 ----------
async function renderSearch(wd) {
  $view.innerHTML = loadingRow()
  try {
    const params = new URLSearchParams()
    if (wd) params.set('wd', wd)
    if (state.sourceId) params.set('sourceId', state.sourceId)
    if (state.area) params.set('area', state.area)
    if (state.year) params.set('year', state.year)
    if (state.score) params.set('score', state.score)
    if (state.sort) params.set('sort', state.sort)
    params.set('page', String(state.page))
    params.set('size', String(PAGE_SIZE))
    const list = await api('/api/videos?' + params.toString())

    let scopeText = ''
    if (state.sourceId) {
      const sources = await api('/api/sources')
      const s = sources.items.find((x) => String(x.id) === state.sourceId)
      scopeText = s ? ` · 仅「${esc(s.name)}」` : ''
    }
    $view.innerHTML = `
      <h2 style="font-size:16px;margin:4px 0 14px">搜索「${esc(wd)}」${scopeText} · 共 ${list.total} 部</h2>
      ${list.items.length ? `<div class="grid">${list.items.map(posterCard).join('')}</div>` : emptyRow('没有找到匹配的影片')}
      ${pagerHtml(list.page, list.size, list.total)}
    `
  } catch (e) {
    $view.innerHTML = emptyRow(e.message)
  }
}

// ---------- 详情 ----------
function epLabel(name) {
  const m = /(\d+)/.exec(name || '')
  return m ? m[1].padStart(2, '0') : name
}

async function renderDetail(id) {
  $view.innerHTML = loadingRow()
  try {
    const data = await api('/api/videos/' + id)
    const detail = data.item
    state.detail = detail
    state.activeLine = 0
    state.activeEp = 0
    state.epPage = 0

    // 续播：定位到历史记录里的线路 / 集
    const hist = getHist().find((h) => h.id === id)
    if (hist) {
      const li = detail.lines.findIndex((l) => l.name === hist.lineName)
      if (li >= 0) {
        state.activeLine = li
        const ei = detail.lines[li].episodes.findIndex((e) => e.name === hist.epName)
        if (ei >= 0) state.activeEp = ei
      }
    }

    const v = detail.video
    const meta = [v.year, v.area, v.lang, v.score && v.score + '分'].filter(Boolean).join(' · ')
    const fav = isFav(id)

    $view.innerHTML = `
      <button class="btn back" id="backBtn">← 返回</button>
      <div class="detail">
        <div class="stage">
          <div class="player card"><video controls playsinline class="player-video"></video></div>
          <aside class="ep-panel card">
            <header class="ep-head">
              <div class="ep-title">选集</div>
              <div class="ep-nav">
                <button class="ep-nav-btn" id="epPrev" ${state.epPage <= 0 ? 'disabled' : ''}>‹</button>
                <span class="ep-range" id="epRange"></span>
                <button class="ep-nav-btn" id="epNext" ${state.epPage >= totalPages() - 1 ? 'disabled' : ''}>›</button>
              </div>
            </header>
            <div class="ep-grid" id="epGrid"></div>
          </aside>
        </div>

        <div class="action-bar">
          <div class="line-tabs" id="lineTabs"></div>
          <div class="actions">
            <button class="btn" id="dlPageBtn" type="button">⬇ 本页选集</button>
            <button class="btn btn-primary" id="dlEpBtn" type="button">⬇ 下载本集</button>
            <button class="btn ${fav ? 'btn-primary' : ''}" id="favBtn">${fav ? '♥ 已收藏' : '♡ 收藏'}</button>
          </div>
        </div>

        <div class="info card">
          ${v.pic ? `<img class="info-pic" src="${coverUrl(v.pic)}" alt="" loading="lazy" onerror="this.style.display='none'">` : ''}
          <div class="info-body">
            <h1 class="title">${esc(v.name)}</h1>
            ${meta ? `<p class="meta">${esc(meta)}</p>` : ''}
            ${v.actors ? `<p class="hint">主演：${esc(v.actors)}</p>` : ''}
            ${v.intro ? `<p class="intro" id="intro">${esc(v.intro)}</p>` : ''}
          </div>
        </div>

        ${!detail.lines.length ? emptyRow('该影片没有可播放的线路') : ''}
      </div>
    `

    bindDetailEvents()
    renderLineTabs()
    renderEpGrid()
    if (detail.lines.length) {
      playEpisode(state.activeLine, state.activeEp)
    }
  } catch (e) {
    $view.innerHTML = emptyRow(e.message)
  }
}

function totalPages() {
  const eps = state.detail?.lines[state.activeLine]?.episodes ?? []
  return Math.max(1, Math.ceil(eps.length / EP_SIZE))
}

function renderLineTabs() {
  const box = document.getElementById('lineTabs')
  if (!box) return
  box.innerHTML = state.detail.lines
    .map(
      (l, i) =>
        `<button class="chip ${state.activeLine === i ? 'active' : ''}" data-line="${i}">${esc(l.name)}</button>`
    )
    .join('')
}

function renderEpGrid() {
  const grid = document.getElementById('epGrid')
  const range = document.getElementById('epRange')
  if (!grid) return
  const eps = state.detail.lines[state.activeLine]?.episodes ?? []
  const start = state.epPage * EP_SIZE
  const pageEps = eps.slice(start, start + EP_SIZE).map((ep, i) => ({ ep, idx: start + i }))
  grid.innerHTML = pageEps.length
    ? pageEps
        .map(
          ({ ep, idx }) =>
            `<button class="ep ${state.activeEp === idx ? 'active' : ''}" data-ep="${idx}"><span>${esc(epLabel(ep.name))}</span></button>`
        )
        .join('')
    : emptyRow('暂无选集')
  if (range) range.textContent = `${state.epPage + 1}/${totalPages()}`
  const prev = document.getElementById('epPrev')
  const next = document.getElementById('epNext')
  if (prev) prev.disabled = state.epPage <= 0
  if (next) next.disabled = state.epPage >= totalPages() - 1
  const dlPageBtn = document.getElementById('dlPageBtn')
  if (dlPageBtn) dlPageBtn.textContent = `⬇ 本页 ${pageEps.length} 集`
}

function playEpisode(lineIdx, epIdx) {
  const line = state.detail?.lines[lineIdx]
  const ep = line?.episodes[epIdx]
  if (!line || !ep) return
  state.activeLine = lineIdx
  state.activeEp = epIdx
  state.epPage = Math.floor(epIdx / EP_SIZE)
  destroyPlayer()

  const video = document.querySelector('.player-video')
  if (!video) return
  const raw = ep.url || ''
  const isM3u8 = /\.m3u8(\?|#|$)/i.test(raw)
  // m3u8 清单与分片走本机同源代理，绕开采集站 CORS 与防盗链；直链视频直接加载
  const proxied = '/proxy?src=' + encodeURIComponent(raw)

  if (isM3u8) {
    if (window.Hls && Hls.isSupported()) {
      state.hls = new Hls({
        // 预缓冲加长到 90 秒、上限 200MB，快进/倍速切换时不易卡顿；已播片段保留 30 秒回看
        maxBufferLength: 90,
        maxBufferSize: 200 * 1000 * 1000,
        backBufferLength: 30
      })
      state.hls.loadSource(proxied)
      state.hls.attachMedia(video)
      state.hls.on(Hls.Events.MANIFEST_PARSED, () => video.play().catch(() => {}))
      state.hls.on(Hls.Events.ERROR, (_evt, data) => {
        if (data.fatal) toast('播放加载失败：' + (data.details || data.type))
      })
    } else if (video.canPlayType('application/vnd.apple.mpegurl')) {
      video.src = proxied
      video.play().catch(() => {})
    }
  } else {
    video.src = raw
    video.play().catch(() => {})
  }
  video.onerror = () => toast('播放加载失败')
  video.onended = () => {
    const cur = state.detail.lines[state.activeLine]
    if (cur && state.activeEp < cur.episodes.length - 1) {
      playEpisode(state.activeLine, state.activeEp + 1)
    }
  }

  const v = state.detail.video
  pushHistory({
    id: v.id,
    name: v.name,
    pic: v.pic,
    remarks: v.remarks,
    lineName: line.name,
    epName: ep.name
  })

  renderLineTabs()
  renderEpGrid()
  refreshDlBtn()
}

// ---------- 下载接入 ----------
function currentEp() {
  const line = state.detail?.lines[state.activeLine]
  const ep = line?.episodes[state.activeEp]
  return line && ep ? { line, ep } : null
}

function refreshDlBtn() {
  const v = state.detail?.video
  const cur = currentEp()
  const btn = document.getElementById('dlEpBtn')
  if (!btn || !v || !cur) return
  const t = DL.findTask(v.name, cur.ep.name)
  if (!t) {
    btn.textContent = '⬇ 下载本集'
    btn.disabled = false
  } else if (t.status === 'running') {
    btn.textContent = `下载中 ${DL.progressOf(t)}% · ${DL.formatSpeed(t.speed)}`
    btn.disabled = true
  } else if (t.status === 'pending') {
    btn.textContent = '排队中'
    btn.disabled = true
  } else if (t.status === 'done') {
    btn.textContent = '✓ 已下载'
    btn.disabled = false
  } else if (t.status === 'paused') {
    btn.textContent = '已暂停'
    btn.disabled = false
  } else {
    btn.textContent = '重试下载'
    btn.disabled = false
  }
}

function enqueueCurrentEp() {
  const v = state.detail?.video
  const cur = currentEp()
  if (!v || !cur) return
  DL.enqueue([{ dramaName: v.name, epName: cur.ep.name, lineName: cur.line.name, url: cur.ep.url }])
  DL.togglePanel(true)
}

function enqueuePage() {
  const v = state.detail?.video
  const line = state.detail?.lines[state.activeLine]
  if (!v || !line) return
  const start = state.epPage * EP_SIZE
  const pageEps = line.episodes.slice(start, start + EP_SIZE)
  const added = DL.enqueue(
    pageEps.map((ep) => ({ dramaName: v.name, epName: ep.name, lineName: line.name, url: ep.url }))
  )
  DL.togglePanel(true)
  toast(added ? `已加入 ${added} 集下载` : '本页已在下载队列')
}

function bindDetailEvents() {
  const back = document.getElementById('backBtn')
  if (back) back.onclick = () => history.back()

  const intro = document.getElementById('intro')
  if (intro) intro.onclick = () => intro.classList.toggle('open')

  const favBtn = document.getElementById('favBtn')
  if (favBtn) {
    favBtn.onclick = () => {
      const v = state.detail.video
      const fav = toggleFav({ id: v.id, name: v.name, pic: v.pic, remarks: v.remarks })
      favBtn.classList.toggle('btn-primary', fav)
      favBtn.textContent = fav ? '♥ 已收藏' : '♡ 收藏'
    }
  }

  const dlEpBtn = document.getElementById('dlEpBtn')
  if (dlEpBtn) dlEpBtn.onclick = enqueueCurrentEp
  const dlPageBtn = document.getElementById('dlPageBtn')
  if (dlPageBtn) dlPageBtn.onclick = enqueuePage

  const lineTabs = document.getElementById('lineTabs')
  if (lineTabs) {
    lineTabs.onclick = (e) => {
      const btn = e.target.closest('[data-line]')
      if (!btn) return
      playEpisode(Number(btn.dataset.line), 0)
    }
  }

  const epGrid = document.getElementById('epGrid')
  if (epGrid) {
    epGrid.onclick = (e) => {
      const btn = e.target.closest('[data-ep]')
      if (!btn) return
      playEpisode(state.activeLine, Number(btn.dataset.ep))
    }
  }

  const prev = document.getElementById('epPrev')
  const next = document.getElementById('epNext')
  if (prev) prev.onclick = () => {
    state.epPage = Math.max(0, state.epPage - 1)
    renderEpGrid()
  }
  if (next) next.onclick = () => {
    state.epPage = Math.min(totalPages() - 1, state.epPage + 1)
    renderEpGrid()
  }
}

// ---------- 源管理 ----------
function closeMapModal() {
  const old = document.getElementById('mapModal')
  if (old) old.remove()
}

async function openMapModal(id) {
  closeMapModal()
  const mask = document.createElement('div')
  mask.className = 'modal-mask'
  mask.id = 'mapModal'
  mask.innerHTML = `
    <div class="modal-card modal-card--lg" role="dialog" aria-modal="true">
      <div class="modal-head">
        <h3>分类映射</h3>
        <button class="modal-x" type="button" data-close aria-label="关闭">×</button>
      </div>
      <div class="modal-body">
        <div class="modal-field">
          <span class="modal-label">勾选入库；归入同一分类名即归并为一类；取消勾选或留空则该分类不入库。映射会保存在本地库，重新采集不丢失。</span>
          <div class="map-list" id="mapList"><span class="hint">加载分类…</span></div>
        </div>
        <div class="modal-actions">
          <button class="btn" type="button" data-close>取消</button>
          <button class="btn btn-primary" id="mapSubmit" type="button">保存映射</button>
        </div>
      </div>
    </div>`
  document.body.appendChild(mask)

  let items = []
  try {
    const data = await api('/api/sources/' + id + '/mappings')
    items = data.items || []
  } catch {
    items = []
  }

  const list = document.getElementById('mapList')
  if (!list) return
  if (!items.length) {
    list.innerHTML = '<span class="hint">该源暂无分类</span>'
  } else {
    list.innerHTML = items
      .map(
        (c) => `
      <div class="map-row" data-tid="${esc(c.typeId)}">
        <label class="map-check-wrap"><input type="checkbox" class="map-check" ${c.target !== '' ? 'checked' : ''}></label>
        <span class="map-up">${esc(c.name)}</span>
        <input class="map-name" type="text" placeholder="归入分类名" value="${esc(c.target || c.name)}">
      </div>`
      )
      .join('')
  }

  const onKey = (e) => {
    if (e.key === 'Escape') close()
  }
  const close = () => {
    document.removeEventListener('keydown', onKey)
    closeMapModal()
  }
  document.addEventListener('keydown', onKey)
  mask.addEventListener('click', (e) => {
    if (e.target === mask || e.target.closest('[data-close]')) close()
  })

  document.getElementById('mapSubmit').onclick = async () => {
    const rows = [...list.querySelectorAll('.map-row')]
    const mappings = rows.map((row) => {
      const checked = row.querySelector('.map-check').checked
      const name = row.querySelector('.map-name').value.trim()
      return { typeId: row.dataset.tid, target: checked && name ? name : '' }
    })
    const submitBtn = document.getElementById('mapSubmit')
    submitBtn.disabled = true
    try {
      await api('/api/sources/' + id + '/mappings', { method: 'PUT', body: JSON.stringify({ mappings }) })
      close()
      toast('分类映射已保存，下次采集生效')
      renderSources()
    } catch (err) {
      toast(err.message)
      submitBtn.disabled = false
    }
  }
}

function closeAddSourceModal() {
  const old = document.getElementById('addSourceModal')
  if (old) old.remove()
}

function openAddSourceModal() {
  closeAddSourceModal()
  const mask = document.createElement('div')
  mask.className = 'modal-mask'
  mask.id = 'addSourceModal'
  mask.innerHTML = `
    <div class="modal-card" role="dialog" aria-modal="true">
      <div class="modal-head">
        <h3>添加采集源</h3>
        <button class="modal-x" type="button" data-close aria-label="关闭">×</button>
      </div>
      <div class="modal-body">
        <form id="addSourceForm">
          <label class="modal-field">
            <span class="modal-label">源名称（可选）</span>
            <input id="addSrcName" type="text" placeholder="如 最大资源网" autocomplete="off">
          </label>
          <label class="modal-field">
            <span class="modal-label">源地址</span>
            <input id="addSrcUrl" type="url" placeholder="https://example.com/api.php/provide/vod" autocomplete="off">
          </label>
          <div class="modal-actions">
            <button class="btn" type="button" data-close>取消</button>
            <button class="btn btn-primary" type="submit">保存</button>
          </div>
        </form>

        <div class="modal-divider">批量导入</div>

        <div class="bulk-import">
          <label class="modal-field">
            <span class="modal-label">远程清单地址（可选）</span>
            <input id="importUrl" type="url" placeholder="https://…/源集合.json" autocomplete="off">
          </label>
          <label class="modal-field">
            <span class="modal-label">或粘贴源集合 JSON</span>
            <textarea id="importJson" rows="4" placeholder='[{"name":"示例","url":"https://..."}]'></textarea>
          </label>
          <div class="modal-actions">
            <button class="btn btn-primary" type="button" id="importBtn">导入源</button>
          </div>
          <div class="collect-result" id="importResult" hidden></div>
        </div>
      </div>
    </div>`
  document.body.appendChild(mask)

  const onKey = (e) => {
    if (e.key === 'Escape') close()
  }
  const close = () => {
    document.removeEventListener('keydown', onKey)
    closeAddSourceModal()
  }
  document.addEventListener('keydown', onKey)
  mask.addEventListener('click', (e) => {
    if (e.target === mask || e.target.closest('[data-close]')) close()
  })

  const form = document.getElementById('addSourceForm')
  form.onsubmit = async (e) => {
    e.preventDefault()
    const name = document.getElementById('addSrcName').value.trim()
    const url = document.getElementById('addSrcUrl').value.trim()
    if (!url) return toast('请填写源地址')
    const submitBtn = form.querySelector('[type=submit]')
    submitBtn.disabled = true
    try {
      await api('/api/sources', { method: 'POST', body: JSON.stringify({ name, url }) })
      close()
      toast('已添加，可开始采集')
      renderSources()
    } catch (err) {
      toast(err.message)
      submitBtn.disabled = false
    }
  }

  const importBtn = document.getElementById('importBtn')
  const box = document.getElementById('importResult')
  importBtn.onclick = async () => {
    const remoteUrl = document.getElementById('importUrl').value.trim()
    const json = document.getElementById('importJson').value.trim()
    if (!remoteUrl && !json) return toast('请填写远程清单地址或粘贴 JSON')
    let body
    try {
      body = remoteUrl ? { remoteUrl } : { items: JSON.parse(json) }
    } catch {
      return toast('JSON 格式有误')
    }
    box.hidden = false
    box.innerHTML = '<span class="spinner" style="display:inline-block"></span> 导入中…'
    importBtn.disabled = true
    try {
      const data = await api('/api/sources/import', { method: 'POST', body: JSON.stringify(body) })
      const r = data.result
      box.innerHTML = `解析 ${data.total} 个 · 新增 ${r.added} · 更新 ${r.updated} · 跳过 ${r.skipped}`
      toast('导入完成')
      renderSources()
    } catch (err) {
      box.innerHTML = `<div class="err">${esc(err.message)}</div>`
    } finally {
      importBtn.disabled = false
    }
  }

  document.getElementById('addSrcUrl').focus()
}

async function renderSources() {
  // 正在内联编辑 / 输入时，跳过本轮整页重建，避免销毁输入框、丢失已输入内容
  if (sourceViewInteracting()) { scheduleSourcePoll(); return }
  try {
    const [data, health] = await Promise.all([api('/api/sources'), api('/api/health')])
    const sources = data.items
    const stat = health.stats

    // 取数期间用户可能开始编辑，渲染前再守一次
    if (sourceViewInteracting()) { scheduleSourcePoll(); return }

    $view.innerHTML = `
      <div class="sources-wrap">
        <div class="sources-head">
          <h2 class="sources-title">采集源</h2>
          <button class="btn btn-primary" id="addSourceBtn" type="button">＋ 添加源</button>
        </div>
        <div class="stat-row card">
          <div class="stat-item"><div class="num">${stat.sources}</div><div class="label">采集源</div></div>
          <div class="stat-item"><div class="num">${stat.videos}</div><div class="label">影片</div></div>
          <div class="stat-item"><div class="num">${stat.episodes}</div><div class="label">选集</div></div>
          <div class="stat-item"><div class="num">${fmtSize(stat.dbSizeBytes)}</div><div class="label">库体积</div></div>
        </div>
        <div class="source-list" id="sourceList"></div>
      </div>
    `

    const list = document.getElementById('sourceList')
    if (!sources.length) {
      list.innerHTML = emptyRow('还没有采集源，添加后可手动采集入库')
    } else {
      list.innerHTML = sources.map(sourceCard).join('')
    }

    document.getElementById('addSourceBtn').onclick = openAddSourceModal

    bindSourceListEvents()

    // 仍有采集中的源：3 秒后回到本页则轮询刷新；切走则不打扰
    if (sources.some((s) => s.status === 'running')) scheduleSourcePoll()
    else clearSourcePoll()
  } catch (e) {
    $view.innerHTML = emptyRow(e.message)
  }
}

function sourceCard(s) {
  const running = s.status === 'running'
  const statusText =
    s.status === 'ok' ? '采集成功' : s.status === 'error' ? '采集失败' : running ? '采集中…' : '待采集'
  const statusChip = running
    ? `<span class="chip chip-running"><span class="spinner" style="display:inline-block"></span> ${esc(statusText)}</span>`
    : `<span class="chip">${esc(statusText)}</span>`
  return `<div class="source-card card" data-id="${s.id}">
    <div class="source-top">
      <div class="source-title-wrap">
        <span class="source-name">${esc(s.name)}</span>
        ${statusChip}
      </div>
      <div class="source-actions">
        <select id="days-${s.id}" class="btn" title="采集时间范围" ${running ? 'disabled' : ''}>
          <option value="1">近 1 天</option>
          <option value="3">近 3 天</option>
          <option value="7" selected>近 7 天</option>
          <option value="30">近 30 天</option>
          <option value="0">全部</option>
        </select>
        <button class="btn" data-edit="${s.id}" ${running ? 'disabled' : ''}>修改</button>
        <button class="btn" data-map="${s.id}" title="分类归并 / 是否入库" ${running ? 'disabled' : ''}>分类映射</button>
        <button class="btn btn-primary" data-collect="${s.id}" ${running ? 'disabled' : ''}>${running ? '采集中' : '开始采集'}</button>
        <button class="btn" data-clear="${s.id}" title="清空该源采集的影片 / 选集 / 分类，保留源配置" ${running ? 'disabled' : ''}>清数据</button>
        <button class="btn btn-danger" data-del="${s.id}" ${running ? 'disabled' : ''}>删除源</button>
      </div>
    </div>
    <div class="source-url">${esc(s.url)}</div>
    <div class="source-meta">
      <span>最近同步：${timeAgo(s.last_sync_at)}</span>
      <span>${s.videos} 部 · ${s.episodes} 集 · 记录 ${fmtSize(s.recordBytes)}</span>
      ${s.message ? `<span class="warn">${esc(s.message)}</span>` : ''}
    </div>
    <div class="source-edit" hidden>
      <input id="edit-name-${s.id}" type="text" placeholder="源名称" value="${esc(s.name)}" autocomplete="off">
      <input id="edit-url-${s.id}" type="url" placeholder="采集源地址" value="${esc(s.url)}" autocomplete="off">
      <div class="source-actions">
        <button class="btn btn-primary" data-save="${s.id}">保存</button>
        <button class="btn btn" data-cancel="${s.id}">取消</button>
      </div>
    </div>
    <div class="collect-result" id="result-${s.id}" hidden></div>
  </div>`
}

function bindSourceListEvents() {
  const list = document.getElementById('sourceList')
  if (!list) return
  list.onclick = async (e) => {
    const collectBtn = e.target.closest('[data-collect]')
    const mapBtn = e.target.closest('[data-map]')
    const delBtn = e.target.closest('[data-del]')
    const clearBtn = e.target.closest('[data-clear]')
    const editBtn = e.target.closest('[data-edit]')
    const saveBtn = e.target.closest('[data-save]')
    const cancelBtn = e.target.closest('[data-cancel]')

    if (editBtn) {
      const card = editBtn.closest('.source-card')
      const box = card.querySelector('.source-edit')
      if (box) box.hidden = false
      return
    }

    if (cancelBtn) {
      const card = cancelBtn.closest('.source-card')
      const box = card.querySelector('.source-edit')
      if (box) box.hidden = true
      return
    }

    if (saveBtn) {
      const id = Number(saveBtn.dataset.save)
      const name = document.getElementById('edit-name-' + id).value.trim()
      const url = document.getElementById('edit-url-' + id).value.trim()
      if (!url) return toast('请填写源地址')
      try {
        await api('/api/sources/' + id, { method: 'PUT', body: JSON.stringify({ name, url }) })
        toast('已保存')
        renderSources()
      } catch (err) {
        toast(err.message)
      }
      return
    }

    if (mapBtn) {
      openMapModal(Number(mapBtn.dataset.map))
      return
    }

    if (collectBtn) {
      const card = collectBtn.closest('.source-card')
      const id = Number(collectBtn.dataset.collect)
      const days = Number(card?.querySelector('#days-' + id)?.value ?? 7)
      collectBtn.disabled = true
      try {
        await api('/api/collect', { method: 'POST', body: JSON.stringify({ sourceId: id, days, maxPages: 0 }) })
        toast('已开始采集')
        renderSources()
      } catch (err) {
        toast(err.message)
        collectBtn.disabled = false
      }
      return
    }

    if (clearBtn) {
      const id = Number(clearBtn.dataset.clear)
      if (!confirm('清空该源采集的影片、选集与分类，保留源配置；此操作不可恢复，确认继续？')) return
      try {
        await api('/api/sources/' + id + '/clear-data', { method: 'POST' })
        toast('已清空该源采集数据')
        renderSources()
      } catch (err) {
        toast(err.message)
      }
      return
    }

    if (delBtn) {
      const id = Number(delBtn.dataset.del)
      if (!confirm('删除该源将同时清除其下影片与选集，确认删除？')) return
      try {
        await api('/api/sources/' + id, { method: 'DELETE' })
        toast('已删除')
        renderSources()
      } catch (err) {
        toast(err.message)
      }
    }
  }
}

// ---------- 观影记录 ----------
function renderShelf() {
  const favs = getFavs()
  const hist = getHist()

  const shelfItem = (item) => `
    <a class="shelf-item card" href="/detail/${item.id}">
      ${item.pic ? `<img src="${coverUrl(item.pic)}" alt="" loading="lazy" onerror="this.style.display='none'">` : ''}
      <div class="shelf-item-body">
        <div class="shelf-item-name">${esc(item.name)}</div>
        <div class="shelf-item-sub">${[item.epName, item.lineName, item.remarks].filter(Boolean).map(esc).join(' · ')}</div>
      </div>
    </a>`

  $view.innerHTML = `
    <h1 class="shelf-page-title">观影记录</h1>
    <div class="shelf-section">
      <h2>我的收藏</h2>
      <div class="shelf-list">${favs.length ? favs.map(shelfItem).join('') : emptyRow('还没有收藏')}</div>
    </div>
    <div class="shelf-section">
      <h2>播放历史 ${hist.length ? `<button class="btn btn-ghost" id="clearHist" style="font-size:12px">清空历史</button>` : ''}</h2>
      <div class="shelf-list">${hist.length ? hist.map(shelfItem).join('') : emptyRow('暂无播放历史')}</div>
    </div>
  `

  const clear = document.getElementById('clearHist')
  if (clear) {
    clear.onclick = () => {
      if (!confirm('清空全部播放历史？')) return
      clearHist()
      renderShelf()
    }
  }
}

// ---------- 设置 / 存储管理 ----------
function localStorageBytes() {
  let bytes = 0
  for (let i = 0; i < localStorage.length; i++) {
    const k = localStorage.key(i)
    if (k) bytes += (localStorage.getItem(k) || '').length + k.length
  }
  return bytes * 2
}

async function renderSettings() {
  $view.innerHTML = loadingRow()
  let stat = { sources: 0, videos: 0, episodes: 0, dbSizeBytes: 0 }
  let downloadDir = ''
  try {
    const health = await api('/api/health')
    stat = health.stats
  } catch (e) {
    $view.innerHTML = emptyRow(e.message)
    return
  }
  try {
    const dir = await api('/api/downloads/dir')
    downloadDir = dir.dir || ''
  } catch {
    downloadDir = ''
  }
  let dataDir = ''
  try {
    const dd = await api('/api/data-dir')
    dataDir = dd.dir || ''
  } catch {
    dataDir = ''
  }
  const favCount = getFavs().length
  const histCount = getHist().length
  const lsBytes = localStorageBytes()
  let persisted = false
  try {
    persisted = await navigator.storage.persisted()
  } catch {
    persisted = false
  }

  $view.innerHTML = `
    <div class="settings card">
      <div class="setting-head">
        <h2>本地存储</h2>
        <div class="actions">
          <button class="btn" id="resetPrefs">重置页面偏好</button>
          <button class="btn btn-danger" id="resetDb">清空采集库</button>
        </div>
      </div>

      <div class="persist-row">
        <span class="hint">持久化存储</span>
        <span class="tag ${persisted ? 'on' : ''}">${persisted ? '已锁定' : '未锁定'}</span>
        ${persisted ? '' : '<button class="btn btn-ghost sm" id="persistBtn">请求锁定</button>'}
      </div>

      <ul class="usage">
        <li>
          <div class="usage-main">
            <div class="usage-name">本地采集库 <span class="tag">SQLite</span></div>
            <div class="hint">采集源、影片与选集记录，存于本机后端</div>
          </div>
          <div class="usage-right">
            <span class="usage-size">${stat.sources} 源 · ${stat.videos} 部 · ${stat.episodes} 集 · ${fmtSize(stat.dbSizeBytes)}</span>
          </div>
        </li>
        <li>
          <div class="usage-main">
            <div class="usage-name">数据目录 <span class="tag">库 / 封面 / 已下载</span></div>
            <div class="hint">数据库、封面缓存与已下载视频存放位置，可迁到其他盘；切换后需重启生效</div>
          </div>
          <div class="usage-right">
            <span class="usage-size usage-path">${esc(dataDir)}</span>
            ${
              window.desktop
                ? `<button class="btn btn-ghost sm" id="dataDirOpenBtn">打开</button><button class="btn btn-ghost sm" id="dataDirChooseBtn">迁移到…</button>`
                : '<span class="hint">桌面端可修改</span>'
            }
          </div>
        </li>
        <li>
          <div class="usage-main">
            <div class="usage-name">下载目录 <span class="tag">本地落盘</span></div>
            <div class="hint">下载的视频直接保存到该目录，可自定义位置</div>
          </div>
          <div class="usage-right">
            <span class="usage-size usage-path">${esc(downloadDir)}</span>
            ${
              window.desktop
                ? `<button class="btn btn-ghost sm" id="dirOpenBtn">打开</button><button class="btn btn-ghost sm" id="dirChooseBtn">选择目录</button>`
                : '<span class="hint">桌面端可选择目录</span>'
            }
          </div>
        </li>
        <li>
          <div class="usage-main">
            <div class="usage-name">我的收藏 <span class="tag">localStorage</span></div>
            <div class="hint">手动标记收藏的影片</div>
          </div>
          <div class="usage-right">
            <span class="usage-size">${favCount} 条</span>
            <button class="btn btn-ghost sm" id="clearFavs">清除</button>
          </div>
        </li>
        <li>
          <div class="usage-main">
            <div class="usage-name">播放历史 <span class="tag">localStorage</span></div>
            <div class="hint">最近播放的影片与集数</div>
          </div>
          <div class="usage-right">
            <span class="usage-size">${histCount} 条</span>
            <button class="btn btn-ghost sm" id="clearHistBtn">清除</button>
          </div>
        </li>
        <li>
          <div class="usage-main">
            <div class="usage-name">页面偏好 <span class="tag">localStorage</span></div>
            <div class="hint">当前源、分类、地区、年份、评分与排序选择</div>
          </div>
          <div class="usage-right">
            <span class="usage-size">${fmtSize(lsBytes)}</span>
          </div>
        </li>
      </ul>

      <p class="setting-desc hint">
        封面海报直连远程源图床；媒体流不落本地库。
        「清空采集库」会删除全部源、影片与选集，不可恢复；收藏与历史仅存当前浏览器，换浏览器 / 设备不同步。
      </p>
      <p class="gh-desc">
        <a class="gh-link" href="${GITHUB_URL}" target="_blank" rel="noopener noreferrer">项目源码 · GitHub</a>
      </p>
    </div>
  `

  const clearFavs = document.getElementById('clearFavs')
  if (clearFavs) {
    clearFavs.onclick = () => {
      saveStore(FAV_KEY, [])
      toast('已清空收藏')
      renderSettings()
    }
  }
  const clearHistBtn = document.getElementById('clearHistBtn')
  if (clearHistBtn) {
    clearHistBtn.onclick = () => {
      clearHist()
      toast('已清空播放历史')
      renderSettings()
    }
  }
  const resetPrefs = document.getElementById('resetPrefs')
  if (resetPrefs) {
    resetPrefs.onclick = () => {
      saveStore(VIEW_KEY, {})
      state.sourceId = ''
      state.typeId = ''
      state.area = ''
      state.year = ''
      state.score = ''
      state.sort = ''
      state.page = 1
      toast('已重置页面偏好')
      renderSettings()
    }
  }
  const resetDb = document.getElementById('resetDb')
  if (resetDb) {
    resetDb.onclick = async () => {
      if (!confirm('将清空全部采集源、影片与选集，且不可恢复，确认继续？')) return
      try {
        await api('/api/reset-db', { method: 'POST' })
        toast('采集库已清空')
        renderSettings()
      } catch (err) {
        toast(err.message)
      }
    }
  }
  const persistBtn = document.getElementById('persistBtn')
  if (persistBtn) {
    persistBtn.onclick = async () => {
      try {
        await navigator.storage.persist()
        renderSettings()
      } catch {
        toast('当前环境不支持持久化锁定')
      }
    }
  }

  const dirOpenBtn = document.getElementById('dirOpenBtn')
  if (dirOpenBtn) dirOpenBtn.onclick = () => window.desktop?.openDownloadDir()
  const dirChooseBtn = document.getElementById('dirChooseBtn')
  if (dirChooseBtn) {
    dirChooseBtn.onclick = async () => {
      const dir = await window.desktop?.pickDownloadDir()
      if (!dir) return
      try {
        await api('/api/downloads/dir', { method: 'PUT', body: JSON.stringify({ dir }) })
        toast('下载目录已更新')
        renderSettings()
      } catch (err) {
        toast(err.message)
      }
    }
  }

  const dataDirOpenBtn = document.getElementById('dataDirOpenBtn')
  if (dataDirOpenBtn) dataDirOpenBtn.onclick = () => window.desktop?.openDataDir()
  const dataDirChooseBtn = document.getElementById('dataDirChooseBtn')
  if (dataDirChooseBtn) {
    dataDirChooseBtn.onclick = async () => {
      const res = await window.desktop?.pickDataDir()
      if (!res || res.canceled) return
      if (res.error) {
        toast(res.error)
        return
      }
      toast('数据已迁移到新目录，重启后生效')
      if (confirm('数据已迁移到：\n' + res.dir + '\n\n是否立即重启应用？')) {
        window.desktop?.restartApp()
      }
    }
  }
}

// ---------- 全局事件 ----------
const dlEntry = document.getElementById('dlEntry')
if (dlEntry) dlEntry.onclick = () => DL.togglePanel()

// 下载进度 / 状态变化时刷新详情页按钮文案
DL.listeners.push(() => {
  if (state.detail) refreshDlBtn()
})

document.getElementById('searchForm').onsubmit = (e) => {
  e.preventDefault()
  const wd = document.getElementById('searchInput').value.trim()
  state.page = 1
  navigate('/search' + (wd ? '?wd=' + encodeURIComponent(wd) : ''))
}

// 首页 / 搜索页：分类切换与分页（事件委托）
$view.addEventListener('click', (e) => {
  const srcChip = e.target.closest('[data-source]')
  if (srcChip) {
    state.sourceId = srcChip.dataset.source || ''
    state.typeId = ''
    state.page = 1
    saveView()
    renderHome()
    return
  }
  const chip = e.target.closest('[data-type]')
  if (chip) {
    state.typeId = chip.dataset.type
    state.page = 1
    saveView()
    renderHome()
    return
  }
  const pageBtn = e.target.closest('[data-page]')
  if (pageBtn && !pageBtn.disabled) {
    state.page = Number(pageBtn.dataset.page)
    const { query } = parseRoute()
    if (location.pathname.startsWith('/search')) {
      renderSearch(query.wd || '')
    } else {
      renderHome()
    }
  }
})

// 内部链接走 history 路由，避免整页刷新
document.addEventListener('click', (e) => {
  const a = e.target.closest('a[href^="/"]')
  if (!a) return
  e.preventDefault()
  const href = a.getAttribute('href')
  if (href !== location.pathname + location.search) navigate(href)
})

window.addEventListener('popstate', render)

render()
