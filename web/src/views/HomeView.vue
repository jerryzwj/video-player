<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'

defineOptions({ name: 'HomeView' })
import { useRouter } from 'vue-router'
import { fetchCats, fetchList } from '../api/client'
import { state, currentSource } from '../store/state'
import {
  getCachedCats,
  setCachedCats,
  getCachedList,
  setCachedList
} from '../store/cache'
import type { Cat, Drama } from '../api/parse'
import PosterCard from '../components/PosterCard.vue'
import SourcePicker from '../components/SourcePicker.vue'
import { useDragScroll } from '../composables/useDragScroll'

const router = useRouter()
const catsRef = ref<HTMLDivElement | null>(null)
const catsDrag = useDragScroll()
onMounted(() => {
  if (catsRef.value) catsDrag.bind(catsRef.value)
})

const cats = ref<Cat[]>([])
// 分类选中态挂全局状态持久化：进详情再返回不丢失
const activeCat = computed({
  get: () => state.activeCat,
  set: (v: string) => (state.activeCat = v)
})
const items = ref<Drama[]>([])
const page = ref(1)
const pageCount = ref(1)
const total = ref(0)
const loading = ref(false)
const error = ref('')

const source = computed(() => currentSource())
const hasSource = computed(() => state.sources.length > 0)

async function loadCats(api: string) {
  const cached = await getCachedCats(api)
  if (cached) {
    cats.value = cached
    return
  }
  try {
    const c = await fetchCats(api)
    cats.value = c
    void setCachedCats(api, c)
  } catch {
    cats.value = []
  }
}

async function fetchListData(): Promise<void> {
  const api = source.value
  if (!api) return
  loading.value = true
  error.value = ''
  try {
    const res = await fetchList(api.url, page.value, activeCat.value, '')
    items.value = res.items
    page.value = res.page
    pageCount.value = res.pageCount
    total.value = res.total
    void setCachedList(api.url, activeCat.value, page.value, res)
    prefetchNext()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '加载失败'
    if (!items.value.length) items.value = []
  } finally {
    loading.value = false
  }
}

/** 命中缓存后后台静默校验最新列表，成功则替换并回写缓存；失败保留已渲染缓存 */
async function refreshLatest(): Promise<void> {
  const api = source.value
  if (!api) return
  try {
    const res = await fetchList(api.url, page.value, activeCat.value, '')
    items.value = res.items
    page.value = res.page
    pageCount.value = res.pageCount
    total.value = res.total
    void setCachedList(api.url, activeCat.value, page.value, res)
    prefetchNext()
  } catch {
    // 静默失败：不动当前列表
  }
}

/** 已预取过的「源::分类::页」，避免重复后台请求 */
const prefetched = new Set<string>()

/** 后台预取相邻下一页并写入缓存，翻到该页时直接命中 */
function prefetchNext(): void {
  const api = source.value
  if (!api) return
  const next = page.value + 1
  if (next > pageCount.value) return
  const key = `${api.url}::${activeCat.value}::${next}`
  if (prefetched.has(key)) return
  prefetched.add(key)
  void (async () => {
    try {
      const res = await fetchList(api.url, next, activeCat.value, '')
      setCachedList(api.url, activeCat.value, next, res)
    } catch {
      // 预取失败忽略，翻页时再正常拉取
    }
  })()
}

async function loadList() {
  const api = source.value
  if (!api) return
  const cached = await getCachedList(api.url, activeCat.value, page.value)
  if (cached) {
    items.value = cached.items
    page.value = cached.page
    pageCount.value = cached.pageCount
    total.value = cached.total
    void refreshLatest()
    return
  }
  await fetchListData()
}

function pickCat(cid: string) {
  activeCat.value = cid
  page.value = 1
  prefetched.clear()
  loadList()
}

function goPage(p: number) {
  if (p < 1 || p > pageCount.value) return
  page.value = p
  loadList()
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

watch(
  () => state.currentUrl,
  () => {
    activeCat.value = ''
    page.value = 1
    prefetched.clear()
    loadCats(state.currentUrl)
    loadList()
  }
)

onMounted(() => {
  loadCats(state.currentUrl)
  loadList()
})
</script>

<template>
  <div v-if="!hasSource" class="empty card">
    <p>还没有添加采集源</p>
    <button class="btn btn-primary" @click="router.push('/sources')">去添加采集源</button>
  </div>

  <template v-else>
    <div class="home-head">
      <SourcePicker />
      <span class="hint">共 {{ total }} 部</span>
    </div>

    <div v-show="cats.length" ref="catsRef" class="cats">
      <button class="chip" :class="{ active: activeCat === '' }" @click="pickCat('')">全部</button>
      <button
        v-for="c in cats"
        :key="c.id"
        class="chip"
        :class="{ active: activeCat === c.id }"
        @click="pickCat(c.id)"
      >
        {{ c.name }}
      </button>
    </div>

    <p v-if="error" class="hint error">{{ error }}</p>

    <div v-if="loading" class="loading-row">
      <span class="spinner"></span>
      <span>加载中…</span>
    </div>

    <div v-else-if="items.length" class="grid">
      <PosterCard
        v-for="item in items"
        :key="item.id"
        :item="item"
        :source-url="source!.url"
        :source-name="source!.name"
        @select="open"
      />
    </div>

    <p v-else-if="!error" class="empty">该分类暂无内容</p>

    <div v-if="pageCount > 1" class="pager">
      <button class="btn" :disabled="loading || page <= 1" @click="goPage(page - 1)">上一页</button>
      <span class="hint">{{ page }} / {{ pageCount }}</span>
      <button class="btn" :disabled="loading || page >= pageCount" @click="goPage(page + 1)">下一页</button>
    </div>
  </template>
</template>

<style scoped>
.home-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 14px;
  margin-bottom: 16px;
}

.home-head :deep(.source-picker) {
  flex: 1;
  min-width: 0;
}

.home-head .hint {
  flex: none;
  white-space: nowrap;
}

.cats {
  display: flex;
  gap: 8px;
  overflow-x: auto;
  padding-bottom: 12px;
  margin-bottom: 16px;
  scrollbar-width: none;
  cursor: grab;
}

.cats.grabbing {
  cursor: grabbing;
  user-select: none;
}

.cats::-webkit-scrollbar {
  display: none;
}

.grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(150px, 1fr));
  gap: 18px;
}

@media (max-width: 640px) {
  .home-head {
    flex-wrap: nowrap;
    gap: 10px;
  }
  .grid {
    grid-template-columns: repeat(3, 1fr);
    gap: 10px;
  }
}

.pager {
  display: flex;
  align-items: center;
  gap: 14px;
  justify-content: center;
  margin-top: 28px;
}

.error {
  color: var(--danger);
}
</style>
