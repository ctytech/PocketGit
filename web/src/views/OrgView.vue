<template>
  <div v-if="error" class="error">{{ error }}</div>
  <template v-else-if="org">
    <p><router-link :to="{ name: 'orgs' }">← Organizations</router-link></p>
    <h1>{{ org.name }}</h1>
    <span class="badge">{{ org.role?.toLowerCase() || 'not a member' }}</span>
    <p>{{ org.description }}</p>

    <h2>Repositories</h2>
    <div v-for="repo in repos" :key="repo.id" class="card">
      <router-link :to="`/${org.name}/${repo.name}`"><strong>{{ org.name }}/{{ repo.name }}</strong></router-link>
      <span class="badge" :class="{ private: repo.visibility === 'PRIVATE' }">{{ repo.visibility.toLowerCase() }}</span>
      <p>{{ repo.description }}</p>
    </div>
    <form v-if="canManage" @submit.prevent="createRepo" class="card">
      <label>New repository name</label>
      <input v-model="newRepo.name" />
      <label>Description</label>
      <input v-model="newRepo.description" />
      <label>Visibility</label>
      <select v-model="newRepo.visibility"><option value="public">Public</option><option value="private">Private</option></select>
      <button type="submit" style="margin-top: 0.5rem">Create repository under {{ org.name }}</button>
    </form>

    <h2>Members</h2>
    <div v-for="member in members" :key="member.userId" class="card row">
      <span><strong>{{ member.username }}</strong> <span class="badge">{{ member.role.toLowerCase() }}</span></span>
      <button v-if="canManage" class="secondary" @click="removeMember(member.username)">Remove</button>
    </div>
    <form v-if="canManage" @submit.prevent="addMember" class="card row">
      <input v-model="newMember.username" placeholder="username" />
      <select v-model="newMember.role"><option value="MEMBER">Member</option><option value="OWNER">Owner</option></select>
      <button type="submit">Add member</button>
    </form>

    <h2>Teams</h2>
    <p class="muted">Teams grant read / write / admin access to organization repositories. Membership and repo access are managed by organization owners.</p>
    <form v-if="canManage" @submit.prevent="createTeam" class="card">
      <label>Team name</label>
      <input v-model="newTeam.name" />
      <label>Description</label>
      <input v-model="newTeam.description" />
      <button type="submit" style="margin-top: 0.5rem">Create team</button>
    </form>
    <div v-for="team in teams" :key="team.id" class="card">
      <button class="secondary" @click="selectTeam(team.id)"><strong>{{ team.name }}</strong></button>
      <p>{{ team.description }}</p>
      <button v-if="canManage" class="danger" @click="deleteTeam(team.id)">Delete team</button>
    </div>

    <div v-if="selectedTeam" class="card">
      <h3>{{ selectedTeam.name }}</h3>
      <p class="muted">Members</p>
      <div v-for="m in teamMembers" :key="m.userId" class="row">
        <span>{{ m.username }}</span>
        <button v-if="canManage" class="secondary" @click="removeTeamMember(m.username)">Remove</button>
      </div>
      <form v-if="canManage" @submit.prevent="addTeamMember" class="row">
        <input v-model="newTeamMember" placeholder="username" />
        <button type="submit">Add member</button>
      </form>
      <p class="muted" style="margin-top: 1rem">Repository access</p>
      <div v-for="link in teamRepos" :key="link.repoId" class="row">
        <span><router-link :to="`/${link.owner}/${link.name}`">{{ link.owner }}/{{ link.name }}</router-link></span>
        <span class="badge">{{ link.access.toLowerCase() }}</span>
        <button v-if="canManage" class="secondary" @click="removeTeamRepo(link)">Remove</button>
      </div>
      <form v-if="canManage" @submit.prevent="addTeamRepo" class="row">
        <select v-model="newTeamRepo.repoId">
          <option value="">Select repository…</option>
          <option v-for="repo in repos" :key="repo.id" :value="repo.id">{{ repo.name }}</option>
        </select>
        <select v-model="newTeamRepo.access"><option>READ</option><option>WRITE</option><option>ADMIN</option></select>
        <button type="submit">Grant access</button>
      </form>
    </div>
  </template>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { api, type Org, type OrgMember, type Repo, type Team, type TeamMember, type TeamRepo } from '../api'

