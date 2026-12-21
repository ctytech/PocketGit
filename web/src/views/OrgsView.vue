<template>
  <h1>Organizations</h1>
  <p class="muted">Organizations you belong to. Create an organization to own repositories jointly, then manage members and teams from its page.</p>
  <div v-if="error" class="error">{{ error }}</div>
  <form @submit.prevent="createOrg" class="card">
    <label>Organization name</label>
    <input v-model="newOrg.name" placeholder="my-org" />
    <label>Description</label>
    <input v-model="newOrg.description" />
    <button type="submit" style="margin-top: 0.5rem">Create organization</button>
  </form>
  <div v-for="org in orgs" :key="org.id" class="card">
    <router-link :to="{ name: 'org', params: { name: org.name } }"><strong>{{ org.name }}</strong></router-link>
    <span class="badge">{{ org.role?.toLowerCase() || 'member' }}</span>
    <p>{{ org.description }}</p>
    <p class="muted">Created {{ formatDate(org.createdAt) }}</p>
  </div>
  <p v-if="!loading && orgs.length === 0" class="muted">You are not a member of any organization yet.</p>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { api, formatDate, type Org } from '../api'

const orgs = ref<Org[]>([])
const loading = ref(true)
const error = ref('')
const newOrg = ref({ name: '', description: '' })

async function reload() {
  orgs.value = await api.listOrgs()
}

async function createOrg() {
  try {
    await api.createOrg(newOrg.value)
    newOrg.value = { name: '', description: '' }
    await reload()
  } catch (e) {
    error.value = e instanceof Error ? e.message : 'Could not create organization'
  }
}

onMounted(async () => {
  try {
    await reload()
  } catch (e) {
    error.value = e instanceof Error ? e.message : 'Failed to load organizations'
  } finally {
    loading.value = false
  }
})
</script>
