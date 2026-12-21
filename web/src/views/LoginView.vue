<template>
  <div class="auth-layout">
    <section class="auth-intro">
      <p class="eyebrow">Private code workspace</p>
      <h1 class="hero-title">Your code.<br /><span class="gradient-text">Held close.</span></h1>
      <p>PocketGit is a quiet, self-hosted home for repositories and releases — running on a phone you already own.</p>
    </section>
    <section class="auth-card glass">
      <p class="eyebrow">Welcome back</p>
      <h1>Log in</h1>
      <p class="sub">Use the account created on the host phone.</p>
      <form class="form-stack" @submit.prevent="submit">
        <label class="field"><span>Username</span><input v-model="username" autocomplete="username" autofocus /></label>
        <label class="field"><span>Password</span><input v-model="password" type="password" autocomplete="current-password" /></label>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <button class="btn block" type="submit" :disabled="submitting">{{ submitting ? 'Signing in…' : 'Log in' }}</button>
      </form>
      <p class="auth-foot">New here? <router-link :to="{ name: 'register' }">Register with an invite</router-link></p>
    </section>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import { loadCurrentUser } from '../auth'

const router = useRouter()
const route = useRoute()
const username = ref('')
const password = ref('')
const error = ref('')
const submitting = ref(false)

async function submit() {
  if (!username.value.trim() || !password.value) { error.value = 'Enter your username and password.'; return }
  error.value = ''
  submitting.value = true
  try {
    await api.login(username.value.trim(), password.value)
    await loadCurrentUser()
    const redirect = typeof route.query.redirect === 'string' && route.query.redirect.startsWith('/') ? route.query.redirect : '/'
    await router.replace(redirect)
  } catch (e) {
    error.value = e instanceof Error ? e.message : 'Login failed'
  } finally { submitting.value = false }
}
</script>
