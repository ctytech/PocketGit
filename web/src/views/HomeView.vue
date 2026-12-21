<template>
  <div v-if="user">
    <section class="hero glass">
      <p class="eyebrow">Overview · {{ siteInfo?.role === 'REPLICA' ? 'Read-only replica' : 'Primary host' }}</p>
      <h1>Everything you ship,<br /><span class="gradient-text">held close.</span></h1>
      <p class="lede">Welcome back, {{ user.username }}. Your repositories, issues and releases live on a phone in your pocket — no cloud account required.</p>
      <div class="hero-actions">
        <router-link :to="{ name: 'create-repo' }" class="btn"><AppIcon name="plus" :size="17" /> New repository</router-link>
        <router-link :to="{ name: 'repositories' }" class="btn secondary">Browse repositories <AppIcon name="arrowRight" :size="16" /></router-link>
      </div>
    </section>

    <div v-if="error" class="notice bad" style="margin-bottom: 16px">{{ error }}</div>

    <div class="grid grid-4" style="margin-bottom: 22px">
      <div class="card stat-card"><div class="stat-value">{{ repos.length }}</div><div class="stat-label">Repositories</div><div class="stat-note">{{ mineCount }} under your name</div></div>
      <div class="card stat-card"><div class="stat-value">{{ stars }}</div><div class="stat-label">Stars received</div><div class="stat-note">A quiet bookmark</div></div>
      <div class="card stat-card"><div class="stat-value">{{ orgs.length }}</div><div class="stat-label">Organizations</div><div class="stat-note">Shared spaces</div></div>
      <div class="card stat-card"><div class="stat-value">{{ siteInfo?.role === 'REPLICA' ? 'RO' : 'ON' }}</div><div class="stat-label">Server mode</div><div class="stat-note">{{ siteInfo ? siteInfo.serverName + ' · ' + siteInfo.httpPort : 'PocketGit host' }}</div></div>
    </div>

    <div class="home-columns">
      <section>
        <div class="section-title"><h2>Recent repositories</h2><router-link :to="{ name: 'repositories' }" class="small-text">View all →</router-link></div>
        <div v-if="loading" class="loading">Loading repositories</div>
        <div v-else-if="recent.length" class="grid grid-2">
          <router-link v-for="repo in recent" :key="repo.id" class="card repo-card" :to="'/' + repo.ownerUsername + '/' + repo.name">
            <div class="row-between">
              <span class="badge" :class="repo.visibility === 'PRIVATE' ? 'private' : ''">{{ repo.visibility.toLowerCase() }}</span>
              <span v-if="repo.forkParent" class="badge accent">fork</span>
            </div>
            <div class="repo-name"><span class="owner">{{ repo.ownerUsername }}/</span>{{ repo.name }}</div>
            <p class="repo-desc">{{ repo.description || 'No description.' }}</p>
            <div class="repo-meta"><span>{{ timeAgo(repo.updatedAt) }}</span><span class="dot"></span><span>★ {{ repo.starCount || 0 }}</span></div>
          </router-link>
        </div>
        <EmptyState v-else title="No repositories yet." text="Create your first repository and push code from your computer." icon="repos">
          <router-link :to="{ name: 'create-repo' }" class="btn small">New repository</router-link>
        </EmptyState>
      </section>

      <aside class="home-aside">
        <div class="section-title"><h2>Latest activity</h2><router-link :to="{ name: 'activity' }" class="small-text">All →</router-link></div>
        <div class="card">
          <div v-if="loading" class="loading">Loading activity</div>
          <div v-else-if="events.length" class="stack" style="gap: 14px">
            <div v-for="event in events.slice(0, 5)" :key="event.id" class="mini-event">
              <span class="mini-event-dot"></span>
              <div class="grow">
                <router-link :to="'/' + event.repo" class="activity-repo">{{ event.repo }}</router-link>
                <p class="small-text" style="margin-top: 3px">{{ event.summary }}</p>
                <p class="small-text faint">{{ timeAgo(event.createdAt) }}</p>
              </div>
            </div>
          </div>
          <p v-else class="small-text muted">No activity yet. Push code or create a repository to get started.</p>
        </div>
        <div v-if="orgs.length" class="section-title" style="margin-top: 22px"><h2>Organizations</h2><router-link :to="{ name: 'orgs' }" class="small-text">Manage →</router-link></div>
        <div v-if="orgs.length" class="stack" style="gap: 8px">
          <router-link v-for="org in orgs.slice(0, 4)" :key="org.id" :to="{ name: 'org', params: { name: org.name } }" class="card pad-sm row-between" style="text-decoration: none">
            <span><AppIcon name="orgs" :size="15" /> {{ org.name }}</span><span class="badge">{{ org.role?.toLowerCase() }}</span>
          </router-link>
        </div>
      </aside>
    </div>
  </div>

  <div v-else>
    <section class="hero glass">
      <p class="eyebrow">PocketGit · self-hosted on a phone</p>
      <h1>Your code.<br /><span class="gradient-text">Held close.</span></h1>
      <p class="lede">A quiet git home for a personal developer: repositories, issues, releases and large files living on a phone you already own. Reachable from your laptop over Wi-Fi or a private VPN.</p>
      <div class="hero-actions">
        <router-link :to="{ name: 'login' }" class="btn">Log in <AppIcon name="arrowRight" :size="16" /></router-link>
        <router-link :to="{ name: 'register' }" class="btn secondary">I have an invite</router-link>
      </div>
      <div class="hero-art"><AppIcon name="branch" :size="250" /></div>
    </section>

    <div class="feature-grid">
      <article class="feature-card"><div class="feature-icon"><AppIcon name="repos" :size="19" /></div><h3>A git server in your pocket</h3><p>Clone over HTTP or SSH, browse files, branch, review diffs and merge pull requests — all from the web GUI.</p></article>
      <article class="feature-card"><div class="feature-icon"><AppIcon name="shield" :size="19" /></div><h3>Backups on your own phones</h3><p>Pair a second phone with a QR code. It mirrors repositories, your database and Git LFS objects.</p></article>
      <article class="feature-card"><div class="feature-icon"><AppIcon name="bolt" :size="19" /></div><h3>Made for an old phone</h3><p>Open the host console to see storage, connection info, backup devices and always-on settings.</p></article>
    </div>

    <div class="section-title"><h2>Recently updated repositories</h2><router-link :to="{ name: 'repositories' }" class="small-text">View all →</router-link></div>
    <div v-if="loading" class="loading">Loading repositories</div>
    <div v-else-if="repos.length" class="grid grid-3">
      <router-link v-for="repo in repos.slice(0, 9)" :key="repo.id" class="card repo-card" :to="'/' + repo.ownerUsername + '/' + repo.name">
        <div class="repo-name"><span class="owner">{{ repo.ownerUsername }}/</span>{{ repo.name }}</div>
        <p class="repo-desc">{{ repo.description || 'No description.' }}</p>
        <div class="repo-meta"><span>{{ timeAgo(repo.updatedAt) }}</span><span class="dot"></span><span>★ {{ repo.starCount || 0 }}</span></div>
      </router-link>
    </div>
    <EmptyState v-else title="Nothing public yet." text="Sign in as the host to create the first repository." icon="repos" />
    <p v-if="error" class="error">{{ error }}</p>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { api, type Activity, type Org, type Repo } from '../api'
import { currentUser } from '../auth'
import { siteInfo } from '../site'
import { timeAgo } from '../format'
import AppIcon from '../components/AppIcon.vue'
import EmptyState from '../components/EmptyState.vue'

const user = currentUser
const repos = ref<Repo[]>([])
const events = ref<Activity[]>([])
const orgs = ref<Org[]>([])
const loading = ref(true)
const error = ref('')

const mineCount = computed(() => repos.value.filter((r) => r.ownerUsername === user.value?.username).length)
const stars = computed(() => repos.value.reduce((sum, repo) => sum + (repo.starCount || 0), 0))
const recent = computed(() => [...repos.value].sort((a, b) => b.updatedAt - a.updatedAt).slice(0, 6))

async function load() {
  loading.value = true
  error.value = ''
  try {
    if (user.value) {
      const [r, a, o] = await Promise.all([
        api.listRepos(), api.activity().catch(() => [] as Activity[]), api.listOrgs().catch(() => [] as Org[]),
      ])
      repos.value = r; events.value = a; orgs.value = o
    } else {
      repos.value = await api.listRepos()
    }
  } catch (e) { error.value = e instanceof Error ? e.message : 'Could not load the overview' }
  finally { loading.value = false }
}
onMounted(load)
</script>
