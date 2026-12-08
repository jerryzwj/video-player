<script setup lang="ts">
import { ref } from 'vue'
import {
  state,
  addSource,
  updateSource,
  removeSource
} from '../store/state'
import { parseSourceList } from '../store/remoteSources'
import type { Source } from '../api/parse'

const newName = ref('')
const newUrl = ref('')
const importText = ref('')
const importMsg = ref('')

const editing = ref<string | null>(null)
const editName = ref('')
const editUrl = ref('')

const speeds = ref<Record<string, number>>({})
const speedErr = ref<Record<string, string>>({})
const testing = ref(false)

const showAdd = ref(false)

function openAdd() {
  importMsg.value = ''
  showAdd.value = true
}

function closeAdd() {
  showAdd.value = false
}

function submitAdd() {
  if (!newUrl.value.trim()) return
  addSource(newName.value, newUrl.value)
  newName.value = ''
  newUrl.value = ''
}

function startEdit(s: Source) {
  editing.value = s.url
  editName.value = s.name
  editUrl.value = s.url
}

function saveEdit(oldUrl: string) {
  updateSource(oldUrl, editName.value, editUrl.value)
  editing.value = null
}

function submitImport() {
  const parsed = parseSourceList(importText.value)
  if (!parsed.length) {
    importMsg.value = '未解析出可用源（仅收 https 地址）'
    return
  }
  let added = 0
  for (const s of parsed) {
    const before = state.sources.length
    addSource(s.name, s.url)
    if (state.sources.length > before) added++
  }
  importMsg.value = `导入完成：新增 ${added} 个，跳过重复 ${parsed.length - added} 个`
  importText.value = ''
}

async function testSource(s: Source) {
  const t0 = performance.now()
  try {
    const resp = await fetch(`/proxy?src=${encodeURIComponent(s.url)}&ac=list&pg=1`)
    if (!resp.ok) throw new Error(`HTTP ${resp.status}`)
    speeds.value[s.url] = Math.round(performance.now() - t0)
    delete speedErr.value[s.url]
  } catch {
    speedErr.value[s.url] = '不可达'
  }
}

async function testAll() {
  testing.value = true
  for (const s of state.sources) await testSource(s)
  testing.value = false
}
</script>

<template>
  <div class="sources card">
    <div class="section">
      <h2>采集源列表（{{ state.sources.length }}）</h2>
      <div class="section-actions">
        <button class="btn" :disabled="testing || !state.sources.length" @click="testAll">
          {{ testing ? '测速中…' : '全部测速' }}
        </button>
        <button class="btn btn-primary" @click="openAdd">添加源</button>
      </div>
    </div>

    <div v-if="!state.sources.length" class="empty">还没有采集源，点右上角「添加源」</div>

    <div v-for="s in state.sources" :key="s.url" class="source-row">
      <template v-if="editing === s.url">
        <input v-model="editName" class="inp" placeholder="名称" />
        <input v-model="editUrl" class="inp" placeholder="接口地址" />
        <button class="btn btn-primary" @click="saveEdit(s.url)">保存</button>
        <button class="btn" @click="editing = null">取消</button>
      </template>

      <template v-else>
        <label class="radio">
          <input
            type="radio"
            name="current"
            :checked="state.currentUrl === s.url"
            @change="state.currentUrl = s.url"
          />
          <div class="source-meta">
            <div class="source-line">
              <span class="source-name">{{ s.name }}</span>
              <div class="row-actions">
                <button class="btn sm" @click="startEdit(s)">修改</button>
                <button class="btn sm btn-ghost danger" @click="removeSource(s.url)">删除</button>
              </div>
            </div>
            <div class="source-url-row">
              <span class="hint source-url">{{ s.url }}</span>
              <span class="speed">
                <span v-if="speedErr[s.url]" class="warn">{{ speedErr[s.url] }}</span>
                <span v-else-if="speeds[s.url] != null" class="ok">{{ speeds[s.url] }} ms</span>
              </span>
            </div>
          </div>
        </label>
      </template>
    </div>

    <p class="hint compliance">合规说明：本应用不内置任何影视源，源由你自行添加并自负其责。</p>
  </div>

  <Teleport to="body">
    <div v-if="showAdd" class="modal-mask" @click="closeAdd">
      <div class="modal card" @click.stop>
        <header class="modal-head">
          <h2>添加采集源</h2>
          <button class="modal-close" @click="closeAdd" aria-label="关闭">×</button>
        </header>

        <div class="modal-body">
          <div class="form-row">
            <input v-model="newName" class="inp" placeholder="名称（留空用域名）" />
            <input v-model="newUrl" class="inp" placeholder="https:// 采集接口地址" />
            <button class="btn btn-primary" @click="submitAdd">添加</button>
          </div>

          <div class="divider">批量导入集合 JSON</div>
          <textarea
            v-model="importText"
            class="inp area"
            rows="6"
            placeholder='[{"name":"源名","url":"https://…"}]'
          ></textarea>
          <div class="form-row">
            <button class="btn btn-primary" @click="submitImport">解析并导入</button>
            <span v-if="importMsg" class="hint">{{ importMsg }}</span>
          </div>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
