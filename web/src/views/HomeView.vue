<template>
  <h1>Explore repositories</h1>
  <p class="muted">Public repositories on this PocketGit server. Log in to see your private repositories too.</p>
  <div v-if="error" class="error">{{ error }}</div>
  <div v-if="loading">Loading…</div>
  <div v-for="repo in repos" :key="repo.id" class="card">
    <router-link :to="`/${repo.ownerUsername}/${repo.name}`">
      <strong>{{ repo.ownerUsername }}/{{ repo.name }}</strong>
    </router-link>
    <span class="badge" :class="{ private: repo.visibility === 'PRIVATE' }">{{ repo.visibility.toLowerCase() }}</span>
    <span v-if="repo.forkParent" class="badge">fork of {{ repo.forkParent }}</span>
    <p>{{ repo.description }}</p>
    <p class="muted">★ {{ repo.starCount || 0 }} · Updated {{ formatDate(repo.updatedAt) }}</p>
  </div>
  <p v-if="!loading && repos.length === 0" class="muted">No repositories yet.</p>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { api, formatDate, type Repo } from '../api'

const repos = ref<Repo[]>([])
const loading = ref(true)
const error = ref('')

onMounted(async () => {
  try {
    repos.value = await api.listRepos()
  } catch (e) {
    error.value = e instanceof Error ? e.message : 'Failed to load repositories'
  } finally {
    loading.value = false
  }
})
</script>
