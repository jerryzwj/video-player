<script setup lang="ts">
import { ref } from 'vue'
import { RouterLink, RouterView } from 'vue-router'
import DownloadPanel from './components/DownloadPanel.vue'
import { downloadPanel, activeCount } from './store/downloads'
import { importFromUrl, REMOTE_LIST_URL } from './store/remoteSources'
import { theme, toggleTheme } from './store/theme'

const TAP_COUNT = 5
const TAP_WINDOW = 2000
let taps = 0
let lastTapAt = 0

const toast = ref('')
let toastTimer: number | undefined

function showToast(msg: string) {
  toast.value = msg
  window.clearTimeout(toastTimer)
  toastTimer = window.setTimeout(() => (toast.value = ''), 3200)
}

function onSettingsTap() {
  const now = Date.now()
  if (now - lastTapAt > TAP_WINDOW) taps = 0
  lastTapAt = now
  taps++
  if (taps < TAP_COUNT) return
  taps = 0
  void doImportRemote()
}

async function doImportRemote() {
  showToast('正在导入远程源…')
  try {
    const res = await importFromUrl(REMOTE_LIST_URL)
    showToast(`导入完成：新增 ${res.added} 个，共 ${res.total} 个`)
  } catch (e) {
    showToast(`远程源导入失败：${e instanceof Error ? e.message : '网络错误'}`)
  }
}
</script>

<template>
  <header class="topbar">
    <div class="container topbar-inner">
      <RouterLink to="/" class="brand">
        <svg viewBox="0 0 32 32" width="28" height="28" aria-hidden="true">
          <rect x="1" y="1" width="30" height="30" rx="8" fill="#34c77b" />
          <path
            d="M12 10.5 L22 16 L12 21.5 Z"
            fill="none"
            stroke="#ffffff"
            stroke-width="2.4"
            stroke-linejoin="round"
          />
        </svg>
        <span class="brand-name">简·影视 Web</span>
      </RouterLink>

      <nav class="nav">
        <RouterLink to="/" class="nav-link">首页</RouterLink>
        <RouterLink to="/shelf" class="nav-link">观影记录</RouterLink>
        <RouterLink to="/sources" class="nav-link">源管理</RouterLink>
        <RouterLink to="/settings" class="nav-link" @click="onSettingsTap">设置</RouterLink>
      </nav>

      <button
        class="theme-btn"
        :aria-label="theme.mode === 'dark' ? '切换到白色主题' : '切换到黑色主题'"
        :title="theme.mode === 'dark' ? '白色主题' : '黑色主题'"
        @click="toggleTheme"
      >
        <svg
          v-if="theme.mode === 'dark'"
          viewBox="0 0 24 24"
          width="18"
          height="18"
          fill="none"
          stroke="currentColor"
          stroke-width="2"
          stroke-linecap="round"
        >
          <circle cx="12" cy="12" r="4.5" />
          <path d="M12 2.5v2M12 19.5v2M2.5 12h2M19.5 12h2M5.2 5.2l1.4 1.4M17.4 17.4l1.4 1.4M18.8 5.2l-1.4 1.4M6.6 17.4l-1.4 1.4" />
        </svg>
        <svg
          v-else
          viewBox="0 0 24 24"
          width="18"
          height="18"
          fill="none"
          stroke="currentColor"
          stroke-width="2"
          stroke-linecap="round"
        >
          <path d="M20 13.4A8.2 8.2 0 1 1 10.6 4a6.6 6.6 0 0 0 9.4 9.4Z" />
        </svg>
      </button>

      <button class="btn top-action dl-entry" :aria-label="'下载'" @click="downloadPanel.open = true">
        <svg
          viewBox="0 0 24 24"
          width="18"
          height="18"
          fill="none"
          stroke="currentColor"
          stroke-width="2"
          stroke-linecap="round"
          stroke-linejoin="round"
        >
          <path d="M12 3v12" />
          <path d="M7 10l5 5 5-5" />
          <path d="M4 21h16" />
        </svg>
        <span>下载</span>
        <span v-if="activeCount()" class="dl-entry-badge">{{ activeCount() }}</span>
      </button>

      <RouterLink to="/search" class="btn btn-primary top-action nav-search">
        <svg
          viewBox="0 0 24 24"
          width="18"
          height="18"
          fill="none"
          stroke="currentColor"
          stroke-width="2"
          stroke-linecap="round"
          stroke-linejoin="round"
        >
          <circle cx="11" cy="11" r="7" />
          <path d="M21 21l-4.3-4.3" />
        </svg>
        <span>搜索</span>
      </RouterLink>
    </div>
  </header>

  <DownloadPanel />

  <div v-if="toast" class="toast">{{ toast }}</div>

  <main class="container main">
    <RouterView v-slot="{ Component }">
      <keep-alive :include="['HomeView', 'SearchView', 'ShelfView']">
        <component :is="Component" />
      </keep-alive>
    </RouterView>
  </main>
