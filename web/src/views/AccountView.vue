<template>
  <div>
    <PageHeader eyebrow="Account" title="Your keys to the host." description="Personal access tokens and SSH keys for git and the REST API. Passwords work too, but tokens are easier to revoke." />
    <div class="profile-strip card">
      <span class="avatar big">{{ initials(user?.username || '?') }}</span>
      <div class="grow"><strong>{{ user?.username }}</strong><p class="small-text muted">{{ user?.role === 'ADMIN' ? 'Administrator' : 'Member' }} · joined {{ formatDate(user?.createdAt) }}</p></div>
    </div>
    <div v-if="error" class="notice bad" style="margin-bottom: 14px">{{ error }}</div>
    <div class="grid grid-2" style="align-items: start">
      <section class="card">
        <div class="section-title"><h2>Personal access tokens</h2><span>{{ tokens.length }}</span></div>
        <p class="small-text muted">Use a token as the password for HTTP git, or as <code>Authorization: Bearer &lt;token&gt;</code> for the API.</p>
        <form class="form-row" style="margin-top: 14px" @submit.prevent="createToken">
          <label class="field grow"><span>Token name</span><input v-model="tokenName" placeholder="laptop-git" /></label>
          <button class="btn" type="submit" :disabled="!tokenName.trim()">Create token</button>
        </form>
        <div v-if="createdToken" class="token-reveal">
          <p class="eyebrow">New token · shown once</p>
          <code>{{ createdToken }}</code>
          <button class="btn secondary small" type="button" @click="copyCreated">Copy token</button>
          <button class="btn ghost small" type="button" @click="createdToken = ''">Dismiss</button>
        </div>
        <ul v-if="tokens.length" class="list-clean" style="margin-top: 16px">
          <li v-for="t in tokens" :key="t.id" class="list-row">
            <div><strong>{{ t.name }}</strong><p class="small-text faint"><code>{{ t.prefix }}…</code> · created {{ timeAgo(t.createdAt) }}<span v-if="t.lastUsedAt"> · used {{ timeAgo(t.lastUsedAt) }}</span></p></div>
            <button class="btn ghost tiny" type="button" @click="removeToken(t.id)">Revoke</button>
          </li>
        </ul>
        <p v-else class="small-text faint" style="margin-top: 14px">No personal access tokens yet.</p>
      </section>

      <section class="card">
        <div class="section-title"><h2>SSH keys</h2><span>{{ sshKeys.length }}</span></div>
        <p class="small-text muted">Public keys accepted by the phone's SSH server. The fingerprint is computed locally.</p>
        <ul v-if="sshKeys.length" class="list-clean" style="margin-top: 14px">
          <li v-for="key in sshKeys" :key="key.id" class="list-row">
            <div class="grow"><strong>{{ key.title }}</strong><p class="small-text faint"><code>{{ key.fingerprint }}</code> · added {{ timeAgo(key.createdAt) }}</p></div>
            <button class="btn ghost tiny" type="button" @click="removeSshKey(key.id)">Delete</button>
          </li>
        </ul>
        <form class="form-stack" style="margin-top: 16px" @submit.prevent="createSshKey">
          <label class="field"><span>Title</span><input v-model="sshTitle" placeholder="work-laptop" /></label>
          <label class="field"><span>Public key</span><textarea v-model="sshKey" rows="3" placeholder="ssh-ed25519 AAAAC3Nza… comment"></textarea></label>
          <div class="form-actions"><button class="btn" type="submit" :disabled="!sshTitle.trim() || !sshKey.trim()">Add SSH key</button></div>
        </form>
      </section>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { api, type SshKeyInfo, type TokenInfo } from '../api'
import { currentUser } from '../auth'
import { formatDate, initials, timeAgo } from '../format'
import { copyText } from '../clipboard'
import { toast, toastError } from '../toast'

const user = currentUser
const tokens = ref<TokenInfo[]>([])
const sshKeys = ref<SshKeyInfo[]>([])
const tokenName = ref('')
const createdToken = ref('')
const sshTitle = ref('')
const sshKey = ref('')
const error = ref('')

async function reload() {
  try { [tokens.value, sshKeys.value] = await Promise.all([api.listTokens(), api.listSshKeys()]) }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not load account data' }
}
async function createToken() {
  try { createdToken.value = (await api.createToken(tokenName.value)).token; tokenName.value = ''; await reload() }
  catch (e) { toastError(e, 'Could not create token') }
}
async function copyCreated() { if (createdToken.value) { await copyText(createdToken.value); toast('Token copied', 'success') } }
async function removeToken(id: number) {
  if (!window.confirm('Revoke this token? Any client using it will stop working.')) return
  try { await api.deleteToken(id); await reload() } catch (e) { toastError(e, 'Could not revoke token') }
}
async function createSshKey() {
  try { await api.createSshKey(sshTitle.value.trim(), sshKey.value.trim()); sshTitle.value = ''; sshKey.value = ''; await reload(); toast('SSH key added', 'success') }
  catch (e) { toastError(e, 'Could not add SSH key') }
}
async function removeSshKey(id: number) {
  if (!window.confirm('Delete this SSH key?')) return
  try { await api.deleteSshKey(id); await reload() } catch (e) { toastError(e, 'Could not delete SSH key') }
}
onMounted(reload)
</script>
