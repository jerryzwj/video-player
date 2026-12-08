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
  background: var(--glass-2);
  color: var(--text);
  border: 1px solid var(--glass-line);
  border-radius: 999px;
  padding: 8px 14px;
  width: 100%;
  max-width: 100%;
  min-width: 0;
  height: 38px;
  text-overflow: ellipsis;
  white-space: nowrap;
  overflow: hidden;
  box-shadow: var(--glass-hi);
  transition: border-color 0.2s, background 0.2s;
}

.source-picker:hover,
.source-picker:focus {
  border-color: var(--glass-line-hi);
  background: var(--glass-3);
  outline: none;
}

.source-picker option {
  background: var(--bg);
  color: var(--text);
}
</style>
