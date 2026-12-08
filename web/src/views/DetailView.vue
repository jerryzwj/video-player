<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import Hls from 'hls.js'
import { fetchDetail } from '../api/client'
import type { DetailResult, Line } from '../api/parse'
import {
  state,
  isFavorite,
  toggleFavorite,
  pushHistory,
  type ShelfItem
} from '../store/state'
import {
  enqueueDownloads,
  downloads,
  progressOf,
  downloadPanel,
  resumeTask
} from '../store/downloads'

const route = useRoute()
const router = useRouter()

const sourceUrl = String(route.query.sourceUrl ?? '')
const sourceName = String(route.query.sourceName ?? '')
const id = String(route.query.id ?? '')
const initName = String(route.query.name ?? '')
const initPic = String(route.query.pic ?? '')
const initRemarks = String(route.query.remarks ?? '')

const detail = ref<DetailResult | null>(null)
const lines = ref<Line[]>([])
const activeLine = ref(0)
const activeEp = ref(0)
const loading = ref(true)
const error = ref('')
const introOpen = ref(false)

const videoEl = ref<HTMLVideoElement | null>(null)
let hls: Hls | null = null

const fav = computed(() => isFavorite(sourceUrl, id))

const currentEpisode = computed(() => {
  const line = lines.value[activeLine.value]
  return line?.episodes[activeEp.value]
})

/** 当前集在下载队列中的任务（若已入队） */
const curTask = computed(() =>
  downloads.tasks.find(
    (t) => t.dramaName === initName && t.epName === currentEpisode.value?.name
  )
)

const PAGE_SIZE = 24
const epPage = ref(0)

const episodeList = computed(() => lines.value[activeLine.value]?.episodes ?? [])
const totalPages = computed(() =>
  Math.max(1, Math.ceil(episodeList.value.length / PAGE_SIZE))
)
const pageEps = computed(() => {
  const start = epPage.value * PAGE_SIZE
  return episodeList.value
    .slice(start, start + PAGE_SIZE)
    .map((ep, i) => ({ ep, idx: start + i }))
})

function gotoPage(p: number) {
  epPage.value = Math.min(totalPages.value - 1, Math.max(0, p))
}

function shelfItem(epName?: string, lineName?: string): ShelfItem {
  return {
    sourceUrl,
    sourceName,
    id,
    name: initName,
    pic: initPic,
    remarks: initRemarks,
    epName,
    lineName,
    updatedAt: Date.now()
  }
}

/** 从「第01集」等集名提取序号，两位补零展示；提取不到就用原名 */
function epLabel(name: string): string {
  const m = /(\d+)/.exec(name)
  return m ? m[1].padStart(2, '0') : name
}

function destroyPlayer() {
  if (hls) {
    hls.destroy()
    hls = null
  }
  if (videoEl.value) {
    videoEl.value.onended = null
    videoEl.value.removeAttribute('src')
  }
}

