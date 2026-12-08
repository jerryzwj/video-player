<script setup lang="ts">
import { ref } from 'vue'

defineOptions({ name: 'ShelfView' })
import { useRouter } from 'vue-router'
import { state, type ShelfItem } from '../store/state'

const router = useRouter()
const tab = ref<'fav' | 'history'>('fav')

const list = () => (tab.value === 'fav' ? state.favorites : state.history)

function open(item: ShelfItem) {
  router.push({
    path: '/detail',
    query: {
      sourceUrl: item.sourceUrl,
      sourceName: item.sourceName,
      id: item.id,
      name: item.name,
      pic: item.pic,
      remarks: item.remarks
    }
  })
}

function remove(item: ShelfItem) {
  const arr = tab.value === 'fav' ? state.favorites : state.history
  const idx = arr.findIndex((x) => x.sourceUrl === item.sourceUrl && x.id === item.id)
  if (idx >= 0) arr.splice(idx, 1)
}
</script>

<template>
  <h1 class="page-title">观影记录</h1>
  <div class="tabs">
    <button class="chip" :class="{ active: tab === 'fav' }" @click="tab = 'fav'">
      收藏（{{ state.favorites.length }}）
    </button>
    <button class="chip" :class="{ active: tab === 'history' }" @click="tab = 'history'">
      历史（{{ state.history.length }}）
    </button>
  </div>

  <div v-if="list().length" class="grid">
    <div v-for="item in list()" :key="item.sourceUrl + item.id" class="shelf card">
      <img v-if="item.pic" :src="item.pic" :alt="item.name" loading="lazy" @click="open(item)" />
      <div v-else class="no-pic" @click="open(item)">{{ item.name.slice(0, 1) }}</div>
      <div class="shelf-body">
        <div class="shelf-name" @click="open(item)">{{ item.name }}</div>
        <div v-if="item.epName" class="hint">看到：{{ item.epName }}</div>
        <div class="shelf-actions">
          <span class="hint">{{ item.sourceName }}</span>
          <button class="btn btn-ghost remove" @click="remove(item)">移除</button>
        </div>
      </div>
    </div>
  </div>

  <p v-else class="empty">暂无{{ tab === 'fav' ? '收藏' : '播放历史' }}</p>
</template>

<style scoped>
.page-title {
  font-size: 20px;
  font-weight: 700;
  margin: 0 0 18px;
}

.tabs {
  display: flex;
  gap: 10px;
  margin-bottom: 20px;
}

.grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(180px, 1fr));
  gap: 18px;
}

.shelf {
  overflow: hidden;
}

.shelf img,
.no-pic {
  width: 100%;
  aspect-ratio: 3 / 4;
  object-fit: cover;
  display: block;
}

.no-pic {
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 32px;
  color: var(--text-faint);
  background: var(--glass-2);
}

.shelf-body {
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.shelf-name {
  font-size: 14px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.shelf-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  min-width: 0;
}

/* 采集源名过长时单行省略，不再顶破卡片 */
.shelf-actions .hint {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.remove {
  flex: none;
  padding: 4px 10px;
  font-size: 12px;
}

@media (max-width: 640px) {
  .tabs {
    overflow-x: auto;
    scrollbar-width: none;
  }
  .tabs::-webkit-scrollbar {
    display: none;
  }
  .tabs .chip {
    flex-shrink: 0;
  }
  .grid {
    grid-template-columns: repeat(3, 1fr);
    gap: 10px;
  }
  .shelf-body {
    padding: 8px;
    gap: 4px;
  }
  .shelf-name {
    font-size: 12px;
  }
  .remove {
    padding: 3px 8px;
    font-size: 11px;
  }
}
</style>


