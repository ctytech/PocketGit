<template>
  <div class="card" style="max-width: 420px">
    <h1>Register</h1>
    <p class="muted">Registration is invite-only. Get an invite code from the server admin (shown in the phone GUI or web Admin page).</p>
    <form @submit.prevent="submit">
      <label>Invite code</label>
      <input v-model="inviteCode" placeholder="XXXX-XXXX" />
      <label>Username</label>
      <input v-model="username" autocomplete="username" />
      <label>Password (min 8 characters)</label>
      <input v-model="password" type="password" autocomplete="new-password" />
      <p v-if="error" class="error">{{ error }}</p>
      <button type="submit" style="margin-top: 1rem">Register</button>
    </form>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../api'

const router = useRouter()
const inviteCode = ref('')
const username = ref('')
const password = ref('')
const error = ref('')

async function submit() {
  error.value = ''
  try {
    await api.register(inviteCode.value, username.value, password.value)
    router.push('/login')
  } catch (e) {
    error.value = e instanceof Error ? e.message : 'Registration failed'
  }
}
</script>
