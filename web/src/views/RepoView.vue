<template>
  <div v-if="error" class="error">{{ error }}</div>
  <template v-else-if="repo">
    <h1>{{ repo.ownerUsername }}/{{ repo.name }}</h1>
    <p>
      <span class="badge" :class="{ private: repo.visibility === 'PRIVATE' }">{{ repo.visibility.toLowerCase() }}</span>
      <span v-if="repo.description"> {{ repo.description }}</span>
    </p>
    <p class="muted">Clone: <code>http://&lt;server&gt;/{{ repo.ownerUsername }}/{{ repo.name }}.git</code></p>
    <p class="muted">Default branch: {{ repo.defaultBranch }}</p>
    <p v-if="repo.forkParent" class="muted">Fork of <router-link :to="`/${repo.forkParent}`">{{ repo.forkParent }}</router-link></p>
    <div class="row">
      <button class="secondary" @click="toggleStar">{{ repo.starred ? '★ Starred' : '☆ Star' }} ({{ repo.starCount || 0 }})</button>
      <button class="secondary" @click="toggleWatch">{{ repo.watching ? 'Watching' : 'Watch' }}</button>
      <button class="secondary" @click="doFork">Fork</button>
      <button v-if="repo.forkOfId" class="secondary" @click="doSyncFork">Sync upstream</button>
    </div>

    <nav class="tabs">
      <router-link :to="{ name: 'repo', params, query: { tab: 'files' } }">Files</router-link>
      <router-link :to="{ name: 'repo', params, query: { tab: 'commits' } }">Commits</router-link>
      <router-link :to="{ name: 'repo', params, query: { tab: 'branches' } }">Branches</router-link>
      <router-link :to="{ name: 'repo', params, query: { tab: 'issues' } }">Issues</router-link>
      <router-link :to="{ name: 'repo', params, query: { tab: 'pulls' } }">Pull requests</router-link>
      <router-link :to="{ name: 'repo', params, query: { tab: 'releases' } }">Releases</router-link>
    </nav>
    <div v-if="tabError" class="error">{{ tabError }}</div>

    <div v-if="tab === 'files'">
      <div class="row">
        <select v-model="refName" @change="loadFiles">
          <option v-for="b in branches" :key="b.name" :value="b.name">{{ b.name }}</option>
        </select>
        <button class="secondary" v-if="path" @click="goUp">.. up</button>
        <span class="muted">{{ path || '/' }}</span>
        <label class="muted" style="margin-left: auto">Upload zip/tar.gz
          <input type="file" accept=".zip,.tar.gz,.tgz" style="width: auto" @change="onUpload" />
        </label>
      </div>
      <table v-if="entries.length">
        <tbody>
          <tr v-for="entry in entries" :key="entry.path">
            <td>{{ entry.isDirectory ? '📁' : '📄' }}</td>
            <td>
              <router-link v-if="entry.isDirectory" :to="{ name: 'repo', params, query: { tab: 'files', ref: refName, path: entry.path } }">{{ entry.name }}</router-link>
              <a v-else href="#" @click.prevent="viewBlob(entry.path)">{{ entry.name }}</a>
            </td>
            <td class="muted">{{ entry.size }}</td>
            <td class="muted"><code>{{ entry.sha.slice(0, 7) }}</code></td>
          </tr>
        </tbody>
      </table>
      <p v-else-if="!filesError" class="muted">Empty directory.</p>
      <p v-if="filesError" class="muted">{{ filesError }}</p>
      <div v-if="selectedBlob">
        <h3>{{ selectedBlob.path }}</h3>
        <pre>{{ selectedBlob.text }}</pre>
      </div>
      <div v-if="readmeHtml" class="card markdown-body" v-html="readmeHtml"></div>
    </div>

    <div v-else-if="tab === 'commits'">
      <table>
        <tbody>
          <tr v-for="commit in commits" :key="commit.sha">
            <td><code>{{ commit.shortSha }}</code></td>
            <td>{{ commit.shortMessage }}</td>
            <td class="muted">{{ commit.authorName }} · {{ formatDate(commit.authorTime) }}</td>
          </tr>
        </tbody>
      </table>
    </div>

    <div v-else-if="tab === 'branches'">
      <ul>
        <li v-for="b in branches" :key="b.name"><code>{{ b.name }}</code> <span class="muted">{{ b.sha.slice(0, 7) }}</span></li>
      </ul>
      <h3>Tags</h3>
      <ul>
        <li v-for="t in tags" :key="t.name"><code>{{ t.name }}</code> <span class="muted">{{ t.sha.slice(0, 7) }}</span></li>
      </ul>
      <form class="row" @submit.prevent="createTag">
        <input v-model="newTag" placeholder="v1.0.0" />
        <button type="submit">Create tag at {{ refName }}</button>
      </form>
    </div>

    <div v-else-if="tab === 'issues'">
      <form @submit.prevent="createIssue" class="card">
        <label>Title</label>
        <input v-model="newIssue.title" />
        <label>Body</label>
        <textarea v-model="newIssue.body" rows="4"></textarea>
        <button type="submit" style="margin-top: 0.5rem">Create issue</button>
      </form>
      <div v-for="issue in issues" :key="issue.id" class="card">
        <router-link :to="{ name: 'issue', params: { ...params, number: String(issue.number) } }">
          #{{ issue.number }} {{ issue.title }}
        </router-link>
        <span class="badge">{{ issue.state.toLowerCase() }}</span>
        <p class="muted">by {{ issue.authorUsername }} · {{ formatDate(issue.createdAt) }}</p>
      </div>
    </div>

    <div v-else-if="tab === 'pulls'">
      <form @submit.prevent="createPull" class="card">
        <label>Title</label>
        <input v-model="newPull.title" />
        <label>Body</label>
        <textarea v-model="newPull.body" rows="3"></textarea>
        <div class="row">
          <label>From (head repository)</label>
          <select v-model="headSource" @change="onHeadSourceChange">
            <option value="self">This repository</option>
            <option v-for="fork in forks" :key="fork.id" :value="String(fork.id)">{{ fork.ownerUsername }}/{{ fork.name }} (fork)</option>
          </select>
          <label>Branch</label>
          <select v-model="newPull.headBranch"><option v-for="b in headBranches" :key="b.name" :value="b.name">{{ b.name }}</option></select>
          <label>Into (base)</label>
          <select v-model="newPull.baseBranch"><option v-for="b in branches" :key="b.name" :value="b.name">{{ b.name }}</option></select>
        </div>
        <button type="submit" style="margin-top: 0.5rem">Create pull request</button>
      </form>
      <form v-if="repo.forkParent" @submit.prevent="createUpstreamPull" class="card">
        <h3>Open a pull request to upstream ({{ repo.forkParent }})</h3>
        <label>Title</label>
        <input v-model="upstreamPull.title" />
        <label>Body</label>
        <textarea v-model="upstreamPull.body" rows="3"></textarea>
        <div class="row">
          <label>From (this fork)</label>
          <select v-model="upstreamPull.headBranch"><option v-for="b in branches" :key="b.name" :value="b.name">{{ b.name }}</option></select>
          <label>Into (upstream)</label>
          <select v-model="upstreamPull.baseBranch"><option v-for="b in upstreamBranches" :key="b.name" :value="b.name">{{ b.name }}</option></select>
        </div>
        <button type="submit" style="margin-top: 0.5rem">Create pull request to upstream</button>
      </form>
      <div v-for="pr in pulls" :key="pr.id" class="card">
        <router-link :to="{ name: 'pull', params: { ...params, number: String(pr.number) } }">
          #{{ pr.number }} {{ pr.title }}
        </router-link>
        <span class="badge">{{ pr.state.toLowerCase() }}</span>
        <p class="muted">{{ pr.headOwner && pr.headRepo ? `${pr.headOwner}/${pr.headRepo}:` : '' }}{{ pr.headBranch }} → {{ pr.baseBranch }} · by {{ pr.authorUsername }}</p>
      </div>
    </div>

    <div v-else-if="tab === 'releases'">
      <form @submit.prevent="createRelease" class="card">
        <label>Tag</label>
        <input v-model="newRelease.tag" placeholder="v1.0.0" />
        <label>Name</label>
        <input v-model="newRelease.name" />
        <label>Body</label>
        <textarea v-model="newRelease.body" rows="3"></textarea>
        <button type="submit" style="margin-top: 0.5rem">Create release</button>
      </form>
      <div v-for="release in releases" :key="release.id" class="card">
        <strong>{{ release.name }}</strong> <code>{{ release.tag }}</code>
        <p>{{ release.body }}</p>
        <p class="muted">{{ formatDate(release.createdAt) }}</p>
      </div>
    </div>
  </template>
