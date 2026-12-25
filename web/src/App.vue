<template>
  <template v-if="route.meta.bare">
    <div class="bare-shell">
      <header class="bare-top">
        <router-link to="/" class="brand brand--bare">
          <span class="brand-mark"><AppIcon name="branch" :size="22" /></span>
          <span class="brand-word">PocketGit</span>
        </router-link>
        <span class="bare-note">self-hosted on a phone</span>
      </header>
      <main class="bare-main">
        <router-view v-slot="{ Component }">
          <transition name="page" mode="out-in"><component :is="Component" :key="route.path" /></transition>
        </router-view>
      </main>
      <footer class="bare-foot">Private by default · Your code, held close. · <router-link to="/licenses">Open source licenses</router-link></footer>
    </div>
  </template>

  <div v-else class="app-frame">
    <div class="ambient" aria-hidden="true">
      <span class="ambient-orb orb-a"></span>
      <span class="ambient-orb orb-b"></span>
      <span class="ambient-orb orb-c"></span>
    </div>

    <aside class="sidebar glass" :class="{ open: drawerOpen }" aria-label="Main navigation">
      <router-link to="/" class="brand" @click="drawerOpen = false">
        <span class="brand-mark"><AppIcon name="branch" :size="22" /></span>
        <span class="brand-copy"><span class="brand-word">PocketGit</span><span class="brand-sub">self-hosted</span></span>
      </router-link>

      <div v-if="siteInfo" class="server-chip">
        <span class="status-dot" :class="{ offline: !siteInfo.ok, replica: isReplica }"></span>
        <div>
          <strong>{{ siteInfo.serverName }}</strong>
          <span>{{ isReplica ? 'Replica · read-only' : 'Primary · online' }}</span>
        </div>
      </div>

      <nav class="nav-list">
        <p class="nav-label">Workspace</p>
        <router-link :to="{ name: 'home' }" class="nav-link" active-class="active" exact-active-class="active" @click="drawerOpen = false">
          <span class="nav-glyph"><AppIcon name="home" :size="18" /></span>Overview
        </router-link>
        <router-link :to="{ name: 'repositories' }" class="nav-link" active-class="active" @click="drawerOpen = false">
          <span class="nav-glyph"><AppIcon name="repos" :size="18" /></span>Repositories
        </router-link>
        <template v-if="user">
          <p class="nav-label">Network</p>
          <router-link :to="{ name: 'activity' }" class="nav-link" active-class="active" @click="drawerOpen = false">
            <span class="nav-glyph"><AppIcon name="activity" :size="18" /></span>Activity
          </router-link>
          <router-link :to="{ name: 'orgs' }" class="nav-link" active-class="active" @click="drawerOpen = false">
            <span class="nav-glyph"><AppIcon name="orgs" :size="18" /></span>Organizations
          </router-link>
          <router-link :to="{ name: 'account' }" class="nav-link" active-class="active" @click="drawerOpen = false">
            <span class="nav-glyph"><AppIcon name="account" :size="18" /></span>Account
          </router-link>
        </template>
        <template v-if="isAdmin()">
          <p class="nav-label">Host</p>
          <router-link :to="{ name: 'admin' }" class="nav-link" active-class="active" @click="drawerOpen = false">
            <span class="nav-glyph"><AppIcon name="admin" :size="18" /></span>Server admin
          </router-link>
        </template>
      </nav>

      <div class="sidebar-foot">
        <template v-if="user">
          <router-link :to="{ name: 'account' }" class="mini-account" @click="drawerOpen = false">
            <span class="avatar">{{ initials(user.username) }}</span>
            <span class="mini-copy"><strong>{{ user.username }}</strong><span>{{ user.role === 'ADMIN' ? 'Administrator' : 'Member' }}</span></span>
          </router-link>
          <button class="icon-btn" type="button" aria-label="Log out" title="Log out" @click="doLogout"><AppIcon name="logout" /></button>
        </template>
        <template v-else>
          <router-link :to="{ name: 'login' }" class="btn secondary small">Log in</router-link>
          <router-link :to="{ name: 'register' }" class="btn small">Register</router-link>
        </template>
      </div>
    </aside>

    <div v-if="drawerOpen" class="drawer-scrim" @click="drawerOpen = false"></div>

    <div class="shell">
      <header class="topbar">
        <button class="icon-btn menu-toggle" type="button" aria-label="Toggle navigation" @click="drawerOpen = !drawerOpen">
          <AppIcon name="menu" :size="20" />
        </button>
        <form class="search-box" role="search" @submit.prevent="submitSearch">
          <AppIcon name="search" :size="17" />
          <input ref="searchInput" v-model="searchQuery" type="search" aria-label="Search PocketGit" placeholder="Search repositories, code, commits…" />
          <kbd>/</kbd>
        </form>
        <div class="topbar-actions">
          <router-link v-if="user" :to="{ name: 'create-repo' }" class="btn small">
            <AppIcon name="plus" :size="16" /> New repository
          </router-link>
          <router-link v-if="!user" :to="{ name: 'login' }" class="btn secondary small">Log in</router-link>
        </div>
      </header>

      <div v-if="isReplica" class="replica-banner" role="status">
        <AppIcon name="lock" :size="16" />
        <span><strong>Read-only replica.</strong> Content is mirrored from the primary. Make changes there.</span>
      </div>

      <main class="page">
        <router-view v-slot="{ Component }">
          <transition name="page" mode="out-in"><component :is="Component" :key="route.path" /></transition>
        </router-view>
      </main>

      <footer class="footer">
        <span>PocketGit {{ siteInfo?.version || '0.1.0' }}</span>
        <span>Self-hosted on a phone · LAN / VPN only</span>
        <router-link :to="{ name: 'licenses' }">Open source licenses</router-link>
      </footer>
    </div>

    <div class="toast-stack" aria-live="polite">
      <transition-group name="toast">
        <button v-for="item in toasts" :key="item.id" type="button" class="toast" :class="item.tone" @click="dismissToast(item.id)">
          <AppIcon :name="item.tone === 'error' ? 'warning' : item.tone === 'success' ? 'check' : 'bolt'" :size="16" />
          <span>{{ item.message }}</span>
        </button>
      </transition-group>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppIcon from './components/AppIcon.vue'
