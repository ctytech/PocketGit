<template>
  <h1>Activity</h1>
  <p class="muted">Recent activity in repositories you can view. Watching a repository (⭐ / Watch on its page) does not filter this feed — it marks repositories you follow.</p>
  <div v-if="error" class="error">{{ error }}</div>
  <div v-for="event in events" :key="event.id" class="card">
    <router-link :to="`/${event.repo}`"><strong>{{ event.repo }}</strong></router-link>
    <span class="badge">{{ event.kind.toLowerCase().replace(/_/g, ' ') }}</span>
    <p>{{ event.summary }}</p>
    <p class="muted">{{ event.actorUsername ? `by ${event.actorUsername} · ` : '' }}{{ formatDate(event.createdAt) }}</p>
  </div>
  <p v-if="!loading && events.length === 0" class="muted">No activity yet. Push code, open issues or pull requests to see events here.</p>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { api, formatDate, type Activity } from '../api'

const events = ref<Activity[]>([])
const loading = ref(true)
const error = ref('')

onMounted(async () => {
  try {
    events.value = await api.activity()
  } catch (e) {
    error.value = e instanceof Error ? e.message : 'Failed to load activity'
  } finally {
    loading.value = false
  }
})
</script>