function playEpisode(lineIdx: number, epIdx: number) {
  const line = lines.value[lineIdx]
  const ep = line?.episodes[epIdx]
  if (!line || !ep) return
  activeLine.value = lineIdx
  activeEp.value = epIdx
  epPage.value = Math.floor(epIdx / PAGE_SIZE)
  destroyPlayer()
  const video = videoEl.value
  if (!video) return

  if (/\.m3u8(\?|#|$)/i.test(ep.url)) {
    if (Hls.isSupported()) {
      hls = new Hls({
        // 前向缓冲 2 分钟；缓冲体积上限 300MB；自适应缓冲上限保持默认
        maxBufferLength: 120,
        maxBufferSize: 300 * 1000 * 1000,
        maxMaxBufferLength: 600
      })
      hls.loadSource(ep.url)
      hls.attachMedia(video)
      hls.on(Hls.Events.MANIFEST_PARSED, () => {
        video.play().catch(() => {})
      })
    } else if (video.canPlayType('application/vnd.apple.mpegurl')) {
      video.src = ep.url
      video.play().catch(() => {})
    }
  } else {
    video.src = ep.url
    video.play().catch(() => {})
  }

  // 播完自动连播下一集；最后一集停住
  video.onended = () => {
    const cur = lines.value[activeLine.value]
    if (cur && activeEp.value < cur.episodes.length - 1) {
      playEpisode(activeLine.value, activeEp.value + 1)
    }
  }

  pushHistory(shelfItem(ep.name, line.name))
}

function onToggleFav() {
  toggleFavorite(shelfItem(currentEpisode.value?.name, lines.value[activeLine.value]?.name))
}

function onDownload() {
  const ep = currentEpisode.value
  const line = lines.value[activeLine.value]
  if (!ep || !line) return
  const existing = curTask.value
  if (existing && existing.status === 'paused') {
    resumeTask(existing.id)
    return
  }
  enqueueDownloads([
    { dramaName: initName, epName: ep.name, lineName: line.name, url: ep.url }
  ])
}

function onDownloadPage() {
  const line = lines.value[activeLine.value]
  if (!line || !pageEps.value.length) return
  enqueueDownloads(
    pageEps.value.map(({ ep }) => ({
      dramaName: initName,
      epName: ep.name,
      lineName: line.name,
      url: ep.url
    }))
  )
  downloadPanel.open = true
}

function downloadBtnText(): string {
  const t = curTask.value
  if (!t) return '下载本集'
  switch (t.status) {
    case 'running':
      return `下载中 ${progressOf(t)}%`
    case 'pending':
      return '排队中'
    case 'paused':
      return '已暂停'
    case 'done':
      return '已下载'
    case 'error':
    case 'canceled':
      return '重试下载'
  }
  return '下载本集'
}

function downloadBusy(): boolean {
  return curTask.value?.status === 'running' || curTask.value?.status === 'pending'
}

onMounted(async () => {
  try {
    const res = await fetchDetail(sourceUrl, id)
    detail.value = res
    lines.value = res.lines

    // 续播：定位到历史记录里的线路 / 集
    const hist = state.history.find((h) => h.sourceUrl === sourceUrl && h.id === id)
    let lineIdx = 0
    let epIdx = 0
    if (hist) {
      const li = res.lines.findIndex((l) => l.name === hist.lineName)
      if (li >= 0) {
        lineIdx = li
        const ei = res.lines[li].episodes.findIndex((e) => e.name === hist.epName)
        if (ei >= 0) epIdx = ei
      }
    }
    // 等播放器元素挂载完成后再绑定，保证进页立即加载播放
    await nextTick()
    if (res.lines.length) playEpisode(lineIdx, epIdx)
  } catch (e) {
    error.value = e instanceof Error ? e.message : '加载详情失败'
  } finally {
    loading.value = false
  }
})

onUnmounted(destroyPlayer)
</script>

<template>
  <button class="btn back" @click="router.back()">← 返回</button>

  <p v-if="loading" class="hint">加载中…</p>
  <p v-if="error" class="hint warn">{{ error }}</p>

  <div v-if="detail" class="detail">
    <div class="stage">
      <div class="player card">
        <video ref="videoEl" controls playsinline autoplay class="player-video"></video>
      </div>

      <aside v-if="lines.length" class="ep-panel card">
        <header class="ep-head">
          <div class="ep-title">选集</div>
          <div class="ep-nav">
            <button class="ep-nav-btn" :disabled="epPage <= 0" @click="gotoPage(epPage - 1)">‹</button>
            <span class="ep-range">{{ epPage + 1 }}/{{ totalPages }}</span>
            <button
              class="ep-nav-btn"
              :disabled="epPage >= totalPages - 1"
              @click="gotoPage(epPage + 1)"
            >
              ›
            </button>
          </div>
        </header>
        <div class="ep-grid">
          <button
            v-for="item in pageEps"
            :key="item.idx"
            class="ep"
            :class="{ active: activeEp === item.idx }"
            @click="playEpisode(activeLine, item.idx)"
          >
            {{ epLabel(item.ep.name) }}
          </button>
        </div>
      </aside>
    </div>

    <div v-if="lines.length" class="action-bar">
      <div class="line-tabs">
        <button
          v-for="(l, i) in lines"
          :key="i"
          class="chip"
          :class="{ active: activeLine === i }"
          @click="playEpisode(i, 0)"
        >
          {{ l.name }}
        </button>
      </div>
      <div class="actions">
        <button class="btn" :class="fav ? 'btn-primary' : ''" @click="onToggleFav">
          {{ fav ? '♥ 已收藏' : '♡ 收藏' }}
        </button>
        <button class="btn" @click="onDownloadPage">
          ⬇ 本页 {{ pageEps.length }} 集
        </button>
        <button class="btn btn-primary" :disabled="downloadBusy()" @click="onDownload">
          {{ downloadBtnText() }}
        </button>
      </div>
    </div>

    <div class="info card">
      <img v-if="initPic" :src="initPic" :alt="initName" class="info-pic" />
      <div class="info-body">
        <h1 class="title">{{ initName }}</h1>
        <p v-if="detail.meta" class="meta">{{ detail.meta }}</p>
        <p v-if="detail.actors" class="hint">主演：{{ detail.actors }}</p>
        <p
          v-if="detail.intro"
          class="intro"
          :class="{ open: introOpen }"
          @click="introOpen = !introOpen"
        >
          {{ detail.intro }}
        </p>
        <p v-if="curTask?.error" class="hint warn">{{ curTask.error }}</p>
      </div>
    </div>

    <p v-if="!lines.length && !loading" class="empty">该源没有可播放的线路</p>
  </div>
</template>

<style scoped>
.back {
  margin-bottom: 16px;
}

.detail {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.stage {
  display: grid;
  grid-template-columns: 1fr 288px;
  gap: 16px;
}

.player {
  align-self: start;
  height: fit-content;
  overflow: hidden;
  border-radius: var(--radius);
}

.player-video {
  width: 100%;
  aspect-ratio: 16 / 9;
  background: #000;
  display: block;
}

.ep-panel {
  height: 100%;
  padding: 14px;
  display: flex;
  flex-direction: column;
  min-height: 0;
  overflow: hidden;
}

.ep-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}

.ep-title {
  font-weight: 700;
  font-size: 15px;
}

.ep-nav {
  display: flex;
  align-items: center;
  gap: 8px;
}

.ep-nav-btn {
  width: 26px;
  height: 26px;
  border: 1px solid var(--glass-line);
  background: var(--glass-2);
  border-radius: 999px;
  color: var(--text-sub);
  display: flex;
  align-items: center;
  justify-content: center;
}

.ep-nav-btn:disabled {
  opacity: 0.4;
}

.ep-range {
  color: var(--accent);
  font-size: 12px;
  min-width: 36px;
  text-align: center;
}

.ep-grid {
  flex: 1;
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 10px;
  overflow-y: auto;
  align-content: start;
  min-height: 0;
}

.ep {
  background: var(--glass-1);
  border: 1px solid var(--glass-line);
  border-radius: var(--radius-sm);
  box-shadow: var(--glass-hi);
  min-height: 44px;
  padding: 6px 4px;
  font-size: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--text-sub);
  overflow: hidden;
}