</template>

<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import DOMPurify from 'dompurify'
import { marked } from 'marked'
import { api, decodeBase64Utf8, formatDate, type Commit, type FileEntry, type Issue, type PullRequest, type Release, type Repo } from '../api'

const route = useRoute()
const params = { owner: String(route.params.owner), repo: String(route.params.repo) }
const tab = ref((route.query.tab as string) || 'files')
const refName = ref('')
const path = ref((route.query.path as string) || '')
const repo = ref<Repo | null>(null)
const entries = ref<FileEntry[]>([])
const commits = ref<Commit[]>([])
const branches = ref<Array<{ name: string; sha: string }>>([])
const tags = ref<Array<{ name: string; sha: string }>>([])
const issues = ref<Issue[]>([])
const pulls = ref<PullRequest[]>([])
const releases = ref<Release[]>([])
const selectedBlob = ref<{ path: string; text: string } | null>(null)
const readmeHtml = ref('')
const error = ref('')
const tabError = ref('')
const filesError = ref('')
const serverStatus = ref<{ sshPort: number }>({ sshPort: 2222 })
const newTag = ref('')
const newIssue = ref({ title: '', body: '' })
const newPull = ref({ title: '', body: '', headBranch: '', baseBranch: '' })
const newRelease = ref({ tag: '', name: '', body: '' })
const forks = ref<Repo[]>([])
const headSource = ref<string>('self')
const headBranches = ref<Array<{ name: string; sha: string }>>([])
const upstreamBranches = ref<Array<{ name: string; sha: string }>>([])
const upstreamPull = ref({ title: '', body: '', headBranch: '', baseBranch: '' })
const actionMessage = ref('')

