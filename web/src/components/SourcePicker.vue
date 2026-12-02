<script setup lang="ts">
import { computed } from 'vue'
import { state } from '../store/state'

const currentUrl = computed(() => state.currentUrl)

function onChange(e: Event) {
  state.currentUrl = (e.target as HTMLSelectElement).value
}
</script>

<template>
  <select class="source-picker" :value="currentUrl" @change="onChange">
    <option v-if="!state.sources.length" value="">未添加采集源</option>
    <option v-for="s in state.sources" :key="s.url" :value="s.url">{{ s.name }}</option>
  </select>
</template>

<style scoped>
.source-picker {
  background: var(--bg-3);
  color: var(--text);
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  padding: 8px 12px;
  min-width: 180px;
}
</style>
