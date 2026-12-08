<script setup lang="ts">
import type { Drama } from '../api/parse'

const props = defineProps<{
  item: Drama
  sourceUrl: string
  sourceName: string
}>()

defineEmits<{ select: [item: Drama] }>()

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
        :src="item.pic"
        :alt="item.name"
        loading="lazy"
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
  background: none;
  color: #fff;
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 0.2px;
  padding: 0;
  -webkit-text-stroke: 0.6px rgba(0, 0, 0, 0.32);
  text-shadow: 0 1px 2px rgba(0, 0, 0, 0.9), 0 0 6px rgba(0, 0, 0, 0.62);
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

@media (max-width: 640px) {
  .poster-name {
    font-size: 12px;
    left: 6px;
    right: 6px;
    bottom: 6px;
  }
  .poster-remarks {
    font-size: 11px;
    right: 5px;
    top: 5px;
    padding: 0;
  }
}
</style>
