<template>
  <header class="topbar">
    <router-link to="/" class="brand">PocketGit</router-link>
    <nav>
      <router-link to="/">Explore</router-link>
      <router-link :to="{ name: 'search' }">Search</router-link>
      <router-link v-if="user" :to="{ name: 'activity' }">Activity</router-link>
      <router-link v-if="user" :to="{ name: 'orgs' }">Organizations</router-link>
      <router-link v-if="user" :to="{ name: 'create-repo' }">New repository</router-link>
      <router-link v-if="isAdmin()" :to="{ name: 'admin' }">Admin</router-link>
      <router-link v-if="user" :to="{ name: 'account' }">Account</router-link>
    </nav>
    <div class="user-area">
      <template v-if="user">
        <span>{{ user.username }} ({{ user.role }})</span>
        <button @click="doLogout">Log out</button>
      </template>
      <template v-else>
        <router-link to="/login">Log in</router-link>
        <router-link to="/register">Register</router-link>
      </template>
    </div>
  </header>
  <main class="container">
    <!-- Key by full path so navigating between repos (same route
         component with different params) always reloads its data. -->
    <router-view :key="$route.fullPath" />
  </main>
  <footer class="footer">PocketGit — self-hosted on an Android phone. MIT licensed.</footer>
</template>

<script setup lang="ts">
import { currentUser, isAdmin, loadCurrentUser, logout } from './auth'
import { useRouter } from 'vue-router'
import { onMounted } from 'vue'

const router = useRouter()
const user = currentUser

onMounted(loadCurrentUser)

async function doLogout() {
  await logout()
  router.push('/login')
}
</script>
