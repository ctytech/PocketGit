<template>
  <div v-if="error && !org" class="card"><h2>Organization not found</h2><p class="muted" style="margin-top: 6px">{{ error }}</p></div>
  <div v-else-if="org">
    <p><router-link class="back-link" :to="{ name: 'orgs' }"><AppIcon name="arrowLeft" :size="15" /> Organizations</router-link></p>
    <PageHeader :eyebrow="'Organization · ' + (org.role?.toLowerCase() || 'member')" :title="org.name" :description="org.description || 'A shared namespace for repositories and teams.'">
      <template #actions><span class="badge">{{ org.role?.toLowerCase() || 'not a member' }}</span></template>
    </PageHeader>
    <div v-if="error" class="notice bad" style="margin-bottom: 14px">{{ error }}</div>
    <div class="grid grid-2" style="align-items: start">
      <section class="card">
        <div class="section-title"><h2>Repositories</h2><span>{{ repos.length }}</span></div>
        <div v-if="repos.length" class="stack" style="gap: 8px">
          <router-link v-for="repo in repos" :key="repo.id" :to="'/' + org.name + '/' + repo.name" class="repo-link-row">
            <span class="row"><AppIcon name="repos" :size="16" /><strong>{{ repo.name }}</strong><span class="badge" :class="repo.visibility === 'PRIVATE' ? 'private' : ''">{{ repo.visibility.toLowerCase() }}</span></span>
            <span class="small-text faint">{{ repo.description || 'No description.' }}</span>
          </router-link>
        </div>
        <p v-else class="small-text muted">No repositories in this organization yet.</p>
        <details v-if="canManage" class="create-panel" style="margin-top: 15px">
          <summary><span class="row"><AppIcon name="plus" :size="15" /> Create a repository</span></summary>
          <form class="form-stack" style="margin-top: 12px" @submit.prevent="createRepo">
            <label class="field"><span>Name</span><input v-model="newRepo.name" placeholder="project" /></label>
            <label class="field"><span>Description</span><input v-model="newRepo.description" /></label>
            <label class="field"><span>Visibility</span><select v-model="newRepo.visibility"><option value="private">Private</option><option value="public">Public</option></select></label>
            <label class="checkbox-line"><input v-model="newRepo.initializeReadme" type="checkbox" /><span>Initialize with README</span></label>
            <div class="form-actions"><button class="btn" type="submit" :disabled="!newRepo.name.trim()">Create in {{ org.name }}</button></div>
          </form>
        </details>
      </section>

      <section class="card">
        <div class="section-title"><h2>Members</h2><span>{{ members.length }}</span></div>
        <div v-if="members.length" class="stack" style="gap: 4px">
          <div v-for="member in members" :key="member.userId" class="list-row">
            <span class="row"><span class="avatar" style="width: 28px; height: 28px; font-size: .65rem">{{ initials(member.username) }}</span><strong>{{ member.username }}</strong><span class="badge">{{ member.role.toLowerCase() }}</span></span>
            <button v-if="canManage" class="btn ghost tiny" type="button" @click="removeMember(member.username)">Remove</button>
          </div>
        </div>
        <p v-else class="small-text muted">No members listed.</p>
        <form v-if="canManage" class="form-row" style="margin-top: 13px" @submit.prevent="addMember">
          <label class="field grow"><span>Username</span><input v-model="newMember.username" placeholder="teammate" /></label>
          <label class="field"><span>Role</span><select v-model="newMember.role"><option value="MEMBER">Member</option><option value="OWNER">Owner</option></select></label>
          <button class="btn" type="submit" :disabled="!newMember.username.trim()">Add</button>
        </form>
      </section>
    </div>

    <section class="card" style="margin-top: 16px">
      <div class="section-title"><h2>Teams</h2><span>{{ teams.length }}</span></div>
      <p class="small-text muted">Teams grant read, write or admin access to organization repositories.</p>
      <div class="org-teams-layout" style="margin-top: 14px">
        <div class="team-list">
          <button v-for="team in teams" :key="team.id" type="button" class="team-chip" :class="{ active: selectedTeam?.id === team.id }" @click="selectTeam(team.id)">
            <strong>{{ team.name }}</strong><span>{{ team.description || 'No description' }}</span>
          </button>
          <p v-if="!teams.length" class="small-text faint">No teams yet.</p>
          <details v-if="canManage" class="create-panel">
            <summary><span class="row"><AppIcon name="plus" :size="15" /> New team</span></summary>
            <form class="form-stack" style="margin-top: 12px" @submit.prevent="createTeam">
              <label class="field"><span>Name</span><input v-model="newTeam.name" /></label>
              <label class="field"><span>Description</span><input v-model="newTeam.description" /></label>
              <div class="form-actions"><button class="btn small" type="submit" :disabled="!newTeam.name.trim()">Create team</button></div>
            </form>
          </details>
        </div>
        <div v-if="selectedTeam" class="grow">
          <div class="row-between"><h3>{{ selectedTeam.name }}</h3><button v-if="canManage" class="btn ghost tiny" type="button" @click="deleteTeam(selectedTeam.id)">Delete team</button></div>
          <p class="small-text muted" style="margin-bottom: 12px">{{ selectedTeam.description }}</p>
          <p class="eyebrow">Members</p>
          <div class="row" style="margin: 8px 0 10px">
            <span v-for="m in teamMembers" :key="m.userId" class="badge">{{ m.username }} <button class="chip-x" type="button" aria-label="Remove team member" @click="removeTeamMember(m.username)">×</button></span>
            <span v-if="!teamMembers.length" class="small-text faint">No members.</span>
          </div>
          <form v-if="canManage" class="form-row" @submit.prevent="addTeamMember">
            <label class="field grow"><span>Add user</span><input v-model="newTeamMember" placeholder="org member name" /></label>
            <button class="btn small" type="submit" :disabled="!newTeamMember.trim()">Add</button>
          </form>
          <p class="eyebrow" style="margin-top: 16px">Repository access</p>
          <div class="stack" style="gap: 6px; margin: 8px 0 10px">
            <div v-for="link in teamRepos" :key="link.repoId" class="row-between">
              <router-link :to="'/' + link.owner + '/' + link.name">{{ link.owner }}/{{ link.name }}</router-link>
              <span class="row"><span class="badge">{{ link.access.toLowerCase() }}</span><button v-if="canManage" class="btn ghost tiny" type="button" @click="removeTeamRepo(link)">Remove</button></span>
            </div>
            <p v-if="!teamRepos.length" class="small-text faint">No repositories granted to this team.</p>
          </div>
          <form v-if="canManage" class="form-row" @submit.prevent="addTeamRepo">
            <label class="field grow"><span>Repository</span><select v-model="newTeamRepo.repoId"><option :value="0">Select repository…</option><option v-for="repo in repos" :key="repo.id" :value="repo.id">{{ repo.name }}</option></select></label>
            <label class="field"><span>Access</span><select v-model="newTeamRepo.access"><option>READ</option><option>WRITE</option><option>ADMIN</option></select></label>
            <button class="btn small" type="submit" :disabled="!newTeamRepo.repoId">Grant</button>
          </form>
        </div>
        <div v-else class="small-text faint">Select a team to manage its members and repository access.</div>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { api, type Org, type OrgMember, type Repo, type Team, type TeamMember, type TeamRepo } from '../api'
