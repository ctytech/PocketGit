<template>
  <div class="stack">
    <div class="files-toolbar">
      <label class="branch-picker">
        <AppIcon name="branch" :size="16" />
        <select :value="refName" :disabled="!branches.length" aria-label="Branch" @change="onBranchChange">
          <option v-if="!branches.length" :value="refName">{{ refName }}</option>
          <option v-for="b in branches" :key="b.name" :value="b.name">{{ b.name }}</option>
        </select>
      </label>
      <div class="row" style="margin-left: auto">
        <label class="btn secondary small upload-btn">
          <AppIcon name="upload" :size="15" /> {{ uploading ? 'Uploading…' : 'Upload archive' }}
          <input type="file" accept=".zip,.tar.gz,.tgz" :disabled="uploading" @change="onUpload" />
        </label>
        <a class="btn secondary small" :href="archiveUrl" download><AppIcon name="download" :size="15" /> ZIP</a>
      </div>
    </div>

    <nav v-if="path" class="crumbs" aria-label="Breadcrumb">
      <router-link :to="{ query: { ...route.query, path: '' } }">root</router-link>
      <template v-for="seg in segments" :key="seg.path"><span>/</span><router-link :to="{ query: { ...route.query, path: seg.path } }">{{ seg.name }}</router-link></template>
    </nav>

    <section v-if="selected" class="card blob-panel">
      <div class="row-between" style="margin-bottom: 10px">
        <div><p class="eyebrow">File preview</p><h3>{{ selected.path }}</h3></div>
        <button class="icon-btn" type="button" aria-label="Close preview" @click="selected = null"><AppIcon name="close" :size="16" /></button>
      </div>
      <p v-if="selected.binary" class="small-text muted">This looks like a binary file ({{ formatBytes(selected.size) }}). Download the repository ZIP to inspect it.</p>
      <pre v-else class="code-block">{{ selected.text }}</pre>
    </section>

    <div v-if="loading" class="loading">Reading the tree</div>
    <template v-else-if="entries.length">
      <div class="table-wrap">
        <table class="table file-table">
          <thead><tr><th>Name</th><th class="hide-narrow">Size</th><th class="hide-narrow">Object</th></tr></thead>
          <tbody>
            <tr v-for="entry in entries" :key="entry.path">
              <td>
                <span class="file-icon"><AppIcon :name="entry.isDirectory ? 'folder' : 'file'" :size="16" /></span>
                <router-link v-if="entry.isDirectory" :to="{ query: { ...route.query, path: entry.path } }">{{ entry.name }}</router-link>
                <button v-else class="file-link" type="button" @click="viewBlob(entry)">{{ entry.name }}</button>
              </td>
              <td class="hide-narrow muted">{{ entry.isDirectory ? '—' : formatBytes(entry.size) }}</td>
              <td class="hide-narrow"><code>{{ entry.sha.slice(0, 7) }}</code></td>
            </tr>
          </tbody>
        </table>
      </div>
    </template>
    <EmptyState v-else-if="isEmptyRepo" title="No commits yet." text="Push a branch from your computer or upload a zip/tar.gz archive to make the first commit." icon="repos" />
    <EmptyState v-else-if="treeError" title="Could not read this tree." :text="treeError" icon="warning" />
    <EmptyState v-else title="This folder is empty." text="There are no files at this path." icon="folder" />

    <section v-if="readmeSource" class="card readme-card">
      <p class="eyebrow">README</p>
      <MarkdownView :source="readmeSource" />
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ApiError, api, type FileEntry, type Repo } from '../../api'
import { decodeBase64Utf8, formatBytes } from '../../format'
import { toast, toastError } from '../../toast'
import AppIcon from '../AppIcon.vue'
import EmptyState from '../EmptyState.vue'
import MarkdownView from '../MarkdownView.vue'

const props = defineProps<{ owner: string; repoName: string; repo: Repo; branches: Array<{ name: string; sha: string }> }>()
const emit = defineEmits<{ (e: 'changed'): void }>()
const route = useRoute()
const router = useRouter()

const entries = ref<FileEntry[]>([])
const loading = ref(true)
const treeError = ref('')
const readmeSource = ref('')
const selected = ref<{ path: string; text: string; size: number; binary: boolean } | null>(null)
const uploading = ref(false)
let loadId = 0

const refName = computed(() => (typeof route.query.ref === 'string' && route.query.ref) || props.repo.defaultBranch)
const path = computed(() => (typeof route.query.path === 'string' ? route.query.path : ''))
const segments = computed(() => {
  const out: Array<{ name: string; path: string }> = []
  let acc = ''
  for (const part of path.value.split('/').filter(Boolean)) { acc = acc ? acc + '/' + part : part; out.push({ name: part, path: acc }) }
  return out
})
const archiveUrl = computed(() => api.archiveUrl(props.owner, props.repoName, refName.value))
const isEmptyRepo = computed(() => props.branches.length === 0)

function onBranchChange(event: Event) {
  const value = (event.target as HTMLSelectElement).value
  const query = { ...route.query, ref: value, path: '' }
  router.push({ query })
}

async function load() {
  const id = ++loadId
  loading.value = true; treeError.value = ''; readmeSource.value = ''; selected.value = null
  try {
    const list = await api.tree(props.owner, props.repoName, refName.value, path.value)
    if (id !== loadId) return
    entries.value = list
  } catch (e) {
    if (id !== loadId) return
    entries.value = []
    treeError.value = e instanceof Error ? e.message : 'Could not load files'
  } finally {
    if (id === loadId) loading.value = false
  }
  if (id !== loadId || path.value) return
  for (const candidate of ['README.md', 'README', 'readme.md']) {
    try {
      const blob = await api.blob(props.owner, props.repoName, refName.value, candidate)
      if (id === loadId) readmeSource.value = decodeBase64Utf8(blob.contentBase64)
      break
    } catch { /* try next name */ }
  }
}

watch([() => refName.value, () => path.value], load, { immediate: true })

async function viewBlob(entry: FileEntry) {
  try {
    const blob = await api.blob(props.owner, props.repoName, refName.value, entry.path)
    const text = decodeBase64Utf8(blob.contentBase64)
    selected.value = { path: entry.path, text, size: blob.size, binary: text.includes('\u0000') }
  } catch (e) {
    // The server refuses to hand out files past its preview limit; say so instead of "could not read".
    toastError(e, e instanceof ApiError && e.status === 413 ? 'This file is too large to preview' : 'Could not read the file')
  }
}

async function onUpload(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  uploading.value = true
  try {
    await api.uploadZip(props.owner, props.repoName, file)
    toast('Archive committed', 'success')
    emit('changed')
    await load()
  } catch (e) { toastError(e, 'Upload failed') }
  finally { uploading.value = false; input.value = '' }
}
</script>
