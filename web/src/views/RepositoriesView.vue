<template>
  <div>
    <PageHeader eyebrow="Repositories" title="Everything in one place." description="Public and private repositories you can reach from this server.">
      <template #actions><router-link v-if="user" :to="{ name: 'create-repo' }" class="btn"><AppIcon name="plus" :size="16" /> New repository</router-link></template>
    </PageHeader>
    <div class="toolbar row">
      <div class="tabs" role="tablist" aria-label="Repository filters">
        <button v-for="f in filters" :key="f.id" class="tab" :class="{ active: filter === f.id }" type="button" @click="filter = f.id">{{ f.label }}</button>
      </div>
      <div class="search-inline"><AppIcon name="search" :size="15" /><input v-model="query" type="search" placeholder="Filter by name or owner…" aria-label="Filter repositories" /></div>
    </div>
    <div v-if="error" class="notice bad">{{ error }}</div>
    <div v-if="loading" class="loading">Loading repositories</div>
    <template v-else>
      <div v-if="filtered.length" class="grid grid-3">
        <router-link v-for="repo in filtered" :key="repo.id" class="card repo-card" :to="'/' + repo.ownerUsername + '/' + repo.name">
          <div class="row-between">
            <span class="badge" :class="repo.visibility === 'PRIVATE' ? 'private' : ''"><AppIcon :name="repo.visibility === 'PRIVATE' ? 'lock' : 'globe'" :size="11" /> {{ repo.visibility.toLowerCase() }}</span>
            <span v-if="repo.forkParent" class="badge accent">fork</span>
          </div>
          <div class="repo-name"><span class="owner">{{ repo.ownerUsername }}/</span>{{ repo.name }}</div>
          <p class="repo-desc">{{ repo.description || 'No description.' }}</p>
          <div class="repo-meta">
            <span><AppIcon name="star" :size="13" /> {{ repo.starCount || 0 }}</span>
            <span class="dot"></span>
            <span>Updated {{ timeAgo(repo.updatedAt) }}</span>
            <span v-if="repo.watching" class="dot"></span>
            <span v-if="repo.watching">Following</span>
          </div>
        </router-link>
      </div>
      <EmptyState v-else title="No repositories match." text="Try another filter, or create a new repository." icon="search">
        <router-link v-if="user" :to="{ name: 'create-repo' }" class="btn small">New repository</router-link>
      </EmptyState>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { api, type Repo } from '../api'
import { currentUser } from '../auth'
import { timeAgo } from '../format'
import AppIcon from '../components/AppIcon.vue'
import PageHeader from '../components/PageHeader.vue'
import EmptyState from '../components/EmptyState.vue'

const user = currentUser
const repos = ref<Repo[]>([])
const loading = ref(true)
const error = ref('')
const query = ref('')
const filter = ref('all')
const filters = [{ id: 'all', label: 'All' }, { id: 'mine', label: 'Mine' }, { id: 'private', label: 'Private' }, { id: 'public', label: 'Public' }, { id: 'following', label: 'Following' }]

const filtered = computed(() => {
  let out = repos.value
  if (filter.value === 'mine') out = out.filter((r) => r.ownerUsername === user.value?.username)
  if (filter.value === 'private') out = out.filter((r) => r.visibility === 'PRIVATE')
  if (filter.value === 'public') out = out.filter((r) => r.visibility === 'PUBLIC')
  if (filter.value === 'following') out = out.filter((r) => r.watching)
  const q = query.value.trim().toLowerCase()
  if (q) out = out.filter((r) => (r.ownerUsername + '/' + r.name + ' ' + r.description).toLowerCase().includes(q))
  return out
})

onMounted(async () => {
  try { repos.value = await api.listRepos() }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not load repositories' }
  finally { loading.value = false }
})
</script>
