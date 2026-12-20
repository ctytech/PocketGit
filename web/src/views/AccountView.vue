<template>
  <h1>Account</h1>
  <div v-if="error" class="error">{{ error }}</div>
  <section class="card">
    <h2>Personal access tokens</h2>
    <p class="muted">Use a token as the password (or Bearer token) for HTTP git and the API.</p>
    <form class="row" @submit.prevent="createToken">
      <input v-model="tokenName" placeholder="Token name" />
      <button type="submit">Create token</button>
    </form>
    <p v-if="createdToken" class="muted">New token (shown once): <strong>{{ createdToken }}</strong></p>
    <ul>
      <li v-for="t in tokens" :key="t.id">{{ t.name }} — <code>{{ t.prefix }}…</code> — {{ formatDate(t.createdAt) }}
        <button class="secondary danger" @click="deleteToken(t.id)">Revoke</button>
      </li>
    </ul>
  </section>
  <section class="card">
    <h2>SSH keys</h2>
    <form @submit.prevent="createSshKey">
      <label>Title</label>
      <input v-model="sshTitle" />
      <label>Public key (OpenSSH format)</label>
      <textarea v-model="sshKey" rows="3" placeholder="ssh-ed25519 AAAAC3... comment"></textarea>
      <button type="submit" style="margin-top: 0.5rem">Add SSH key</button>
    </form>
    <ul>
      <li v-for="k in sshKeys" :key="k.id">{{ k.title }} — {{ k.fingerprint }}
        <button class="secondary danger" @click="deleteSshKey(k.id)">Delete</button>
      </li>
    </ul>
  </section>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { api, formatDate, type SshKeyInfo, type TokenInfo } from '../api'

const tokens = ref<TokenInfo[]>([])
const sshKeys = ref<SshKeyInfo[]>([])
const tokenName = ref('')
const createdToken = ref('')
const sshTitle = ref('')
const sshKey = ref('')
const error = ref('')

async function reload() {
  try {
    ;[tokens.value, sshKeys.value] = await Promise.all([api.listTokens(), api.listSshKeys()])
  } catch (e) {
    error.value = e instanceof Error ? e.message : 'Failed to load account data'
  }
}

async function createToken() {
  const created = await api.createToken(tokenName.value)
  createdToken.value = created.token
  tokenName.value = ''
  await reload()
}

async function deleteToken(id: number) {
  await api.deleteToken(id)
  await reload()
}

async function createSshKey() {
  await api.createSshKey(sshTitle.value, sshKey.value)
  sshTitle.value = ''
  sshKey.value = ''
  await reload()
}

async function deleteSshKey(id: number) {
  await api.deleteSshKey(id)
  await reload()
}

onMounted(reload)
</script>
