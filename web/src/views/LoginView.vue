<template>
  <div class="card" style="max-width: 420px">
    <h1>Log in</h1>
    <form @submit.prevent="submit">
      <label>Username</label>
      <input v-model="username" autocomplete="username" />
      <label>Password</label>
      <input v-model="password" type="password" autocomplete="current-password" />
      <p v-if="error" class="error">{{ error }}</p>
      <button type="submit" style="margin-top: 1rem">Log in</button>
    </form>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../api'
import { loadCurrentUser } from '../auth'

const router = useRouter()
const username = ref('')
const password = ref('')
const error = ref('')

async function submit() {
  error.value = ''
  try {
    await api.login(username.value, password.value)
    await loadCurrentUser()
    router.push('/')
  } catch (e) {
    error.value = e instanceof Error ? e.message : 'Login failed'
  }
}
</script>
