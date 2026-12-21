<template>
  <div class="stack">
    <div class="row-between">
      <p class="small-text muted">Branch-to-branch reviews. Same-repo PRs live here; fork PRs can target their upstream.</p>
      <span class="badge">{{ pulls.length }} total</span>
    </div>
    <div v-if="isReplica" class="notice warn">Read-only replica. Open pull requests on the primary.</div>

    <details class="card create-panel">
      <summary><span class="row"><AppIcon name="pull" :size="16" /> New pull request</span></summary>
      <form class="form-stack" style="margin-top: 14px" @submit.prevent="createPull">
        <label class="field"><span>Title</span><input v-model="form.title" placeholder="What does this change?" /></label>
        <label class="field"><span>Description</span><textarea v-model="form.body" rows="3" placeholder="Why, and how to review it."></textarea></label>
        <div class="form-grid">
          <label class="field"><span>From repository</span>
            <select v-model="headSource" @change="changeHeadSource">
              <option value="self">This repository</option>
              <option v-for="fork in forks" :key="fork.id" :value="String(fork.id)">{{ fork.ownerUsername }}/{{ fork.name }}</option>
            </select>
          </label>
          <label class="field"><span>From branch</span><select v-model="form.headBranch"><option v-for="b in headBranches" :key="b.name" :value="b.name">{{ b.name }}</option></select></label>
          <label class="field"><span>Into branch</span><select v-model="form.baseBranch"><option v-for="b in branches" :key="b.name" :value="b.name">{{ b.name }}</option></select></label>
        </div>
        <div class="form-actions"><button class="btn" type="submit" :disabled="!form.title.trim() || !form.headBranch || !form.baseBranch || isReplica">Open pull request</button></div>
      </form>
    </details>

    <details v-if="repo.forkParent" class="card create-panel">
      <summary><span class="row"><AppIcon name="arrowRight" :size="16" /> Open a pull request to upstream ({{ repo.forkParent }})</span></summary>
      <form class="form-stack" style="margin-top: 14px" @submit.prevent="createUpstreamPull">
        <label class="field"><span>Title</span><input v-model="upstream.title" placeholder="What does this change?" /></label>
        <label class="field"><span>Description</span><textarea v-model="upstream.body" rows="3"></textarea></label>
        <div class="form-grid">
          <label class="field"><span>From this fork</span><select v-model="upstream.headBranch"><option v-for="b in branches" :key="b.name" :value="b.name">{{ b.name }}</option></select></label>
          <label class="field"><span>Into upstream</span><select v-model="upstream.baseBranch"><option v-for="b in upstreamBranches" :key="b.name" :value="b.name">{{ b.name }}</option></select></label>
        </div>
        <div class="form-actions"><button class="btn" type="submit" :disabled="!upstream.title.trim() || !upstream.headBranch || !upstream.baseBranch || isReplica">Open upstream pull request</button></div>
      </form>
    </details>

    <p v-if="error" class="error">{{ error }}</p>
    <div v-if="loading" class="loading">Loading pull requests</div>
    <div v-else-if="pulls.length" class="stack" style="gap: 10px">
      <router-link v-for="pr in pulls" :key="pr.id" class="card issue-row" :to="{ name: 'pull', params: { owner, repo: repoName, number: String(pr.number) } }">
        <span class="issue-state" :class="pr.state.toLowerCase()"><AppIcon :name="pr.state === 'MERGED' ? 'check' : 'pull'" :size="16" /></span>
        <div class="grow">
          <div class="row-between" style="align-items: flex-start">
            <h3>#{{ pr.number }} {{ pr.title }}</h3>
            <span class="badge" :class="pr.state === 'OPEN' ? 'ok' : ''">{{ pr.state.toLowerCase() }}</span>
          </div>
          <p class="small-text faint" style="margin-top: 5px">{{ pr.headOwner && pr.headRepo ? pr.headOwner + '/' + pr.headRepo + ':' : '' }}{{ pr.headBranch }} → {{ pr.baseBranch }} · by {{ pr.authorUsername }} · {{ timeAgo(pr.createdAt) }}</p>
        </div>
      </router-link>
    </div>
    <EmptyState v-else title="No pull requests yet." text="Work on a branch, then open a pull request to review and merge it." icon="pull" />
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api, type PullRequest, type Repo } from '../../api'
import { timeAgo } from '../../format'
import { isReplica } from '../../site'
import { toastError } from '../../toast'
import AppIcon from '../AppIcon.vue'
import EmptyState from '../EmptyState.vue'

const props = defineProps<{ owner: string; repoName: string; repo: Repo; branches: Array<{ name: string; sha: string }> }>()
const router = useRouter()
const pulls = ref<PullRequest[]>([])
const forks = ref<Repo[]>([])
const loading = ref(true)
const error = ref('')
const headSource = ref('self')
const headBranches = ref<Array<{ name: string; sha: string }>>([...props.branches])
const form = reactive({ title: '', body: '', headBranch: props.branches[0]?.name || '', baseBranch: props.repo.defaultBranch || props.branches[0]?.name || '' })
const upstream = reactive({ title: '', body: '', headBranch: props.branches[0]?.name || '', baseBranch: '' })
const upstreamBranches = ref<Array<{ name: string; sha: string }>>([])

async function loadPulls() {
  loading.value = true; error.value = ''
  try { pulls.value = await api.listPulls(props.owner, props.repoName) }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not load pull requests' }
  finally { loading.value = false }
}

async function loadForks() {
  try { forks.value = (await api.listRepos()).filter((r) => r.forkOfId === props.repo.id) }
  catch { forks.value = [] }
}

async function changeHeadSource() {
  if (headSource.value === 'self') { headBranches.value = [...props.branches]; form.headBranch = props.branches[0]?.name || ''; return }
  const fork = forks.value.find((f) => String(f.id) === headSource.value)
  if (!fork) return
  try {
    headBranches.value = await api.branches(fork.ownerUsername, fork.name)
    form.headBranch = headBranches.value[0]?.name || ''
  } catch (e) { error.value = e instanceof Error ? e.message : 'Could not load fork branches' }
}

async function createPull() {
  error.value = ''
  const body: Parameters<typeof api.createPull>[2] = { ...form }
  if (headSource.value !== 'self') {
    const fork = forks.value.find((f) => String(f.id) === headSource.value)
    if (!fork) { error.value = 'Select a head repository'; return }
    body.headOwner = fork.ownerUsername; body.headRepo = fork.name
  }
  try {
    await api.createPull(props.owner, props.repoName, body)
    form.title = ''; form.body = ''
    await loadPulls()
  } catch (e) { error.value = e instanceof Error ? e.message : 'Could not create pull request' }
}

async function createUpstreamPull() {
  if (!props.repo.forkParent) return
  const [parentOwner, parentRepo] = props.repo.forkParent.split('/')
  try {
    await api.createPull(parentOwner, parentRepo, { ...upstream, headOwner: props.owner, headRepo: props.repoName })
    await router.push({ name: 'repo', params: { owner: parentOwner, repo: parentRepo }, query: { tab: 'pulls' } })
  } catch (e) { toastError(e, 'Could not create upstream pull request') }
}

onMounted(async () => {
  await Promise.all([loadPulls(), loadForks()])
  if (props.repo.forkParent) {
    const [parentOwner, parentRepo] = props.repo.forkParent.split('/')
    try {
      upstreamBranches.value = await api.branches(parentOwner, parentRepo)
      upstream.baseBranch = upstreamBranches.value[0]?.name || ''
    } catch { upstreamBranches.value = [] }
  }
})
</script>
