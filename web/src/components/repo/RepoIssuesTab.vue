<template>
  <div class="stack">
    <div class="row-between">
      <div class="tabs" role="tablist" aria-label="Issue state">
        <button v-for="s in states" :key="s.id" class="tab" :class="{ active: state === s.id }" type="button" @click="state = s.id">{{ s.label }}</button>
      </div>
      <span class="badge">{{ issues.length }} shown</span>
    </div>
    <div v-if="isReplica" class="notice warn">Read-only replica. Create issues on the primary.</div>
    <details class="card create-panel">
      <summary><span class="row"><AppIcon name="plus" :size="16" /> New issue</span></summary>
      <form class="form-stack" style="margin-top: 14px" @submit.prevent="createIssue">
        <label class="field"><span>Title</span><input v-model="title" placeholder="Something that should change" /></label>
        <label class="field"><span>Description</span><textarea v-model="body" rows="4" placeholder="Add context, steps, or a sketch…"></textarea></label>
        <p v-if="error" class="error">{{ error }}</p>
        <div class="form-actions"><button class="btn" type="submit" :disabled="!title.trim() || isReplica">Open issue</button></div>
      </form>
    </details>
    <div v-if="loading" class="loading">Loading issues</div>
    <div v-else-if="issues.length" class="stack" style="gap: 10px">
      <router-link v-for="issue in issues" :key="issue.id" class="card issue-row" :to="{ name: 'issue', params: { owner, repo: repoName, number: String(issue.number) } }">
        <span class="issue-state" :class="issue.state.toLowerCase()"><AppIcon :name="issue.state === 'OPEN' ? 'issue' : 'check'" :size="16" /></span>
        <div class="grow">
          <div class="row-between" style="align-items: flex-start">
            <h3>#{{ issue.number }} {{ issue.title }}</h3>
            <span class="badge" :class="issue.state === 'OPEN' ? 'ok' : ''">{{ issue.state.toLowerCase() }}</span>
          </div>
          <p class="small-text faint" style="margin-top: 5px">by {{ issue.authorUsername }} · {{ timeAgo(issue.createdAt) }}</p>
        </div>
      </router-link>
    </div>
    <EmptyState v-else :title="state === 'all' ? 'No issues yet.' : 'Nothing here.'" text="Use issues as a lightweight personal to-do list for this repository." icon="issue" />
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { api, type Issue } from '../../api'
import { timeAgo } from '../../format'
import { isReplica } from '../../site'
import AppIcon from '../AppIcon.vue'
import EmptyState from '../EmptyState.vue'

const props = defineProps<{ owner: string; repoName: string }>()
const states = [{ id: 'all', label: 'All' }, { id: 'open', label: 'Open' }, { id: 'closed', label: 'Closed' }]
const state = ref('all')
const issues = ref<Issue[]>([])
const loading = ref(true)
const error = ref('')
const title = ref('')
const body = ref('')

async function load() {
  loading.value = true; error.value = ''
  try { issues.value = await api.listIssues(props.owner, props.repoName, state.value) }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not load issues' }
  finally { loading.value = false }
}
async function createIssue() {
  error.value = ''
  try {
    await api.createIssue(props.owner, props.repoName, title.value.trim(), body.value)
    title.value = ''; body.value = ''; state.value = 'all'
    await load()
  } catch (e) { error.value = e instanceof Error ? e.message : 'Could not create issue' }
}
watch(state, load)
onMounted(load)
</script>