import { initials, timeAgo } from '../format'
import AppIcon from '../components/AppIcon.vue'
import PageHeader from '../components/PageHeader.vue'

const props = defineProps<{ name: string }>()
const org = ref<Org | null>(null)
const repos = ref<Repo[]>([])
const members = ref<OrgMember[]>([])
const teams = ref<Team[]>([])
const selectedTeam = ref<Team | null>(null)
const teamMembers = ref<TeamMember[]>([])
const teamRepos = ref<TeamRepo[]>([])
const error = ref('')
const newRepo = reactive({ name: '', description: '', visibility: 'private', initializeReadme: true })
const newMember = reactive({ username: '', role: 'MEMBER' })
const newTeam = reactive({ name: '', description: '' })
const newTeamMember = ref('')
const newTeamRepo = reactive<{ repoId: number; access: string }>({ repoId: 0, access: 'READ' })
const canManage = computed(() => org.value?.role === 'OWNER')

async function reload() {
  org.value = await api.getOrg(props.name)
  repos.value = await api.listRepos(props.name)
  try { members.value = await api.listOrgMembers(props.name) } catch { members.value = [] }
  try { teams.value = await api.listTeams(props.name) } catch { teams.value = [] }
}
async function createRepo() {
  try { await api.createOrgRepo(props.name, { ...newRepo }); newRepo.name = ''; newRepo.description = ''; await reload() }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not create repository' }
}
async function addMember() {
  try { await api.addOrgMember(props.name, newMember.username.trim(), newMember.role); newMember.username = ''; await reload() }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not add member' }
}
async function removeMember(username: string) {
  try { await api.removeOrgMember(props.name, username); await reload() } catch (e) { error.value = e instanceof Error ? e.message : 'Could not remove member' }
}
async function createTeam() {
  try { await api.createTeam(props.name, { ...newTeam }); newTeam.name = ''; newTeam.description = ''; await reload() }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not create team' }
}
async function deleteTeam(teamId: number) {
  try { await api.deleteTeam(props.name, teamId); if (selectedTeam.value?.id === teamId) selectedTeam.value = null; await reload() }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not delete team' }
}
async function selectTeam(teamId: number) {
  selectedTeam.value = teams.value.find((t) => t.id === teamId) || null
  if (!selectedTeam.value) return
  try { [teamMembers.value, teamRepos.value] = await Promise.all([api.listTeamMembers(props.name, teamId), api.listTeamRepos(props.name, teamId)]) }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not load team' }
}
async function addTeamMember() {
  if (!selectedTeam.value || !newTeamMember.value.trim()) return
  try { await api.addTeamMember(props.name, selectedTeam.value.id, newTeamMember.value.trim()); newTeamMember.value = ''; await selectTeam(selectedTeam.value.id) }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not add team member' }
}
async function removeTeamMember(username: string) {
  if (!selectedTeam.value) return
  try { await api.removeTeamMember(props.name, selectedTeam.value.id, username); await selectTeam(selectedTeam.value.id) }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not remove team member' }
}
async function addTeamRepo() {
  if (!selectedTeam.value || !newTeamRepo.repoId) return
  const repo = repos.value.find((r) => r.id === Number(newTeamRepo.repoId))
  if (!repo) return
  try { await api.setTeamRepo(props.name, selectedTeam.value.id, props.name, repo.name, newTeamRepo.access); await selectTeam(selectedTeam.value.id) }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not grant access' }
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