.sources {
  padding: 20px;
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.section {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

h2 {
  margin: 0;
  font-size: 16px;
}

.source-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  min-width: 0;
  padding: 10px 14px;
  border: 1px solid var(--glass-line);
  border-radius: var(--radius-sm);
  background: var(--glass-1);
  box-shadow: var(--glass-hi);
}

.radio {
  display: flex;
  align-items: center;
  gap: 12px;
  flex: 1;
  min-width: 0;
  overflow: hidden;
  cursor: pointer;
}

.source-meta {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
  flex: 1;
  overflow: hidden;
}

.source-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  min-width: 0;
}

.source-name {
  font-weight: 600;
  font-size: 14px;
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.source-url-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  min-width: 0;
}

.source-url {
  word-break: break-all;
  font-size: 12px;
  color: var(--text-faint);
  flex: 1;
  min-width: 0;
}

.row-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.btn.sm {
  padding: 4px 10px;
  font-size: 12px;
}

.speed {
  display: inline-flex;
  align-items: center;
  justify-content: flex-end;
  flex-shrink: 0;
  font-size: 12px;
}

.add-row {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
  align-items: center;
}

.inp {
  background: var(--glass-2);
  border: 1px solid var(--glass-line);
  border-radius: var(--radius-sm);
  padding: 9px 14px;
  color: var(--text);
  box-shadow: var(--glass-hi);
  transition: border-color 0.2s, background 0.2s;
  flex: 1;
  min-width: 160px;
}

.area {
  width: 100%;
  margin-bottom: 10px;
  resize: vertical;
}

.danger {
  color: var(--danger);
}

.warn {
  color: var(--danger);
}

.ok {
  color: var(--accent);
}

.compliance {
  border-top: 1px solid var(--border);
  padding-top: 14px;
}

.section-actions {
  display: flex;
  gap: 10px;
}

.modal-mask {
  position: fixed;
  inset: 0;
  background: var(--overlay);
  backdrop-filter: blur(10px) saturate(130%);
  -webkit-backdrop-filter: blur(10px) saturate(130%);
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 50;
  padding: 20px;
}

.modal {
  width: 520px;
  max-width: 100%;
  padding: 20px;
}

.modal-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 16px;
}

.modal-close {
  background: none;
  border: 0;
  color: var(--text-sub);
  font-size: 22px;
  line-height: 1;
  cursor: pointer;
}

.modal-close:hover {
  color: var(--text);
}

.modal-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.form-row {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
  align-items: center;
}

.divider {
  color: var(--text-sub);
  font-size: 13px;
}

@media (max-width: 640px) {
  .sources {
    padding: 16px 14px;
  }
  .section {
    flex-wrap: wrap;
  }
  .section-actions {
    width: 100%;
  }
  .inp {
    min-width: 120px;
  }
  .form-row .inp {
    flex: 1 1 100%;
  }
}
</style>


