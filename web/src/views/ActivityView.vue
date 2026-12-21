<template>
  <div>
    <PageHeader eyebrow="Activity" title="What changed." description="Pushes, issues, pull requests, releases and forks from repositories you can see." />
    <div class="tabs" role="tablist" aria-label="Activity scope">
      <button class="tab" :class="{ active: scope === 'all' }" type="button" @click="setScope('all')">All activity</button>
      <button class="tab" :class="{ active: scope === 'following' }" type="button" @click="setScope('following')">Following</button>
    </div>
    <div v-if="error" class="notice bad">{{ error }}</div>
    <div v-if="loading" class="loading">Loading activity</div>
    <div v-else-if="events.length" class="stack">
      <article v-for="event in events" :key="event.id" class="card activity-row">
        <div class="activity-glyph"><AppIcon :name="iconFor(event.kind)" :size="18" /></div>
        <div class="grow">
          <div class="row-between">
            <router-link :to="'/' + event.repo" class="activity-repo">{{ event.repo }}</router-link>
            <span class="badge">{{ event.kind.toLowerCase().replace('_', ' ') }}</span>
          </div>
          <p style="margin-top: 6px">{{ event.summary }}</p>
          <p class="small-text faint" style="margin-top: 4px">{{ event.actorUsername ? 'by ' + event.actorUsername + ' · ' : '' }}{{ timeAgo(event.createdAt) }}</p>
        </div>
      </article>
    </div>
    <EmptyState v-else :title="scope === 'following' ? 'Nothing from followed repositories yet.' : 'No activity yet.'" :text="scope === 'following' ? 'Open a repository and choose Follow to add it to this view.' : 'Push code, open an issue or create a release to see events here.'" icon="activity" />
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { api, type Activity } from '../api'
import { timeAgo } from '../format'
import AppIcon from '../components/AppIcon.vue'
import PageHeader from '../components/PageHeader.vue'
import EmptyState from '../components/EmptyState.vue'

const events = ref<Activity[]>([])
const loading = ref(true)
const error = ref('')
const scope = ref<'all' | 'following'>('all')

function iconFor(kind: string): string {
  if (kind.includes('ISSUE')) return 'issue'
  if (kind.includes('PR') || kind.includes('MERGE')) return 'pull'
  if (kind.includes('RELEASE')) return 'release'
  if (kind.includes('FORK')) return 'fork'
  return 'commit'
}

async function load() {
  loading.value = true; error.value = ''
  try { events.value = await api.activity(scope.value) }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not load activity' }
  finally { loading.value = false }
}
function setScope(value: 'all' | 'following') { scope.value = value; load() }
onMounted(load)
</script>
