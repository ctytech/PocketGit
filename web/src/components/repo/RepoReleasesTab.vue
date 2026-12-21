<template>
  <div class="stack">
    <div class="row-between">
      <p class="small-text muted">Tag a commit, publish notes and attach build artifacts.</p>
      <span class="badge">{{ releases.length }} releases</span>
    </div>
    <div v-if="isReplica" class="notice warn">Read-only replica. Create releases and upload assets on the primary.</div>
    <details class="card create-panel">
      <summary><span class="row"><AppIcon name="release" :size="16" /> New release</span></summary>
      <form class="form-stack" style="margin-top: 14px" @submit.prevent="createRelease">
        <div class="form-grid">
          <label class="field"><span>Tag</span><input v-model="form.tag" placeholder="v1.0.0" /></label>
          <label class="field"><span>Name</span><input v-model="form.name" placeholder="First stable release" /></label>
        </div>
        <label class="field"><span>Release notes</span><textarea v-model="form.body" rows="4" placeholder="What is new in this release?"></textarea></label>
        <div class="form-actions"><button class="btn" type="submit" :disabled="!form.tag.trim() || !form.name.trim() || isReplica">Create release</button></div>
      </form>
      <p v-if="error" class="error" style="margin-top: 8px">{{ error }}</p>
    </details>
    <div v-if="loading" class="loading">Loading releases</div>
    <div v-else-if="releases.length" class="stack">
      <article v-for="release in releases" :key="release.id" class="card release-card">
        <div class="row-between">
          <div><p class="eyebrow">Release</p><h3 style="font-size: 1.1rem">{{ release.name }}</h3></div>
          <code>{{ release.tag }}</code>
        </div>
        <p class="small-text faint" style="margin-top: 4px">{{ timeAgo(release.createdAt) }}</p>
        <MarkdownView v-if="release.body" :source="release.body" compact />
        <hr class="rule" />
        <div class="row-between">
          <p class="eyebrow">Assets</p>
          <label class="btn secondary tiny" :class="{ disabled: uploading === release.tag }">
            <AppIcon name="upload" :size="13" /> {{ uploading === release.tag ? 'Uploading…' : 'Attach file' }}
            <input type="file" style="display: none" :disabled="uploading === release.tag || isReplica" @change="uploadAsset(release, $event)" />
          </label>
        </div>
        <div v-if="assetsByTag[release.tag]?.length" class="stack" style="gap: 6px; margin-top: 10px">
          <a v-for="asset in assetsByTag[release.tag]" :key="asset.id" class="asset-row" :href="api.releaseAssetUrl(owner, repoName, release.tag, asset.id)">
            <span class="row"><AppIcon name="file" :size="15" /> {{ asset.filename }}</span>
            <span class="small-text faint">{{ formatBytes(asset.sizeBytes) }} · <AppIcon name="download" :size="13" /></span>
          </a>
        </div>
        <p v-else class="small-text faint" style="margin-top: 8px">No assets attached to this release.</p>
      </article>
    </div>
    <EmptyState v-else title="No releases yet." text="Create a release to package a tag with notes and downloadable build assets." icon="release" />
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { api, type Release, type ReleaseAsset } from '../../api'
import { formatBytes, timeAgo } from '../../format'
import { isReplica } from '../../site'
import { toast, toastError } from '../../toast'
import AppIcon from '../AppIcon.vue'
import EmptyState from '../EmptyState.vue'
import MarkdownView from '../MarkdownView.vue'

const props = defineProps<{ owner: string; repoName: string }>()
const releases = ref<Release[]>([])
const assetsByTag = ref<Record<string, ReleaseAsset[]>>({})
const loading = ref(true)
const error = ref('')
const form = reactive({ tag: '', name: '', body: '' })
const uploading = ref<string | null>(null)

async function load() {
  loading.value = true; error.value = ''
  try {
    releases.value = await api.listReleases(props.owner, props.repoName)
    const pairs = await Promise.all(releases.value.map(async (release) => {
      try { return [release.tag, (await api.releaseDetail(props.owner, props.repoName, release.tag)).assets] as const }
      catch { return [release.tag, [] as ReleaseAsset[]] as const }
    }))
    assetsByTag.value = Object.fromEntries(pairs)
  } catch (e) { error.value = e instanceof Error ? e.message : 'Could not load releases' }
  finally { loading.value = false }
}

async function createRelease() {
  error.value = ''
  try {
    await api.createRelease(props.owner, props.repoName, { tag: form.tag.trim(), name: form.name.trim(), body: form.body })
    form.tag = ''; form.name = ''; form.body = ''
    toast('Release created', 'success')
    await load()
  } catch (e) { error.value = e instanceof Error ? e.message : 'Could not create release' }
}

async function uploadAsset(release: Release, event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  uploading.value = release.tag
  try {
    await api.uploadReleaseAsset(props.owner, props.repoName, release.tag, file)
    assetsByTag.value[release.tag] = (await api.releaseDetail(props.owner, props.repoName, release.tag)).assets
    toast('Asset attached to ' + release.tag, 'success')
  } catch (e) { toastError(e, 'Asset upload failed') }
  finally { uploading.value = null; input.value = '' }
}

onMounted(load)
</script>
