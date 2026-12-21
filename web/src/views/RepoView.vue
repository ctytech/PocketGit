<template>
  <div>
    <div v-if="loading" class="loading">Loading repository</div>
    <div v-else-if="error" class="card">
      <h2>Repository not found</h2>
      <p class="muted" style="margin-top: 6px">{{ error }}</p>
      <div class="form-actions"><router-link class="btn secondary" :to="{ name: 'repositories' }">All repositories</router-link></div>
    </div>
    <template v-else-if="repo">
      <nav class="breadcrumbs" aria-label="Breadcrumb">
        <router-link :to="{ name: 'repositories' }">Repositories</router-link><span>/</span><span>{{ owner }}</span><span>/</span><span>{{ repoName }}</span>
      </nav>

      <header class="repo-hero glass">
        <div class="repo-hero-main">
          <div class="repo-identity">
            <span class="repo-mark"><AppIcon name="repos" :size="22" /></span>
            <div>
              <p class="eyebrow">{{ repo.ownerOrgId ? 'Organization repository' : 'Repository' }}</p>
              <h1 class="repo-title">{{ owner }}<span class="owner-divider">/</span>{{ repoName }}</h1>
            </div>
          </div>
          <p v-if="repo.description" class="lede">{{ repo.description }}</p>
          <div class="repo-chips">
            <span class="badge" :class="repo.visibility === 'PRIVATE' ? 'private' : ''"><AppIcon :name="repo.visibility === 'PRIVATE' ? 'lock' : 'globe'" :size="11" /> {{ repo.visibility.toLowerCase() }}</span>
            <span class="badge accent"><AppIcon name="branch" :size="11" /> {{ repo.defaultBranch }}</span>
            <span class="badge">Updated {{ timeAgo(repo.updatedAt) }}</span>
            <router-link v-if="repo.forkParent" class="badge accent" :to="'/' + repo.forkParent">fork of {{ repo.forkParent }}</router-link>
          </div>
        </div>
        <div class="repo-actions">
          <button class="btn secondary small" :class="{ 'is-on': repo.starred }" type="button" @click="toggleStar">
            <AppIcon name="star" :size="15" /> {{ repo.starred ? 'Starred' : 'Star' }} <span class="count">{{ repo.starCount || 0 }}</span>
          </button>
          <button class="btn secondary small" :class="{ 'is-on': repo.watching }" type="button" :title="'Follow puts this repository in your Following activity'" @click="toggleFollow">
            <AppIcon name="eye" :size="15" /> {{ repo.watching ? 'Following' : 'Follow' }}
          </button>
          <button class="btn secondary small" type="button" @click="doFork"><AppIcon name="fork" :size="15" /> Fork</button>
          <button v-if="repo.forkOfId" class="btn secondary small" type="button" :disabled="syncing" @click="syncUpstream">{{ syncing ? 'Syncing…' : 'Sync upstream' }}</button>
        </div>
      </header>

      <div class="repo-layout">
        <div class="repo-main">
          <nav class="tabs" aria-label="Repository sections">
            <router-link v-for="item in tabs" :key="item.id" class="tab" :class="{ active: tab === item.id }" :to="tabTo(item.id)">
              <AppIcon :name="item.icon" :size="15" /> {{ item.label }}
            </router-link>
          </nav>
          <component :is="activeComponent" v-bind="tabProps" />
        </div>

        <aside class="repo-side">
          <section class="card">
            <p class="eyebrow">Clone</p>
            <h3 style="margin-top: 5px">Bring it to your machine</h3>
            <div class="clone-line">
              <code>{{ httpClone }}</code>
              <button class="icon-btn" type="button" aria-label="Copy HTTPS clone URL" title="Copy HTTPS clone URL" @click="copyClone(httpClone)"><AppIcon name="copy" :size="15" /></button>
            </div>
            <details class="clone-more">
              <summary>SSH clone URL</summary>
              <div class="clone-line"><code>{{ sshClone }}</code><button class="icon-btn" type="button" aria-label="Copy SSH clone URL" @click="copyClone(sshClone)"><AppIcon name="copy" :size="15" /></button></div>
            </details>
            <p class="small-text faint" style="margin-top: 10px">HTTPS needs your password or a <router-link :to="{ name: 'account' }">personal access token</router-link>.</p>
          </section>

          <section class="card">
            <p class="eyebrow">Repository data</p>
            <div class="side-data">
              <div class="data-pair"><span>Default branch</span><strong>{{ repo.defaultBranch }}</strong></div>
              <div class="data-pair"><span>Visibility</span><strong>{{ repo.visibility.toLowerCase() }}</strong></div>
              <div class="data-pair"><span>Created</span><strong>{{ timeAgo(repo.createdAt) }}</strong></div>
              <div class="data-pair"><span>Last update</span><strong>{{ timeAgo(repo.updatedAt) }}</strong></div>
            </div>
          </section>

          <section class="card quiet-card">
            <p class="eyebrow">Keep a copy</p>
            <p class="small-text muted" style="margin-top: 6px">Download a ZIP of <strong>{{ downloadRef }}</strong> or pair a backup phone from the host console.</p>
            <a class="btn secondary small block" style="margin-top: 11px" :href="downloadUrl"><AppIcon name="download" :size="14" /> Download ZIP</a>
          </section>
        </aside>
      </div>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, defineAsyncComponent, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, type Repo } from '../api'
import { currentUser } from '../auth'
import { siteInfo } from '../site'
import { timeAgo } from '../format'
import { copyText } from '../clipboard'
import { toast, toastError } from '../toast'
import AppIcon from '../components/AppIcon.vue'