</template>

<style scoped>
.topbar {
  position: sticky;
  top: 0;
  z-index: 20;
  background: var(--glass-nav);
  border-bottom: 1px solid var(--glass-line);
  backdrop-filter: blur(26px) saturate(180%);
  -webkit-backdrop-filter: blur(26px) saturate(180%);
  box-shadow: var(--glass-hi);
}

.topbar-inner {
  display: flex;
  align-items: center;
  gap: 24px;
  height: 60px;
}

.brand {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  font-weight: 700;
}

.brand-name {
  font-size: 16px;
}

.nav {
  display: flex;
  gap: 4px;
  margin-left: auto;
}

.nav-link {
  padding: 8px 14px;
  border: 1px solid var(--glass-line);
  border-radius: 999px;
  background: var(--glass-1);
  color: var(--text-sub);
  white-space: nowrap;
  box-shadow: var(--glass-hi);
  transition: background 0.2s, color 0.2s, border-color 0.2s;
}

.nav-link:hover {
  border-color: var(--glass-line-hi);
  color: var(--text);
}

.nav-link.router-link-active {
  color: var(--on-accent);
  background: linear-gradient(180deg, var(--accent) 0%, var(--accent-strong) 100%);
  border-color: var(--glass-line-hi);
  font-weight: 600;
  box-shadow: 0 8px 18px var(--accent-bg), var(--glass-hi);
}

.top-action {
  height: 38px;
  padding: 0 16px;
  border-radius: 999px;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 14px;
  font-weight: 600;
  white-space: nowrap;
}

.nav-search {
  margin-left: 8px;
}

.theme-btn {
  width: 38px;
  height: 38px;
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 1px solid var(--glass-line);
  border-radius: 999px;
  background: var(--glass-1);
  color: var(--text-sub);
  box-shadow: var(--glass-hi);
  backdrop-filter: blur(var(--blur)) saturate(170%);
  -webkit-backdrop-filter: blur(var(--blur)) saturate(170%);
  transition: color 0.2s, border-color 0.2s, background 0.2s;
}

.theme-btn:hover {
  color: var(--accent);
  border-color: var(--accent);
  background: var(--accent-bg);
}

.dl-entry {
  position: relative;
}

.dl-entry-badge {
  position: absolute;
  top: -6px;
  right: -6px;
  background: linear-gradient(180deg, var(--accent) 0%, var(--accent-strong) 100%);
  color: var(--on-accent);
  font-size: 11px;
  font-weight: 600;
  border-radius: 999px;
  min-width: 16px;
  height: 16px;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 0 4px;
}

.main {
  flex: 1;
  padding-top: 24px;
  padding-bottom: 60px;
}

.toast {
  position: fixed;
  top: 72px;
  left: 50%;
  transform: translateX(-50%);
  z-index: 60;
  background: var(--glass-panel);
  border: 1px solid var(--glass-line);
  border-radius: 999px;
  padding: 10px 16px;
  font-size: 13px;
  color: var(--text);
  box-shadow: 0 6px 20px rgba(0, 0, 0, 0.35);
  max-width: min(90vw, 480px);
  text-align: center;
}

@media (max-width: 640px) {
  .brand-name {
    display: none;
  }
  .topbar-inner {
    flex-wrap: wrap;
    height: auto;
    gap: 10px;
    row-gap: 10px;
    padding: 10px 14px;
  }
  .brand {
    order: 1;
    flex-shrink: 0;
  }
  .top-action {
    height: 36px;
    padding: 0 12px;
    font-size: 13px;
    gap: 5px;
  }
  .theme-btn {
    order: 2;
    margin-left: auto;
    width: 36px;
    height: 36px;
  }
  .dl-entry {
    order: 3;
    flex-shrink: 0;
  }
  .nav-search {
    order: 4;
    margin-left: 8px;
    flex-shrink: 0;
  }
  .nav {
    order: 5;
    width: 100%;
    margin-left: 0;
    overflow-x: auto;
    flex-shrink: 0;
    scrollbar-width: none;
  }
  .nav::-webkit-scrollbar {
    display: none;
  }
  .nav-link {
    white-space: nowrap;
    flex-shrink: 0;
    padding: 7px 10px;
    font-size: 13px;
  }
}
</style>