.ep > * {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ep.active {
  color: var(--on-accent);
  border-color: var(--accent);
  background: var(--accent);
}

.action-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.line-tabs {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.actions {
  display: flex;
  gap: 10px;
}

.actions .btn {
  flex: 1;
  white-space: nowrap;
}

.info {
  display: flex;
  gap: 20px;
  padding: 20px;
}

.info-pic {
  width: 140px;
  aspect-ratio: 3 / 4;
  object-fit: cover;
  border-radius: var(--radius-sm);
}

.info-body {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-width: 0;
}

.title {
  margin: 0;
  font-size: 22px;
}

.meta {
  color: var(--text-sub);
  font-size: 14px;
}

.intro {
  color: var(--text-sub);
  font-size: 14px;
  max-height: 64px;
  overflow: hidden;
  cursor: pointer;
  transition: max-height 0.2s;
}

.intro.open {
  max-height: 240px;
  overflow-y: auto;
}

.warn {
  color: var(--danger);
}

@media (max-width: 900px) {
  .stage {
    grid-template-columns: 1fr;
  }
  .ep-grid {
    max-height: none;
    grid-template-columns: repeat(4, 1fr);
  }
}

@media (max-width: 640px) {
  .info {
    flex-direction: column;
  }
  .info-pic {
    width: 120px;
  }
  .ep-grid {
    grid-template-columns: repeat(4, 1fr);
    gap: 8px;
  }
  .action-bar {
    flex-direction: column;
    align-items: stretch;
  }
  .actions {
    justify-content: stretch;
    gap: 8px;
  }
  .actions .btn {
    flex: 1;
    white-space: nowrap;
    font-size: 12px;
    padding: 8px 6px;
    line-height: 1.2;
  }
}
</style>

