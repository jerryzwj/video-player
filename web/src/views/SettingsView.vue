<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { state, resetAll } from '../store/state'
import { clearAllCache } from '../store/cache'
import { clearHistory, clearAll as clearDownloads } from '../store/downloads'
import { localStorageBytes, formatSize } from '../store/storage'
import { idbStats, STORE_CACHE, isPersistent } from '../db'
import { imageStats, clearImages } from '../db/images'

const lsBytes = ref(0)
const cacheStat = ref({ count: 0, bytes: 0 })
const imgStat = ref({ count: 0, bytes: 0 })
const persisted = ref(false)

async function refreshSize() {
  lsBytes.value = localStorageBytes()
  try {
    cacheStat.value = await idbStats(STORE_CACHE)
  } catch {
    cacheStat.value = { count: 0, bytes: 0 }
  }
  try {
    imgStat.value = await imageStats()
  } catch {
    imgStat.value = { count: 0, bytes: 0 }
  }
  persisted.value = await isPersistent()
}
onMounted(refreshSize)

/** 仅清除浏览缓存（分类 / 列表页） */
async function clearCacheOnly() {
  await clearAllCache()
  await refreshSize()
}

/** 仅清除封面图缓存 */
async function clearImagesOnly() {
  await clearImages()
  await refreshSize()
}

/** 清除可重建缓存：IDB 浏览缓存 + 封面图、最近搜索、下载历史；保留源/收藏/播放历史 */
async function onClearCache() {
  await clearAllCache()
  await clearImages()
  state.recentSearch = []
  clearHistory()
  await refreshSize()
}

/** 清空全部本地数据（不可恢复） */
function onClearAll() {
  if (!window.confirm('将清空全部本地数据（采集源、收藏、播放历史、下载记录、缓存与封面），且不可恢复，确认继续？')) return
  clearDownloads()
  resetAll()
  void clearAllCache()
  void clearImages()
  void refreshSize()
}
</script>

<template>
  <div class="settings card">
    <div class="setting-head">
      <h2>本地存储</h2>
      <div class="actions">
        <button class="btn" @click="onClearCache">清除缓存</button>
        <button class="btn btn-ghost danger" @click="onClearAll">清空全部数据</button>
      </div>
    </div>

    <div class="persist-row">
      <span class="hint">持久化存储</span>
      <span class="tag" :class="{ on: persisted }">{{ persisted ? '已锁定' : '未锁定' }}</span>
    </div>

    <ul class="usage">
      <li>
        <div class="usage-main">
          <div class="usage-name">
            文本记录
            <span class="tag">localStorage</span>
          </div>
          <div class="hint">采集源、收藏、播放历史、最近搜索</div>
        </div>
        <div class="usage-right">
          <span class="usage-size">{{ formatSize(lsBytes) }}</span>
        </div>
      </li>
      <li>
        <div class="usage-main">
          <div class="usage-name">
            浏览缓存
            <span class="tag">IndexedDB</span>
          </div>
          <div class="hint">分类表与列表页记录，每页约 20 部影片</div>
        </div>
        <div class="usage-right">
          <span class="usage-size">{{ cacheStat.count }} 个页面 · {{ formatSize(cacheStat.bytes) }}</span>
          <button class="btn btn-ghost sm" @click="clearCacheOnly">清除</button>
        </div>
      </li>
      <li>
        <div class="usage-main">
          <div class="usage-name">
            封面图
            <span class="tag">IndexedDB</span>
          </div>
          <div class="hint">海报浏览器直连加载、不本地缓存；此处清除历史遗留封面</div>
        </div>
        <div class="usage-right">
          <span class="usage-size">{{ imgStat.count }} 张海报 · {{ formatSize(imgStat.bytes) }}</span>
          <button class="btn btn-ghost sm" @click="clearImagesOnly">清除</button>
        </div>
      </li>
    </ul>

    <p class="setting-desc hint">
      「清除缓存」清浏览缓存、封面图、最近搜索与下载历史，保留采集源、收藏和播放历史；
      「清空全部数据」会删除所有本地数据，不可恢复。数据仅存当前浏览器，换浏览器 / 设备不同步。
    </p>
  </div>
</template>

<style scoped>
.settings {
  padding: 20px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.setting-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.setting-head h2 {
  margin: 0;
  font-size: 16px;
}

.actions {
  display: flex;
  gap: 10px;
}

.danger {
  color: var(--danger);
}

.usage {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.usage li {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 14px;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: var(--bg-2);
}

.usage-main {
  min-width: 0;
}

.usage-name {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 14px;
  font-weight: 600;
}

.tag {
  font-size: 11px;
  font-weight: 500;
  color: var(--accent);
  background: var(--accent-bg);
  border-radius: 6px;
  padding: 1px 7px;
}

.usage-right {
  flex: none;
  display: flex;
  align-items: center;
  gap: 10px;
}

.usage-size {
  font-size: 13px;
  color: var(--text-sub);
  white-space: nowrap;
}

.btn.sm {
  padding: 4px 10px;
  font-size: 12px;
}

.persist-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.tag.on {
  color: var(--accent);
}

.setting-desc {
  border-top: 1px solid var(--border);
  padding-top: 14px;
  line-height: 1.6;
}

@media (max-width: 640px) {
  .settings {
    padding: 16px 14px;
  }
  .actions {
    flex-wrap: wrap;
  }
  .usage li {
    flex-wrap: wrap;
  }
  .usage-right {
    width: 100%;
    justify-content: flex-end;
  }
}
</style>
