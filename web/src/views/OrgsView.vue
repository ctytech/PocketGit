<template>
  <div>
    <PageHeader eyebrow="Organizations" title="Shared spaces." description="Organizations own repositories and let a small team share access through teams. Optional — perfectly skippable for a solo developer." />
    <div v-if="error" class="notice bad">{{ error }}</div>
    <div class="grid grid-2" style="align-items: start">
      <div class="stack">
        <div v-if="loading" class="loading">Loading organizations</div>
        <router-link v-for="org in orgs" v-else :key="org.id" :to="{ name: 'org', params: { name: org.name } }" class="card repo-card">
          <div class="row-between"><div class="row"><AppIcon name="orgs" :size="18" /><span class="repo-name">{{ org.name }}</span></div><span class="badge">{{ org.role?.toLowerCase() || 'member' }}</span></div>
          <p class="repo-desc">{{ org.description || 'No description.' }}</p>
          <div class="repo-meta">Created {{ timeAgo(org.createdAt) }}</div>
        </router-link>
        <EmptyState v-if="!loading && !orgs.length" title="No organizations yet." text="Create one when a project needs more than your personal namespace." icon="orgs" />
      </div>
      <section class="card">
        <p class="eyebrow">New organization</p>
        <h2 style="margin: 5px 0 12px">A shared namespace</h2>
        <form class="form-stack" @submit.prevent="createOrg">
          <label class="field"><span>Name</span><input v-model="newOrg.name" placeholder="studio" /></label>
          <label class="field"><span>Description</span><input v-model="newOrg.description" placeholder="What does this group build?" /></label>
          <div class="form-actions"><button class="btn" type="submit" :disabled="!newOrg.name.trim()">Create organization</button></div>
        </form>
        <p class="small-text faint" style="margin-top: 12px">The creator becomes an owner and can manage members, teams and organization-owned repositories.</p>
      </section>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { api, type Org } from '../api'
import { timeAgo } from '../format'
import AppIcon from '../components/AppIcon.vue'
import PageHeader from '../components/PageHeader.vue'
import EmptyState from '../components/EmptyState.vue'

const orgs = ref<Org[]>([])
const loading = ref(true)
const error = ref('')
const newOrg = reactive({ name: '', description: '' })

async function reload() { orgs.value = await api.listOrgs() }
async function createOrg() {
  try { await api.createOrg({ ...newOrg }); newOrg.name = ''; newOrg.description = ''; await reload() }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not create organization' }
}
onMounted(async () => {
  try { await reload() }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not load organizations' }
  finally { loading.value = false }
})
</script>
