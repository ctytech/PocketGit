<template>
  <div class="stack">
    <div class="grid grid-3">
      <div class="card stat-card"><div class="stat-value">{{ status?.objects.length ?? 0 }}</div><div class="stat-label">LFS objects</div></div>
      <div class="card stat-card"><div class="stat-value">{{ formatBytes(status?.totalBytes ?? 0) }}</div><div class="stat-label">Stored bytes</div></div>
      <div class="card stat-card"><div class="stat-value">{{ formatBytes(status?.limitBytes ?? 0) }}</div><div class="stat-label">Per-object limit</div></div>
    </div>
    <div v-if="error" class="notice bad">{{ error }}</div>
    <div v-if="loading" class="loading">Loading LFS objects</div>
    <template v-else>
      <div v-if="status?.objects.length" class="table-wrap">
        <table class="table">
          <thead><tr><th>Object id (SHA-256)</th><th>Size</th><th class="hide-narrow">Added</th></tr></thead>
          <tbody>
            <tr v-for="obj in status.objects" :key="obj.oid">
              <td><code :title="obj.oid">{{ obj.oid.slice(0, 12) }}…{{ obj.oid.slice(-6) }}</code></td>
              <td>{{ formatBytes(obj.size) }}</td>
              <td class="hide-narrow muted">{{ formatDate(obj.createdAt) }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <EmptyState v-else title="No large files yet." text="Track large binaries with Git LFS — their pointers stay in git and the bytes are stored here." icon="file" />
    </template>
    <section class="card">
      <h3>Use Git LFS with this repository</h3>
      <p class="small-text muted" style="margin: 5px 0 12px">Install Git LFS on the computer where you work, then point it at the remote below. LFS objects are included in phone-to-phone backup sync.</p>
      <pre class="code-block">git lfs install
git lfs track "*.psd"
git add .gitattributes
git add design.psd
git commit -m "Add design source"
git push origin main</pre>
      <p class="small-text faint" style="margin-top: 10px">Batch uploads use the same password, personal access token or pairing token as git over HTTP. File locking is not supported.</p>
    </section>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { api, type LfsStatus } from '../../api'
import { formatBytes, formatDate } from '../../format'
import AppIcon from '../AppIcon.vue'
import EmptyState from '../EmptyState.vue'

const props = defineProps<{ owner: string; repoName: string }>()
const status = ref<LfsStatus | null>(null)
const loading = ref(true)
const error = ref('')

onMounted(async () => {
  try { status.value = await api.lfsStatus(props.owner, props.repoName) }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not load LFS objects' }
  finally { loading.value = false }
})
</script>
