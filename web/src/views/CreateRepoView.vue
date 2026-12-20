<template>
  <div class="card" style="max-width: 520px">
    <h1>New repository</h1>
    <form @submit.prevent="submit">
      <label>Owner</label>
      <input :value="user?.username || ''" disabled />
      <label>Repository name</label>
      <input v-model="name" placeholder="my-project" />
      <label>Description</label>
      <input v-model="description" />
      <label>Visibility</label>
      <select v-model="visibility">
        <option value="public">Public</option>
        <option value="private">Private</option>
      </select>
      <label><input type="checkbox" v-model="initializeReadme" style="width: auto" /> Initialize with README.md</label>
      <p v-if="error" class="error">{{ error }}</p>
      <button type="submit" style="margin-top: 1rem">Create repository</button>
    </form>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../api'
import { currentUser } from '../auth'

const router = useRouter()
const user = currentUser
const name = ref('')
const description = ref('')
const visibility = ref('public')
const initializeReadme = ref(true)
const error = ref('')

async function submit() {
  error.value = ''
  try {
    const repo = await api.createRepo({ name: name.value, description: description.value, visibility: visibility.value, initializeReadme: initializeReadme.value })
    router.push(`/${repo.ownerUsername}/${repo.name}`)
  } catch (e) {
    error.value = e instanceof Error ? e.message : 'Could not create repository'
  }
}
</script>