const route = useRoute()
const router = useRouter()
const owner = computed(() => String(route.params.owner))
const repoName = computed(() => String(route.params.repo))
const repo = ref<Repo | null>(null)
const branches = ref<Array<{ name: string; sha: string }>>([])
const loading = ref(true)
const error = ref('')
const syncing = ref(false)

const tabs = [
  { id: 'files', label: 'Files', icon: 'file' },
  { id: 'commits', label: 'Commits', icon: 'commit' },
  { id: 'branches', label: 'Branches', icon: 'branch' },
  { id: 'issues', label: 'Issues', icon: 'issue' },
  { id: 'pulls', label: 'Pull requests', icon: 'pull' },
  { id: 'releases', label: 'Releases', icon: 'release' },
  { id: 'lfs', label: 'Large files', icon: 'download' },
  { id: 'settings', label: 'Settings', icon: 'sliders' },
]
const validTab = new Set(tabs.map((t) => t.id))
const tab = computed(() => { const value = typeof route.query.tab === 'string' ? route.query.tab : 'files'; return validTab.has(value) ? value : 'files' })

const tabComponents = {
  files: defineAsyncComponent(() => import('../components/repo/RepoFilesTab.vue')),
  commits: defineAsyncComponent(() => import('../components/repo/RepoCommitsTab.vue')),
  branches: defineAsyncComponent(() => import('../components/repo/RepoBranchesTab.vue')),
  issues: defineAsyncComponent(() => import('../components/repo/RepoIssuesTab.vue')),
  pulls: defineAsyncComponent(() => import('../components/repo/RepoPullsTab.vue')),
  releases: defineAsyncComponent(() => import('../components/repo/RepoReleasesTab.vue')),
  lfs: defineAsyncComponent(() => import('../components/repo/RepoLfsTab.vue')),
  settings: defineAsyncComponent(() => import('../components/repo/RepoSettingsTab.vue')),
}
const activeComponent = computed<any>(() => tabComponents[tab.value as keyof typeof tabComponents])

const tabProps = computed<Record<string, unknown>>(() => {
  const base: Record<string, unknown> = { owner: owner.value, repoName: repoName.value }
  if (['files', 'commits', 'branches', 'pulls'].includes(tab.value) && repo.value) base.repo = repo.value
  if (['files', 'branches', 'pulls'].includes(tab.value)) base.branches = branches.value
  if (tab.value === 'settings' && repo.value) base.repo = repo.value
  base.onChanged = refreshMeta
  return base
})

const downloadRef = computed(() => (typeof route.query.ref === 'string' && route.query.ref) || repo.value?.defaultBranch || 'main')
const downloadUrl = computed(() => api.archiveUrl(owner.value, repoName.value, downloadRef.value))
const httpClone = computed(() => window.location.origin + '/' + owner.value + '/' + repoName.value + '.git')
const sshClone = computed(() => 'ssh://git@' + window.location.hostname + ':' + (siteInfo.value?.sshPort || 2222) + '/' + owner.value + '/' + repoName.value + '.git')

function tabTo(id: string) {
  return { name: 'repo' as const, params: { owner: owner.value, repo: repoName.value }, query: { ...route.query, tab: id } }
}

async function load() {
  loading.value = true; error.value = ''
  try {
    const [r, b] = await Promise.all([
      api.getRepo(owner.value, repoName.value),
      api.branches(owner.value, repoName.value).catch(() => [] as Array<{ name: string; sha: string }>),
    ])
    repo.value = r; branches.value = b
  } catch (e) { error.value = e instanceof Error ? e.message : 'Could not load repository' }
  finally { loading.value = false }
}

async function refreshMeta() {
  try {
    repo.value = await api.getRepo(owner.value, repoName.value)
    branches.value = await api.branches(owner.value, repoName.value).catch(() => branches.value)
  } catch { /* keep current state */ }
}

async function toggleStar() {
  if (!repo.value) return
  if (!currentUser.value) { toast('Log in to star a repository'); return }
  try {
    const s = repo.value.starred ? await api.unstar(owner.value, repoName.value) : await api.star(owner.value, repoName.value)
    repo.value = { ...repo.value, starred: s.starred, starCount: s.count }
  } catch (e) { toastError(e, 'Could not update star') }
}

async function toggleFollow() {
  if (!repo.value) return
  if (!currentUser.value) { toast('Log in to follow a repository'); return }
  try {
    const s = repo.value.watching ? await api.unwatch(owner.value, repoName.value) : await api.watch(owner.value, repoName.value)
    repo.value = { ...repo.value, watching: s.watching }
    toast(s.watching ? 'Following — it now appears in the Following activity view' : 'Unfollowed')
  } catch (e) { toastError(e, 'Could not update follow') }
}

async function doFork() {
  try {
    const { fork } = await api.forkRepo(owner.value, repoName.value)
    await router.push('/' + fork.ownerUsername + '/' + fork.name)
  } catch (e) { toastError(e, 'Could not fork repository') }
}

async function syncUpstream() {
  syncing.value = true
  try {
    const result = await api.syncFork(owner.value, repoName.value)
    toast('Synced upstream branches: ' + (result.syncedBranches.join(', ') || 'none'), 'success')
    await refreshMeta()
  } catch (e) { toastError(e, 'Could not sync upstream') }
  finally { syncing.value = false }
}

async function copyClone(text: string) {
  const ok = await copyText(text)
  toast(ok ? 'Clone URL copied' : 'Could not copy — select the text manually', ok ? 'success' : 'error')
}

onMounted(load)
</script>
