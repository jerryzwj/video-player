<script setup lang="ts">
import { computed, ref } from 'vue'

defineOptions({ name: 'SearchView' })
import { useRouter } from 'vue-router'
import { fetchList } from '../api/client'
import { matchesKeyword, type Drama } from '../api/parse'
import { state, currentSource, addRecentSearch } from '../store/state'
import PosterCard from '../components/PosterCard.vue'

const router = useRouter()
const source = computed(() => currentSource())

const kw = ref('')
const results = ref<Drama[]>([])
const loading = ref(false)
const message = ref('')
const unsupported = ref(false)
const exhausted = ref(false)

const page = ref(1)
const consecutiveEmpty = ref(0)
const MAX_PAGES = 5
const seen = new Set<string>()

async function loadMore() {
  if (!source.value || loading.value || exhausted.value || unsupported.value) return
  loading.value = true
  message.value = ''
  try {
    const res = await fetchList(source.value.url, page.value, '', kw.value.trim())
    const filtered = res.items.filter((i) => matchesKeyword(i.name, kw.value.trim()))

    // 服务端返回了条目，但本地关键词过滤后 0 命中：判定该站忽略检索，直接提示，不再翻页
    if (res.items.length > 0 && filtered.length === 0) {
      unsupported.value = true
      message.value = '该站点不支持搜索'
      return
    }

    for (const item of filtered) {
      if (!seen.has(item.id)) {
        seen.add(item.id)
        results.value.push(item)
      }
    }

    consecutiveEmpty.value = filtered.length === 0 ? consecutiveEmpty.value + 1 : 0
    page.value += 1

    if (
      consecutiveEmpty.value >= 2 ||
      page.value > MAX_PAGES ||
      page.value > res.pageCount
    ) {
      exhausted.value = true
    }
  } catch (e) {
    message.value = e instanceof Error ? e.message : '搜索失败'
    exhausted.value = true
  } finally {
    loading.value = false
  }
}

function doSearch() {
  const k = kw.value.trim()
  if (!k) return
  results.value = []
  seen.clear()
  page.value = 1
  consecutiveEmpty.value = 0
  unsupported.value = false
  exhausted.value = false
  message.value = ''
  addRecentSearch(k)
  loadMore()
}

function pickHistory(k: string) {
  kw.value = k
  doSearch()
}

function open(item: Drama) {
  if (!source.value) return
  router.push({
    path: '/detail',
    query: {
      sourceUrl: source.value.url,
      sourceName: source.value.name,
      id: item.id,
      name: item.name,
      pic: item.pic,
      remarks: item.remarks
    }
  })
}
</script>

<template>
  <div v-if="!source" class="empty card">
    <p>请先在「源管理」添加并选中一个采集源</p>
    <button class="btn btn-primary" @click="router.push('/sources')">去添加采集源</button>
  </div>

  <template v-else>
    <div class="search-bar">
      <input
        v-model="kw"
        class="search-input"
        placeholder="输入片名 / 关键词"
        @keyup.enter="doSearch"
      />
      <button class="btn btn-primary" :disabled="loading" @click="doSearch">搜索</button>
    </div>

    <div v-if="state.recentSearch.length" class="history">
      <span class="hint">最近：</span>
      <button
        v-for="h in state.recentSearch"
        :key="h"
        class="chip"
        @click="pickHistory(h)"
      >
        {{ h }}
      </button>
    </div>

    <p v-if="unsupported" class="hint warn">{{ message }}</p>
    <p v-else-if="message" class="hint warn">{{ message }}</p>
    <div v-else-if="loading" class="loading-row">
      <span class="spinner"></span>
      <span>搜索中…</span>
    </div>

    <div v-if="results.length" class="grid">
      <PosterCard
        v-for="item in results"
        :key="item.id"
        :item="item"
        :source-url="source!.url"
        :source-name="source!.name"
        @select="open"
      />
    </div>

    <p v-else-if="!loading && !unsupported && !message" class="empty">未找到相关内容</p>

    <button
      v-if="results.length && !exhausted && !unsupported"
      class="btn more"
      :disabled="loading"
      @click="loadMore"
    >
      <span v-if="loading" class="spinner spinner-sm"></span>
      {{ loading ? '加载中…' : '加载更多' }}
    </button>
  </template>
</template>

<style scoped>
.search-bar {
  display: flex;
  gap: 12px;
  margin-bottom: 16px;
}

.search-input {
  flex: 1;
  min-width: 0;
  background: var(--glass-1);
  border: 1px solid var(--glass-line);
  border-radius: 999px;
  padding: 10px 18px;
  color: var(--text);
  box-shadow: var(--glass-hi);
  transition: border-color 0.2s, background 0.2s;
}

.search-input:focus {
  outline: none;
  border-color: var(--accent);
  background: var(--glass-2);
}

.search-input::placeholder {
  color: var(--text-faint);
}

.history {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 16px;
}

.grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(150px, 1fr));
  gap: 18px;
}

@media (max-width: 640px) {
  .grid {
    grid-template-columns: repeat(3, 1fr);
    gap: 10px;
  }
}

.more {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  margin: 28px auto 0;
}

.warn {
  color: var(--danger);
}
</style>

