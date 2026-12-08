<script setup lang="ts">
import { computed } from 'vue'
import {
  downloads,
  downloadPanel,
  activeCount,
  clearFinished,
  cancelTask,
  pauseTask,
  resumeTask,
  cancelAll,
  progressOf,
  formatSpeed,
  formatSize,
  type DownloadStatus
} from '../store/downloads'

const tasks = computed(() => downloads.tasks)

const hasFinished = computed(() =>
  tasks.value.some((t) => t.status === 'done' || t.status === 'error' || t.status === 'canceled')
)

function close() {
  downloadPanel.open = false
}

function statusText(s: DownloadStatus): string {
  switch (s) {
    case 'pending':
      return '排队中'
    case 'running':
      return '下载中'
    case 'paused':
      return '已暂停'
    case 'done':
      return '已完成'
    case 'error':
      return '失败'
    case 'canceled':
      return '已取消'
  }
}
</script>

<template>
  <teleport to="body">
    <div v-if="downloadPanel.open" class="dl-overlay" @click.self="close">
      <aside class="dl-panel">
        <header class="dl-head">
          <div class="dl-head-title">
            下载
            <span v-if="activeCount()" class="dl-badge">{{ activeCount() }}</span>
          </div>
          <div class="dl-head-actions">
            <button v-if="activeCount()" class="btn btn-ghost" @click="cancelAll">
              全部取消
            </button>
            <button v-if="hasFinished" class="btn btn-ghost" @click="clearFinished">
              清除已完成
            </button>
            <button class="dl-close" aria-label="关闭" @click="close">×</button>
          </div>
        </header>

        <div class="dl-list">
          <div v-if="!tasks.length" class="empty">暂无下载任务</div>

          <div v-for="t in tasks" :key="t.id" class="dl-item" :class="t.status">
            <div class="dl-item-row">
              <div class="dl-item-main">
                <div class="dl-item-name">{{ t.dramaName }} · {{ t.epName }}</div>
                <div class="dl-item-sub">
                  <span v-if="t.lineName" class="dl-line">{{ t.lineName }}</span>
                  <template v-if="t.status === 'running'">
                    <span class="dl-speed">{{ formatSpeed(t.speed) }}</span>
                    <span v-if="t.bytes" class="dl-size">{{ formatSize(t.bytes) }}</span>
                  </template>
                  <span v-else class="dl-status">{{ statusText(t.status) }}</span>
                </div>
              </div>
              <div class="dl-item-right">
                <div v-if="t.status === 'running' || t.status === 'paused'" class="dl-progress">
                  <div class="dl-bar-row">
                    <div class="dl-bar">
                      <div class="dl-bar-fill" :style="{ width: progressOf(t) + '%' }"></div>
                    </div>
                    <span class="dl-pct">{{ progressOf(t) }}%</span>
                  </div>
                  <div v-if="t.total > 0" class="dl-seg">{{ t.done }}/{{ t.total }} 片</div>
                </div>
                <span v-else-if="t.status === 'pending'" class="dl-tag">排队中</span>
                <span v-else-if="t.status === 'done'" class="dl-tag done">已完成</span>
                <span v-else-if="t.status === 'canceled'" class="dl-tag canceled">已取消</span>
                <span v-else class="dl-tag error">失败</span>
                <button
                  v-if="t.status === 'running'"
                  class="dl-btn"
                  @click="pauseTask(t.id)"
                >
                  暂停
                </button>
                <button
                  v-if="t.status === 'paused' || t.status === 'error' || t.status === 'canceled'"
                  class="dl-btn"
                  @click="resumeTask(t.id)"
                >
                  {{ t.status === 'paused' ? '继续' : '重试' }}
                </button>
                <button class="dl-cancel" @click="cancelTask(t.id)">
                  {{
                    t.status === 'running' || t.status === 'pending' ? '取消' : '删除'
                  }}
                </button>
              </div>
            </div>
            <div v-if="t.error" class="dl-item-error">{{ t.error }}</div>
          </div>
        </div>
      </aside>
    </div>
  </teleport>
</template>

<style scoped>
.dl-overlay {
  position: fixed;
  inset: 0;
  z-index: 50;
  background: var(--overlay);
  backdrop-filter: blur(10px) saturate(130%);
  -webkit-backdrop-filter: blur(10px) saturate(130%);
  display: flex;
  justify-content: flex-end;
}