import { currentUser, isAdmin, loadCurrentUser, logout } from './auth'
import { isReplica, loadSiteInfo, siteInfo } from './site'
import { dismissToast, toasts } from './toast'
import { initials } from './format'

const route = useRoute()
const router = useRouter()
const user = currentUser
const drawerOpen = ref(false)
const searchQuery = ref('')
const searchInput = ref<HTMLInputElement | null>(null)

function onGlobalKeydown(event: KeyboardEvent) {
  if (event.key !== '/' || event.metaKey || event.ctrlKey || event.altKey) return
  const target = event.target as HTMLElement | null
  if (target && (target.tagName === 'INPUT' || target.tagName === 'TEXTAREA' || target.tagName === 'SELECT' || target.isContentEditable)) return
  event.preventDefault()
  searchInput.value?.focus()
}

watch(() => route.fullPath, () => { drawerOpen.value = false })
watch(() => route.query.q, (q) => { if (route.name === 'search' && typeof q === 'string') searchQuery.value = q })

onMounted(async () => {
  window.addEventListener('keydown', onGlobalKeydown)
  await Promise.all([loadCurrentUser(), loadSiteInfo()])
  if (route.name === 'search' && typeof route.query.q === 'string') searchQuery.value = route.query.q
})

onUnmounted(() => window.removeEventListener('keydown', onGlobalKeydown))

function submitSearch() {
  const q = searchQuery.value.trim()
  if (!q) return
  router.push({ name: 'search', query: { q } })
}

async function doLogout() {
  await logout()
  router.push({ name: 'login' })
}
</script>
