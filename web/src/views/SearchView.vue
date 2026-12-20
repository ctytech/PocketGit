<template>
  <h1>Search</h1>
  <form class="row" @submit.prevent="doSearch">
    <input v-model="q" placeholder="Search…" style="flex: 1" />
    <select v-model="type" style="width: auto">
      <option value="repos">Repositories</option>
      <option value="code">Code</option>
      <option value="commits">Commits</option>
    </select>
    <button type="submit">Search</button>
  </form>
  <div v-if="error" class="error">{{ error }}</div>
  <div v-for="repo in results.repos" :key="repo.id" class="card">
    <router-link :to="`/${repo.ownerUsername}/${repo.name}`"><strong>{{ repo.ownerUsername }}/{{ repo.name }}</strong></router-link>
    <p>{{ repo.description }}</p>
  </div>
  <div v-for="hit in results.codeHits" :key="hit.repo + hit.path" class="card">
    <router-link :to="`/${hit.repo}`">{{ hit.repo }}</router-link>
    <p><code>{{ hit.path }}</code></p>
    <pre>{{ hit.snippet }}</pre>
  </div>
  <div v-for="commit in results.commits" :key="commit.sha" class="card">
    <code>{{ commit.shortSha }}</code> {{ commit.shortMessage }} <span class="muted">by {{ commit.authorName }}</span>
  </div>
  <p v-if="searched && !results.repos.length && !results.codeHits.length && !results.commits.length" class="muted">No results.</p>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { api } from '../api'

const q = ref('')
const type = ref('repos')
const searched = ref(false)
const error = ref('')
const results = ref<{ repos: any[]; codeHits: any[]; commits: any[] }>({ repos: [], codeHits: [], commits: [] })

async function doSearch() {
  error.value = ''
  try {
    results.value = await api.search(q.value, type.value)
    searched.value = true
  } catch (e) {
    error.value = e instanceof Error ? e.message : 'Search failed'
  }
}
</script>
