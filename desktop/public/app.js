/* 简·影视库 本地端前端：原生 JS + hash 路由，对接本地后端 API */
'use strict'

// ---------- 常量 ----------
const PAGE_SIZE = 24
const EP_SIZE = 24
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

// ---------- 本地书架（收藏 / 历史） ----------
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
      ${v.pic ? `<img src="${esc(v.pic)}" alt="" loading="lazy" onerror="this.style.display='none'">` : ''}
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
  page: 1,
  // 详情
  detail: null,
  activeLine: 0,
  activeEp: 0,
  epPage: 0,
  hls: null
}

function saveView() {
  saveStore(VIEW_KEY, { sourceId: state.sourceId, typeId: state.typeId })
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
  const map = { home: 'home', shelf: 'shelf', admin: 'sources', sources: 'sources' }
  const key = segs[0] || 'home'
  document.querySelectorAll('.nav-link').forEach((a) => {
    a.classList.toggle('active', a.dataset.nav === map[key])
  })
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
  const { segs, query } = parseRoute()
  setNavActive(segs)
  const root = segs[0] || 'home'

  if (root === 'detail') {
    await renderDetail(Number(segs[1]))
  } else if (root === 'search') {
    await renderSearch(query.wd || '')
  } else if (root === 'admin' || root === 'sources') {
    renderSources()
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

    // 恢复的源若已被删除，回退到全部源
    if (state.sourceId && !sourceList.some((s) => String(s.id) === state.sourceId)) {
      state.sourceId = ''
      state.typeId = ''
    }

    // 分类随源走：只有选中具体源时才拉取并展示它自己的分类；全部源下 type_id 跨源不通用，不展示分类条
    const cats = state.sourceId
      ? await api('/api/categories?sourceId=' + encodeURIComponent(state.sourceId))
      : { items: [] }

    // 有效分类：有影片且名称非空；当前选中分类若已失效则回退到全部
    const validCats = cats.items.filter((c) => c.count > 0 && String(c.name || '').trim())
    const validTypeIds = new Set(validCats.map((c) => String(c.type_id)))
    if (state.typeId && !validTypeIds.has(state.typeId)) state.typeId = ''

    saveView()

    const params = new URLSearchParams()
    if (state.typeId) params.set('typeId', state.typeId)
    if (state.sourceId) params.set('sourceId', state.sourceId)
    params.set('page', String(state.page))
    params.set('size', String(PAGE_SIZE))
    const list = await api('/api/videos?' + params.toString())

    const sourceChips = [
      `<button class="chip ${state.sourceId === '' ? 'active' : ''}" data-source="">全部源</button>`,
      ...sourceList.map(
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

    $view.innerHTML = `
      <div class="cat-bar source-bar">${sourceChips}</div>
      ${catChips ? `<div class="cat-bar">${catChips}</div>` : ''}
      ${list.items.length ? `<div class="grid">${list.items.map(posterCard).join('')}</div>` : emptyRow('库内暂无影片，先到「源管理」添加并采集')}
      ${pagerHtml(list.page, list.size, list.total)}
    `
  } catch (e) {
    $view.innerHTML = emptyRow(e.message)
  }
}

// ---------- 搜索 ----------
async function renderSearch(wd) {
  $view.innerHTML = loadingRow()
  try {
    const params = new URLSearchParams()
    if (wd) params.set('wd', wd)
    if (state.sourceId) params.set('sourceId', state.sourceId)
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

function proxyUrl(src) {
  return '/proxy?src=' + encodeURIComponent(src)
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
            <button class="btn ${fav ? 'btn-primary' : ''}" id="favBtn">${fav ? '♥ 已收藏' : '♡ 收藏'}</button>
          </div>
        </div>

        <div class="info card">
          ${v.pic ? `<img class="info-pic" src="${esc(v.pic)}" alt="" onerror="this.style.display='none'">` : ''}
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

  // 直连优先：浏览器直接拉上游，视频流不经过本机代理 / 内网穿透；直连失败再回退同源代理兜底
  let viaProxy = false
  const attach = (url) => {
    destroyPlayer()
    if (isM3u8) {
      if (window.Hls && Hls.isSupported()) {
        state.hls = new Hls()
        state.hls.loadSource(url)
        state.hls.attachMedia(video)
        state.hls.on(Hls.Events.MANIFEST_PARSED, () => video.play().catch(() => {}))
        state.hls.on(Hls.Events.ERROR, (_evt, data) => {
          if (!data.fatal) return
          if (!viaProxy) {
            viaProxy = true
            toast('直连失败，已切换代理线路')
            attach(proxyUrl(raw))
          } else {
            toast('播放加载失败：' + (data.details || data.type))
          }
        })
      } else if (video.canPlayType('application/vnd.apple.mpegurl')) {
        video.src = url
        video.play().catch(() => {})
      }
    } else {
      video.src = url
      video.play().catch(() => {})
    }
    video.onerror = () => {
      if (!viaProxy) {
        viaProxy = true
        toast('直连失败，已切换代理线路')
        attach(proxyUrl(raw))
      }
    }
    video.onended = () => {
      const cur = state.detail.lines[state.activeLine]
      if (cur && state.activeEp < cur.episodes.length - 1) {
        playEpisode(state.activeLine, state.activeEp + 1)
      }
    }
  }
  attach(raw)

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
async function renderSources() {
  $view.innerHTML = loadingRow()
  try {
    const [data, health] = await Promise.all([api('/api/sources'), api('/api/health')])
    const sources = data.items
    const stat = health.stats

    $view.innerHTML = `
      <div class="sources-wrap">
        <div class="stat-row card">
          <div class="stat-item"><div class="num">${stat.sources}</div><div class="label">采集源</div></div>
          <div class="stat-item"><div class="num">${stat.videos}</div><div class="label">影片</div></div>
          <div class="stat-item"><div class="num">${stat.episodes}</div><div class="label">选集</div></div>
          <div class="stat-item"><div class="num">${fmtSize(stat.dbSizeBytes)}</div><div class="label">库体积</div></div>
        </div>
        <form class="source-form card" id="sourceForm">
          <input id="srcName" type="text" placeholder="源名称（可选）" autocomplete="off">
          <input id="srcUrl" type="url" placeholder="采集源地址，如 https://example.com/api.php/provide/vod" autocomplete="off">
          <button class="btn btn-primary" type="submit">添加源</button>
        </form>
        <div class="source-list" id="sourceList"></div>
      </div>
    `

    const list = document.getElementById('sourceList')
    if (!sources.length) {
      list.innerHTML = emptyRow('还没有采集源，添加后可手动采集入库')
    } else {
      list.innerHTML = sources.map(sourceCard).join('')
    }

    document.getElementById('sourceForm').onsubmit = async (e) => {
      e.preventDefault()
      const name = document.getElementById('srcName').value.trim()
      const url = document.getElementById('srcUrl').value.trim()
      if (!url) return toast('请填写源地址')
      try {
        await api('/api/sources', { method: 'POST', body: JSON.stringify({ name, url }) })
        toast('已添加，可开始采集')
        renderSources()
      } catch (err) {
        toast(err.message)
      }
    }

    bindSourceListEvents()
  } catch (e) {
    $view.innerHTML = emptyRow(e.message)
  }
}

function sourceCard(s) {
  const statusText = s.status === 'ok' ? '采集成功' : s.status === 'error' ? '采集失败' : '待采集'
  return `<div class="source-card card" data-id="${s.id}">
    <div class="source-top">
      <div class="source-title-wrap">
        <span class="source-name">${esc(s.name)}</span>
        <span class="chip">${esc(statusText)}</span>
      </div>
      <div class="source-actions">
        <select id="days-${s.id}" class="btn" title="采集时间范围">
          <option value="1">近 1 天</option>
          <option value="3">近 3 天</option>
          <option value="7" selected>近 7 天</option>
          <option value="30">近 30 天</option>
          <option value="0">全部</option>
        </select>
        <button class="btn btn-primary" data-collect="${s.id}">开始采集</button>
        <button class="btn btn-danger" data-del="${s.id}">删除源</button>
      </div>
    </div>
    <div class="source-url">${esc(s.url)}</div>
    <div class="source-meta">
      <span>最近同步：${timeAgo(s.last_sync_at)}</span>
      <span>${s.videos} 部 · ${s.episodes} 集 · 记录 ${fmtSize(s.recordBytes)}</span>
      ${s.message ? `<span class="warn">${esc(s.message)}</span>` : ''}
    </div>
    <div class="collect-result" id="result-${s.id}" hidden></div>
  </div>`
}

function bindSourceListEvents() {
  const list = document.getElementById('sourceList')
  if (!list) return
  list.onclick = async (e) => {
    const collectBtn = e.target.closest('[data-collect]')
    const delBtn = e.target.closest('[data-del]')

    if (collectBtn) {
      const id = Number(collectBtn.dataset.collect)
      const days = Number(document.getElementById('days-' + id).value)
      const box = document.getElementById('result-' + id)
      collectBtn.disabled = true
      box.hidden = false
      box.innerHTML = '<span class="spinner" style="display:inline-block"></span> 采集中…'
      try {
        const data = await api('/api/collect', {
          method: 'POST',
          body: JSON.stringify({ sourceId: id, days, maxPages: 0 })
        })
        const r = data.result
        const st = data.stats
        const errs = (r.errors || []).slice(0, 5)
        const rangeText = days > 0 ? `近 ${days} 天` : '全部'
        box.innerHTML = `
          <div>范围：${rangeText} · 抓取 ${r.pages} 页 · 新增 ${r.videosNew} 部 · 更新 ${r.videosUpdated} 部 · 选集 ${r.episodes} 条 · 跳过过期 ${r.skipped} 部</div>
          <div>库内：影片 ${st.videos} · 选集 ${st.episodes} · 体积 ${fmtSize(st.dbSizeBytes)}</div>
          ${errs.length ? `<div class="err">${errs.map(esc).join('<br>')}</div>` : ''}
        `
        toast('采集完成')
      } catch (err) {
        box.innerHTML = `<div class="err">${esc(err.message)}</div>`
      } finally {
        collectBtn.disabled = false
      }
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

// ---------- 书架 ----------
function renderShelf() {
  const favs = getFavs()
  const hist = getHist()

  const shelfItem = (item) => `
    <a class="shelf-item card" href="/detail/${item.id}">
      ${item.pic ? `<img src="${esc(item.pic)}" alt="" onerror="this.style.display='none'">` : ''}
      <div class="shelf-item-body">
        <div class="shelf-item-name">${esc(item.name)}</div>
        <div class="shelf-item-sub">${[item.epName, item.lineName, item.remarks].filter(Boolean).map(esc).join(' · ')}</div>
      </div>
    </a>`

  $view.innerHTML = `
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

// ---------- 全局事件 ----------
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
