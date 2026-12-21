<template>
  <div class="auth-layout">
    <section class="auth-intro">
      <p class="eyebrow">Invitation only</p>
      <h1 class="hero-title">A small server.<br /><span class="gradient-text">A big home for code.</span></h1>
      <p>Ask the host for a single-use invite code, then choose a username and password. No e-mail required.</p>
    </section>
    <section class="auth-card glass">
      <p class="eyebrow">New account</p>
      <h1>Register</h1>
      <p class="sub">The invite code comes from the host's phone or the web admin page.</p>
      <form class="form-stack" @submit.prevent="submit">
        <label class="field"><span>Invite code</span><input v-model="inviteCode" placeholder="XXXX-XXXX" autocomplete="off" /></label>
        <label class="field"><span>Username</span><input v-model="username" autocomplete="username" /></label>
        <label class="field"><span>Password · min 8 characters</span><input v-model="password" type="password" autocomplete="new-password" /></label>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <button class="btn block" type="submit" :disabled="submitting">{{ submitting ? 'Creating account…' : 'Create account' }}</button>
      </form>
      <p class="auth-foot">Already have an account? <router-link :to="{ name: 'login' }">Log in</router-link></p>
    </section>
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
const submitting = ref(false)

async function submit() {
  error.value = ''
  submitting.value = true
  try {
    await api.register(inviteCode.value.trim(), username.value.trim(), password.value)
    await router.push({ name: 'login' })
  } catch (e) {
    error.value = e instanceof Error ? e.message : 'Registration failed'
  } finally { submitting.value = false }
}
</script>
