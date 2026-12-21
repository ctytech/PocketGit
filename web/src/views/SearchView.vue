<template>
  <div>
    <PageHeader eyebrow="Search" title="Find anything." description="Repositories, code and commit messages across the server." />
    <form class="search-panel card" @submit.prevent="submit">
      <div class="search-line">
        <AppIcon name="search" :size="20" />
        <input v-model="q" type="search" placeholder="Search repositories, code or commits…" aria-label="Search query" autofocus />
        <button class="btn" type="submit">Search</button>
      </div>
      <div class="tabs" style="margin: 14px 0 0; border: 0; padding: 0; background: transparent">
        <button v-for="t in types" :key="t.id" type="button" class="tab" :class="{ active: type === t.id }" @click="type = t.id">{{ t.label }}</button>
      </div>
    </form>
    <p v-if="error" class="notice bad" role="alert">{{ error }}</p>
    <div v-if="loading" class="loading">Searching</div>
    <template v-else-if="searched">
      <p class="small-text muted" style="margin: 18px 0 12px">{{ resultCount }} result{{ resultCount === 1 ? '' : 's' }} for “{{ lastQuery }}”</p>
      <div v-if="type === 'repos' && results.repos.length" class="grid grid-3">
        <router-link v-for="repo in results.repos" :key="repo.id" class="card repo-card" :to="'/' + repo.ownerUsername + '/' + repo.name">
          <div class="repo-name"><span class="owner">{{ repo.ownerUsername }}/</span>{{ repo.name }}</div>
          <p class="repo-desc">{{ repo.description || 'No description.' }}</p>
        </router-link>
      </div>
      <div v-else-if="type === 'code' && results.codeHits.length" class="stack">
        <router-link v-for="hit in results.codeHits" :key="hit.repo + hit.path" class="card code-hit" :to="'/' + hit.repo">
          <div class="row-between"><strong>{{ hit.repo }}</strong><code>{{ hit.path }}</code></div>
          <pre class="code-block" style="margin-top: 10px">{{ hit.snippet }}</pre>
        </router-link>
      </div>
      <div v-else-if="type === 'commits' && results.commits.length" class="stack">
        <div v-for="commit in results.commits" :key="commit.sha" class="card commit-row">
          <code>{{ commit.shortSha }}</code> <span>{{ commit.shortMessage }}</span>
          <span class="faint small-text">by {{ commit.authorName }} · {{ timeAgo(commit.authorTime) }}</span>
        </div>
      </div>
      <EmptyState v-else title="No matches." text="Try a shorter query, or switch between repositories, code and commits." icon="search" />
    </template>
    <EmptyState v-else title="Search your pocket." text="Type a term above to search repositories, source code or commit messages." icon="search" />
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import { timeAgo } from '../format'
import AppIcon from '../components/AppIcon.vue'
import PageHeader from '../components/PageHeader.vue'
import EmptyState from '../components/EmptyState.vue'

const route = useRoute()
const router = useRouter()
const q = ref(typeof route.query.q === 'string' ? route.query.q : '')
const lastQuery = ref('')
const type = ref(typeof route.query.type === 'string' ? route.query.type : 'repos')
const types = [{ id: 'repos', label: 'Repositories' }, { id: 'code', label: 'Code' }, { id: 'commits', label: 'Commits' }]
const searched = ref(false)
const loading = ref(false)
const error = ref('')
const results = ref<{ repos: any[]; codeHits: any[]; commits: any[] }>({ repos: [], codeHits: [], commits: [] })

const resultCount = computed(() => type.value === 'repos' ? results.value.repos.length : type.value === 'code' ? results.value.codeHits.length : results.value.commits.length)

async function run() {
  const term = q.value.trim()
  if (!term) { searched.value = false; return }
  error.value = ''
  loading.value = true
  try {
    results.value = await api.search(term, type.value)
    lastQuery.value = term
    searched.value = true
    await router.replace({ name: 'search', query: { q: term, type: type.value } })
  } catch (e) { error.value = e instanceof Error ? e.message : 'Search failed' }
  finally { loading.value = false }
}

function submit() { run() }

watch(type, () => { if (q.value.trim()) run() })
watch(() => route.query.q, (value) => { if (typeof value === 'string' && value !== q.value) { q.value = value; run() } })
watch(() => route.query.type, (value) => { if (typeof value === 'string' && value !== type.value) type.value = value })

if (q.value.trim()) run()
</script>
