<template>
  <h1>Admin</h1>
  <div v-if="error" class="error">{{ error }}</div>

  <section class="card">
    <h2>Server</h2>
    <template v-if="server">
      <p>Running: {{ server.running }} · Role: {{ server.serverRole }} · HTTP {{ server.httpPort }} (HTTPS: {{ server.httpsEnabled }}) · SSH {{ server.sshPort }} · Sync every {{ server.syncIntervalMinutes }} min</p>
      <p class="muted">Local URL: {{ server.localUrl }} · Storage: {{ server.storagePath }} · SAF folder: {{ server.safFolder || 'none' }} · Version {{ server.version }}</p>
    </template>
  </section>

  <section class="card" v-if="server">
    <h2>Server settings</h2>
    <form @submit.prevent="saveServerSettings" class="row">
      <label>HTTP port <input v-model.number="settings.httpPort" type="number" style="width: 6rem" /></label>
      <label>SSH port <input v-model.number="settings.sshPort" type="number" style="width: 6rem" /></label>
      <label>Sync interval (minutes) <input v-model.number="settings.syncIntervalMinutes" type="number" style="width: 6rem" /></label>
      <label><input type="checkbox" v-model="settings.httpsEnabled" style="width: auto" /> HTTPS (self-signed)</label>
      <button type="submit">Save settings</button>
    </form>
    <p class="muted">Port and HTTPS changes take effect after restarting the server from the phone GUI.</p>
    <p v-if="settingsMessage" class="muted">{{ settingsMessage }}</p>
  </section>

  <section class="card">
    <h2>Users</h2>
    <table>
      <tbody>
        <tr v-for="u in users" :key="u.id">
          <td>{{ u.username }}</td>
          <td>{{ u.role }}</td>
          <td>{{ u.enabled ? 'enabled' : 'disabled' }}</td>
          <td>
            <button v-if="u.enabled" class="secondary" @click="disableUser(u.id)">Disable</button>
            <button v-else class="secondary" @click="enableUser(u.id)">Enable</button>
          </td>
        </tr>
      </tbody>
    </table>
  </section>

  <section class="card">
    <h2>Invite codes</h2>
    <button @click="createInvite">Create invite code</button>
    <p v-if="lastCode" class="muted">New invite code (shown once): <strong>{{ lastCode }}</strong></p>
    <ul>
      <li v-for="inv in invites" :key="inv.id">#{{ inv.id }} — {{ inv.usedBy ? 'used' : 'unused' }} — expires {{ formatDate(inv.expiresAt) }}</li>
    </ul>
  </section>

  <section class="card">
    <h2>Backup pairing</h2>
    <p class="muted">Generate a pairing token, then scan its QR code (or enter URL + token) on a replica device. Replicas sync repos + database automatically.</p>
    <button @click="generatePairing">Generate pairing token</button>
    <div v-if="pairing">
      <p>URL: <code>{{ pairing.url }}</code></p>
      <p>Token: <code>{{ pairing.token }}</code></p>
      <p class="muted">Expires {{ formatDate(pairing.expiresAt) }}</p>
    </div>
    <h3>Known replicas</h3>
    <ul>
      <li v-for="peer in peers" :key="peer.id">{{ peer.label }} — {{ peer.url || '(not yet contacted)' }} — last sync {{ peer.lastSyncAt ? formatDate(peer.lastSyncAt) : 'never' }}</li>
    </ul>
  </section>

  <section class="card">
    <h2>Recent logs</h2>
    <pre>{{ logs.map((l) => `${new Date(l.time).toISOString()} [${l.level}] ${l.message}`).join('\n') || 'No log entries yet.' }}</pre>
  </section>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { api, formatDate, type ServerStatus, type User } from '../api'

const users = ref<User[]>([])
const invites = ref<Array<{ id: number; createdBy: number; createdAt: number; expiresAt: number; usedBy: number | null }>>([])
const server = ref<ServerStatus | null>(null)
const peers = ref<Array<{ id: number; label: string; url: string; pairedAt: number; lastSyncAt: number | null; lastSyncOk: boolean | null }>>([])
const logs = ref<Array<{ time: number; level: string; message: string }>>([])
const lastCode = ref('')
const pairing = ref<{ url: string; token: string; expiresAt: number } | null>(null)
const error = ref('')
const settings = ref({ httpPort: 8080, sshPort: 2222, syncIntervalMinutes: 5, httpsEnabled: false })
const settingsMessage = ref('')

async function reload() {
  try {
    ;[users.value, invites.value, server.value, peers.value, logs.value] = await Promise.all([
      api.adminUsers(), api.adminInvites(), api.adminServer(), api.adminBackup(), api.adminLogs(),
    ])
    if (server.value) {
      settings.value = {
        httpPort: server.value.httpPort,
        sshPort: server.value.sshPort,
        syncIntervalMinutes: server.value.syncIntervalMinutes,
        httpsEnabled: server.value.httpsEnabled,
      }
    }
  } catch (e) {
    error.value = e instanceof Error ? e.message : 'Failed to load admin data'
  }
}

async function saveServerSettings() {
  settingsMessage.value = ''
  try {
    await api.adminUpdateServer(settings.value)
    settingsMessage.value = 'Settings saved. Restart the server from the phone GUI to apply port/HTTPS changes.'
    await reload()
  } catch (e) {
    error.value = e instanceof Error ? e.message : 'Could not save server settings'
  }
}

async function createInvite() {
  const invite = await api.adminCreateInvite()
  lastCode.value = invite.code
  await reload()
}

async function generatePairing() {
  pairing.value = await api.adminGeneratePairing()
  await reload()
}

async function disableUser(id: number) {
  await api.adminDisableUser(id)
  await reload()
}

async function enableUser(id: number) {
  await api.adminEnableUser(id)
  await reload()
}

onMounted(reload)
</script>
