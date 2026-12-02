<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import type { Drama } from '../api/parse'
import { getImage, saveImageFromUrl } from '../db/images'

const props = defineProps<{
  item: Drama
  sourceUrl: string
  sourceName: string
}>()

defineEmits<{ select: [item: Drama] }>()

const imgUrl = ref(props.item.pic)
let objectUrl: string | undefined

onMounted(async () => {
  if (!props.item.pic) return
  const blob = await getImage(props.item.pic)
  if (blob) {
    objectUrl = URL.createObjectURL(blob)
    imgUrl.value = objectUrl
  }
})

onUnmounted(() => {
  if (objectUrl) URL.revokeObjectURL(objectUrl)
})

function onImgLoad() {
  // 未命中本地缓存时，加载成功后后台下载入库；已用 blob URL 则不重复存
  if (!objectUrl && props.item.pic) {
    void saveImageFromUrl(props.item.pic).catch(() => {})
  }
}

function onPicError(e: Event) {
  const img = e.target as HTMLImageElement
  img.style.visibility = 'hidden'
}
</script>

<template>
  <button class="poster" @click="$emit('select', props.item)">
    <div class="poster-cover">
      <img
        v-if="item.pic"
        :src="imgUrl"
        :alt="item.name"
        loading="lazy"
        @load="onImgLoad"
        @error="onPicError"
      />
      <div class="poster-mask"></div>
      <span v-if="item.remarks" class="poster-remarks">{{ item.remarks }}</span>
      <div class="poster-name">{{ item.name }}</div>
    </div>
  </button>
</template>

<style scoped>
.poster {
  display: block;
  width: 100%;
  text-align: left;
  background: none;
  border: 0;
  padding: 0;
}

.poster-cover {
  position: relative;
  aspect-ratio: 3 / 4;
  border-radius: var(--radius);
  background: var(--bg-3);
  overflow: hidden;
}

.poster-cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.poster-mask {
  position: absolute;
  inset: 0;
  background: linear-gradient(to top, rgba(0, 0, 0, 0.85) 0%, rgba(0, 0, 0, 0.25) 42%, rgba(0, 0, 0, 0) 60%);
  pointer-events: none;
}

.poster-remarks {
  position: absolute;
  right: 6px;
  top: 6px;
  background: rgba(0, 0, 0, 0.72);
  color: var(--text);
  font-size: 12px;
  border-radius: 6px;
  padding: 2px 8px;
}

.poster-name {
  position: absolute;
  left: 8px;
  right: 8px;
  bottom: 8px;
  color: #fff;
  font-size: 14px;
  line-height: 1.35;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  text-shadow: 0 1px 3px rgba(0, 0, 0, 0.6);
}
</style>