async function loadFiles() {
  selectedBlob.value = null
  readmeHtml.value = ''
  filesError.value = ''
  try {
    entries.value = await api.tree(params.owner, params.repo, refName.value, path.value)
  } catch {
    // Empty repositories have no commits/refs yet: keep the repo page
    // usable instead of replacing it with a 404 error page.
    entries.value = []
    filesError.value = 'This repository has no commits yet. Push a branch or upload an archive to get started.'
    return
  }
  for (const candidate of ['README.md', 'README', 'readme.md']) {
    try {
      const blob = await api.blob(params.owner, params.repo, refName.value, candidate)
      readmeHtml.value = DOMPurify.sanitize(await marked.parse(decodeBase64Utf8(blob.contentBase64)))
      break
    } catch {
      // No README at this path/branch.
    }
  }
}

async function viewBlob(p: string) {
  const blob = await api.blob(params.owner, params.repo, refName.value, p)
  selectedBlob.value = { path: p, text: decodeBase64Utf8(blob.contentBase64) }
}

function goUp() {
  path.value = path.value.split('/').slice(0, -1).join('/')
  loadFiles()
}

async function loadTab() {
  try {
    tabError.value = ''
    if (tab.value === 'commits') commits.value = await api.commits(params.owner, params.repo, refName.value)
    if (tab.value === 'issues') issues.value = await api.listIssues(params.owner, params.repo)
    if (tab.value === 'pulls') pulls.value = await api.listPulls(params.owner, params.repo)
    if (tab.value === 'releases') releases.value = await api.listReleases(params.owner, params.repo)
    if (tab.value === 'branches') tags.value = await api.tags(params.owner, params.repo)
  } catch (e) {
    tabError.value = e instanceof Error ? e.message : 'Failed to load'
  }
}

async function onUpload(event: Event) {
  const file = (event.target as HTMLInputElement).files?.[0]
  if (!file) return
  try {
    await api.uploadZip(params.owner, params.repo, file)
    await loadFiles()
  } catch (e) {
    error.value = e instanceof Error ? e.message : 'Upload failed'
  }
}

async function createTag() {
  await api.createTag(params.owner, params.repo, newTag.value, refName.value)
  newTag.value = ''
  tags.value = await api.tags(params.owner, params.repo)
}

async function createIssue() {
  await api.createIssue(params.owner, params.repo, newIssue.value.title, newIssue.value.body)
  newIssue.value = { title: '', body: '' }
  issues.value = await api.listIssues(params.owner, params.repo)
}

async function toggleStar() {
  if (!repo.value) return
  try {
    const status = repo.value.starred ? await api.unstar(params.owner, params.repo) : await api.star(params.owner, params.repo)
    repo.value = { ...repo.value, starred: status.starred, starCount: status.count }
  } catch (e) { actionMessage.value = e instanceof Error ? e.message : 'Star failed'; error.value = actionMessage.value }
}

