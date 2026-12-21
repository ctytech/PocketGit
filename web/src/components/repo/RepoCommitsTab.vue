<template>
  <div class="stack">
    <div class="row-between">
      <p class="eyebrow">History on {{ refName }}</p>
      <span class="badge">{{ commits.length }} commits</span>
    </div>
    <div v-if="error" class="notice bad">{{ error }}</div>
    <div v-if="loading" class="loading">Loading commits</div>
    <div v-else-if="commits.length" class="card timeline-card">
      <article v-for="commit in commits" :key="commit.sha" class="commit-item">
        <span class="commit-dot"><AppIcon name="commit" :size="15" /></span>
        <div class="grow">
          <div class="row-between" style="align-items: flex-start">
            <p class="commit-message">{{ commit.shortMessage }}</p>
            <code>{{ commit.shortSha }}</code>
          </div>
          <p class="small-text faint" style="margin-top: 4px">{{ commit.authorName }} · {{ timeAgo(commit.authorTime) }}<span v-if="commit.parentShas.length > 1"> · merge</span></p>
          <details v-if="commit.message !== commit.shortMessage" class="commit-more"><summary>Full message</summary><pre class="code-block">{{ commit.message }}</pre></details>
        </div>
      </article>
    </div>
    <EmptyState v-else title="No commits yet." text="Upload an archive or push a branch from your computer." icon="commit" />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { api, type Commit, type Repo } from '../../api'
import { timeAgo } from '../../format'
import AppIcon from '../AppIcon.vue'
import EmptyState from '../EmptyState.vue'

const props = defineProps<{ owner: string; repoName: string; repo: Repo }>()
const route = useRoute()
const commits = ref<Commit[]>([])
const loading = ref(true)
const error = ref('')
const refName = computed(() => (typeof route.query.ref === 'string' && route.query.ref) || props.repo.defaultBranch)

onMounted(async () => {
  try { commits.value = await api.commits(props.owner, props.repoName, refName.value) }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not load commits' }
  finally { loading.value = false }
})
</script>