const props = defineProps<{ name: string }>()
const org = ref<Org | null>(null)
const repos = ref<Repo[]>([])
const members = ref<OrgMember[]>([])
const teams = ref<Team[]>([])
const selectedTeam = ref<Team | null>(null)
const teamMembers = ref<TeamMember[]>([])
const teamRepos = ref<TeamRepo[]>([])
const error = ref('')
const newRepo = ref({ name: '', description: '', visibility: 'public', initializeReadme: true })
const newMember = ref({ username: '', role: 'MEMBER' })
const newTeam = ref({ name: '', description: '' })
const newTeamMember = ref('')
const newTeamRepo = ref({ repoId: 0, access: 'READ' })

const canManage = computed(() => org.value?.role === 'OWNER')

async function reload() {
  org.value = await api.getOrg(props.name)
  repos.value = await api.listRepos(props.name)
  try { members.value = await api.listOrgMembers(props.name) } catch { members.value = [] }
  try { teams.value = await api.listTeams(props.name) } catch { teams.value = [] }
}

async function createRepo() {
  try {
    await api.createOrgRepo(props.name, newRepo.value)
    newRepo.value = { name: '', description: '', visibility: 'public', initializeReadme: true }
    await reload()
  } catch (e) { error.value = e instanceof Error ? e.message : 'Could not create repository' }
}

async function addMember() {
  try {
    await api.addOrgMember(props.name, newMember.value.username, newMember.value.role)
    newMember.value = { username: '', role: 'MEMBER' }
    await reload()
  } catch (e) { error.value = e instanceof Error ? e.message : 'Could not add member' }
}

async function removeMember(username: string) {
  try { await api.removeOrgMember(props.name, username); await reload() }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not remove member' }
}

async function createTeam() {
  try {
    await api.createTeam(props.name, newTeam.value)
    newTeam.value = { name: '', description: '' }
    await reload()
  } catch (e) { error.value = e instanceof Error ? e.message : 'Could not create team' }
}

async function deleteTeam(teamId: number) {
  try {
    await api.deleteTeam(props.name, teamId)
    if (selectedTeam.value?.id === teamId) selectedTeam.value = null
    await reload()
  } catch (e) { error.value = e instanceof Error ? e.message : 'Could not delete team' }
}

async function selectTeam(teamId: number) {
  selectedTeam.value = teams.value.find((t) => t.id === teamId) ?? null
  if (!selectedTeam.value) return
  teamMembers.value = await api.listTeamMembers(props.name, teamId)
  teamRepos.value = await api.listTeamRepos(props.name, teamId)
}

async function addTeamMember() {
  if (!selectedTeam.value || !newTeamMember.value) return
  try {
    await api.addTeamMember(props.name, selectedTeam.value.id, newTeamMember.value)
    newTeamMember.value = ''
    await selectTeam(selectedTeam.value.id)
  } catch (e) { error.value = e instanceof Error ? e.message : 'Could not add team member' }
}

async function removeTeamMember(username: string) {
  if (!selectedTeam.value) return
  try { await api.removeTeamMember(props.name, selectedTeam.value.id, username); await selectTeam(selectedTeam.value.id) }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not remove team member' }
}

async function addTeamRepo() {
  if (!selectedTeam.value || !newTeamRepo.value.repoId) return
  const repo = repos.value.find((r) => r.id === Number(newTeamRepo.value.repoId))
  if (!repo) return
  try {
    await api.setTeamRepo(props.name, selectedTeam.value.id, props.name, repo.name, newTeamRepo.value.access)
    await selectTeam(selectedTeam.value.id)
  } catch (e) { error.value = e instanceof Error ? e.message : 'Could not grant access' }
}

async function removeTeamRepo(link: TeamRepo) {
  if (!selectedTeam.value) return
  try { await api.removeTeamRepo(props.name, selectedTeam.value.id, link.owner, link.name); await selectTeam(selectedTeam.value.id) }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not remove access' }
}

onMounted(async () => {
  try { await reload() } catch (e) { error.value = e instanceof Error ? e.message : 'Organization not found' }
})
</script>