async function toggleWatch() {
  if (!repo.value) return
  try {
    const status = repo.value.watching ? await api.unwatch(params.owner, params.repo) : await api.watch(params.owner, params.repo)
    repo.value = { ...repo.value, watching: status.watching }
  } catch (e) { error.value = e instanceof Error ? e.message : 'Watch failed' }
}

async function doFork() {
  try {
    const { fork } = await api.forkRepo(params.owner, params.repo)
    window.location.href = `/${fork.ownerUsername}/${fork.name}`
  } catch (e) { error.value = e instanceof Error ? e.message : 'Fork failed' }
}

async function doSyncFork() {
  try {
    const result = await api.syncFork(params.owner, params.repo)
    actionMessage.value = `Synced upstream branches: ${result.syncedBranches.join(', ') || 'none'}`
    error.value = ''
    if (tab.value === 'files') await loadFiles()
    branches.value = await api.branches(params.owner, params.repo)
  } catch (e) { error.value = e instanceof Error ? e.message : 'Sync failed' }
}

async function onHeadSourceChange() {
  if (headSource.value === 'self') {
    headBranches.value = branches.value
    newPull.value.headBranch = branches.value[0]?.name ?? ''
    return
  }
  const fork = forks.value.find((f) => String(f.id) === headSource.value)
  if (!fork) return
  try {
    headBranches.value = await api.branches(fork.ownerUsername, fork.name)
    newPull.value.headBranch = headBranches.value[0]?.name ?? ''
  } catch (e) { error.value = e instanceof Error ? e.message : 'Failed to load fork branches' }
}

async function createPull() {
  const body: Parameters<typeof api.createPull>[2] = { ...newPull.value }
  if (headSource.value !== 'self') {
    const fork = forks.value.find((f) => String(f.id) === headSource.value)
    if (!fork) { error.value = 'Select a head repository'; return }
    body.headOwner = fork.ownerUsername
    body.headRepo = fork.name
  }
  try {
    await api.createPull(params.owner, params.repo, body)
    newPull.value = { title: '', body: '', headBranch: '', baseBranch: '' }
    pulls.value = await api.listPulls(params.owner, params.repo)
  } catch (e) { error.value = e instanceof Error ? e.message : 'Could not create pull request' }
}

async function createUpstreamPull() {
  if (!repo.value?.forkParent) return
  const [parentOwner, parentRepo] = repo.value.forkParent.split('/')
  try {
    await api.createPull(parentOwner, parentRepo, {
      ...upstreamPull.value, headOwner: params.owner, headRepo: params.repo,
    })
    window.location.href = `/${parentOwner}/${parentRepo}?tab=pulls`
  } catch (e) { error.value = e instanceof Error ? e.message : 'Could not create pull request to upstream' }
}

async function createRelease() {
  await api.createRelease(params.owner, params.repo, newRelease.value)
  newRelease.value = { tag: '', name: '', body: '' }
  releases.value = await api.listReleases(params.owner, params.repo)
}

onMounted(async () => {
  try {
    repo.value = await api.getRepo(params.owner, params.repo)
    refName.value = String(route.query.ref || repo.value.defaultBranch)
    branches.value = await api.branches(params.owner, params.repo)
    headBranches.value = branches.value
    if (branches.value.length > 0) {
      newPull.value.headBranch = branches.value[0].name
      newPull.value.baseBranch = repo.value.defaultBranch
      upstreamPull.value.headBranch = branches.value[0].name
    }
    try {
      forks.value = (await api.listRepos(params.owner)).filter((r) => r.forkOfId === repo.value?.id)
    } catch {
      forks.value = []
    }
    if (repo.value.forkParent) {
      const [parentOwner, parentRepo] = repo.value.forkParent.split('/')
      try {
        upstreamBranches.value = await api.branches(parentOwner, parentRepo)
        upstreamPull.value.baseBranch = upstreamBranches.value[0]?.name ?? ''
      } catch {
        upstreamBranches.value = []
      }
    }
    if (tab.value === 'files') await loadFiles()
    await loadTab()
    try {
      serverStatus.value = await api.adminServer()
    } catch {
      // SSH port display is best-effort for non-admins.
    }
  } catch (e) {
    error.value = e instanceof Error ? e.message : 'Repository not found'
  }
})

watch(() => route.query, (q) => {
  tab.value = (q.tab as string) || 'files'
  path.value = (q.path as string) || ''
  if (q.ref) refName.value = q.ref as string
  if (tab.value === 'files') loadFiles()
  else loadTab()
})
</script>