.dl-panel {
  width: 380px;
  max-width: 92vw;
  height: 100%;
  background: var(--glass-panel);
  border-left: 1px solid var(--glass-line);
  box-shadow: var(--shadow);
  backdrop-filter: blur(28px) saturate(170%);
  -webkit-backdrop-filter: blur(28px) saturate(170%);
  display: flex;
  flex-direction: column;
  animation: slide-in 0.2s ease;
}

@keyframes slide-in {
  from {
    transform: translateX(40px);
    opacity: 0;
  }
  to {
    transform: translateX(0);
    opacity: 1;
  }
}

.dl-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16px;
  border-bottom: 1px solid var(--border);
}

.dl-head-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 700;
  font-size: 16px;
}

.dl-badge {
  background: linear-gradient(180deg, var(--accent) 0%, var(--accent-strong) 100%);
  color: var(--on-accent);
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
  padding: 1px 8px;
}

.dl-head-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.dl-close {
  width: 30px;
  height: 30px;
  border: 1px solid var(--glass-line);
  background: var(--glass-2);
  border-radius: 999px;
  color: var(--text-sub);
  font-size: 18px;
  display: flex;
  align-items: center;
  justify-content: center;
}

.dl-list {
  flex: 1;
  overflow-y: auto;
  padding: 12px 16px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.dl-item {
  background: var(--glass-1);
  border: 1px solid var(--glass-line);
  border-radius: var(--radius-sm);
  padding: 12px;
}

.dl-item-row {
  display: flex;
  align-items: center;
  gap: 12px;
}

.dl-item-main {
  flex: 1;
  min-width: 0;
}

.dl-item-name {
  font-size: 14px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dl-item-sub {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 4px;
  font-size: 12px;
  color: var(--text-faint);
  white-space: nowrap;
  min-width: 0;
  overflow: hidden;
}

.dl-line {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  min-width: 0;
}

.dl-status {
  color: var(--text-sub);
  white-space: nowrap;
  flex: none;
}

.dl-speed {
  color: var(--accent);
  white-space: nowrap;
  flex: none;
}

.dl-size {
  color: var(--text-faint);
  white-space: nowrap;
  flex: none;
}

.dl-item-right {
  flex: none;
  display: flex;
  align-items: center;
  gap: 8px;
}

.dl-bar {
  width: 64px;
  height: 6px;
  background: var(--border);
  border-radius: 999px;
  overflow: hidden;
}

.dl-bar-fill {
  height: 100%;
  background: var(--accent);
  border-radius: 999px;
}

.dl-pct {
  font-size: 12px;
  color: var(--text-sub);
  min-width: 38px;
  text-align: right;
}

.dl-progress {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 4px;
}

.dl-bar-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.dl-seg {
  font-size: 11px;
  color: var(--text-faint);
  min-width: 38px;
  text-align: right;
}

.dl-tag {
  font-size: 12px;
  padding: 3px 10px;
  border-radius: 999px;
  background: var(--bg-2);
  color: var(--text-sub);
}

.dl-tag.done {
  color: var(--accent);
  background: var(--accent-bg);
}

.dl-tag.error {
  color: var(--danger);
  background: rgba(229, 99, 95, 0.12);
}

.dl-tag.canceled {
  color: var(--text-faint);
  background: var(--bg-2);
}

.dl-cancel {
  border: 1px solid var(--glass-line);
  background: var(--glass-2);
  color: var(--text-sub);
  border-radius: 999px;
  font-size: 12px;
  padding: 3px 10px;
}

.dl-cancel:hover {
  color: var(--danger);
  border-color: var(--danger);
}

.dl-btn {
  border: 1px solid var(--accent);
  background: var(--accent-bg);
  color: var(--accent);
  border-radius: 999px;
  font-size: 12px;
  padding: 3px 10px;
}

.dl-item-error {
  margin-top: 8px;
  font-size: 12px;
  color: var(--danger);
}

/* 窄屏：任务名占满一行，进度与操作按钮换到下一行，避免互相挤压 */
@media (max-width: 480px) {
  .dl-item-row {
    flex-wrap: wrap;
    gap: 8px;
  }
  .dl-item-main {
    flex: 1 1 100%;
  }
  .dl-item-right {
    width: 100%;
    justify-content: flex-end;
  }
}
</style>
