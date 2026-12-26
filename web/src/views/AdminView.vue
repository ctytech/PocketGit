<template>
  <div>
    <PageHeader eyebrow="Host admin" title="Run the machine." description="Server health, people, invitations and the backup devices allowed to mirror this phone.">
      <template #actions><button class="btn secondary small" type="button" @click="reload">Refresh</button></template>
    </PageHeader>
    <div v-if="error" class="notice bad" style="margin-bottom: 14px">{{ error }}</div>

    <div v-if="server" class="grid grid-4" style="margin-bottom: 16px">
      <div class="card stat-card"><div class="stat-value">{{ server.running ? 'ON' : 'OFF' }}</div><div class="stat-label">Server</div><div class="stat-note">{{ siteInfo?.serverName || 'PocketGit' }}</div></div>
      <div class="card stat-card"><div class="stat-value">{{ server.serverRole === 'PRIMARY' ? '01' : '02' }}</div><div class="stat-label">{{ server.serverRole }}</div><div class="stat-note">{{ server.serverRole === 'PRIMARY' ? 'Source of truth' : 'Read-only mirror' }}</div></div>
      <div class="card stat-card"><div class="stat-value">{{ server.storage?.repoCount ?? 0 }}</div><div class="stat-label">Repositories</div><div class="stat-note">{{ formatBytes(server.storage?.lfsCount ? (server.storage.lfsBytes) : 0) }} LFS</div></div>
      <div class="card stat-card"><div class="stat-value">{{ formatBytes(usedBytes) }}</div><div class="stat-label">Local data</div><div class="stat-note">{{ formatBytes(server.storage?.freeBytes ?? 0) }} free</div></div>
    </div>

    <section v-if="server" class="card" style="margin-bottom: 16px">
      <div class="row-between">
        <div><p class="eyebrow">Server</p><h2 style="margin-top: 4px">Network & status</h2></div>
        <span class="badge" :class="server.serverRole === 'REPLICA' ? 'warn' : 'ok'">{{ server.serverRole.toLowerCase() }}</span>
      </div>
      <div class="admin-facts">
        <div class="data-pair"><span>Web URL</span><strong>{{ server.localUrl }}</strong></div>
        <div class="data-pair"><span>HTTP port</span><strong>{{ server.httpPort }}</strong></div>
        <div class="data-pair"><span>SSH port</span><strong>{{ server.sshPort }}</strong></div>
        <div v-if="server.sshHostKeyFingerprint" class="data-pair"><span>SSH host key</span><strong class="mono" style="overflow-wrap: anywhere">{{ server.sshHostKeyFingerprint }}</strong></div>
        <div class="data-pair"><span>HTTPS</span><strong>{{ server.httpsEnabled ? 'enabled (self-signed)' : 'off' }}</strong></div>
        <div class="data-pair"><span>Sync interval</span><strong>{{ server.syncIntervalMinutes }} min</strong></div>
        <div class="data-pair"><span>Version</span><strong>{{ server.version }}</strong></div>
        <div class="data-pair" style="grid-column: 1 / -1"><span>Storage path</span><strong class="mono" style="font-size: .75rem; overflow-wrap: anywhere">{{ server.storagePath }}</strong></div>
      </div>
      <p class="small-text faint" style="margin-top: 14px">Ports, HTTPS and always-on options are device-local settings. Change them on the host phone's Settings screen — this web page stays read-only for them.</p>
    </section>

    <div class="grid grid-2" style="align-items: start">
      <div class="stack">
        <section class="card">
          <div class="row-between">
            <div><p class="eyebrow">Redundancy</p><h2 style="margin-top: 4px">Backup devices</h2></div>
            <button class="btn small" type="button" :disabled="isReplica || generating" @click="generatePairing">{{ generating ? 'Generating…' : 'Generate pairing code' }}</button>
          </div>
          <p class="small-text muted" style="margin-top: 5px">Each backup phone gets its own revocable token. For a scannable QR, use the host phone's Backup tab.</p>
          <div v-if="pairing" class="token-reveal">
            <p class="eyebrow">Pairing details · shown until you leave</p>
            <div class="data-pair"><span>Primary URL</span><strong>{{ pairing.url }}</strong></div>
            <div class="data-pair" style="margin-top: 8px"><span>Token</span><strong class="mono" style="overflow-wrap: anywhere">{{ pairing.token }}</strong></div>
            <div v-if="pairing.pin" class="data-pair" style="margin-top: 8px"><span>Public key (SHA-256)</span><strong class="mono" style="overflow-wrap: anywhere">{{ pairing.pin }}</strong></div>
            <div class="form-actions"><button class="btn secondary small" type="button" @click="copyPairing">Copy URL + token</button><button class="btn ghost small" type="button" @click="pairing = null">Dismiss</button></div>
          </div>
          <div v-if="peers.length" class="stack" style="gap: 8px; margin-top: 14px">
            <div v-for="peer in peers" :key="peer.id" class="backup-row card pad-sm">
              <div class="grow">
                <div class="row"><strong>{{ peer.label }}</strong><span class="badge" :class="peer.lastSyncOk === false ? 'bad' : peer.lastSyncOk === true ? 'ok' : ''">{{ peer.lastSyncOk === true ? 'synced' : peer.lastSyncOk === false ? 'failed' : 'waiting' }}</span></div>
                <p class="small-text faint" style="margin-top: 3px">{{ peer.url || 'No contact yet' }} · {{ peer.lastSyncAt ? 'last sync ' + timeAgo(peer.lastSyncAt) : 'never synced' }}</p>
              </div>
              <button class="btn danger tiny" type="button" :disabled="isReplica" @click="revokePeer(peer)">Revoke</button>
            </div>
          </div>
          <p v-else class="small-text muted" style="margin-top: 14px">No backup devices are authorized.</p>
          <p class="small-text faint" style="margin-top: 12px">Revoking invalidates that device's snapshot, Git LFS and read-only git access immediately. Other devices are unaffected.</p>
        </section>

        <section class="card">
          <p class="eyebrow">Diagnostics</p>
          <h2 style="margin: 4px 0 12px">Recent logs</h2>
          <div v-if="logs.length" class="log-list">
            <div v-for="(line, index) in logs.slice(0, 20)" :key="index" class="log-row" :class="{ errorline: line.level === 'ERROR' }">
              <span class="log-time">{{ formatTimeOnly(line.time) }}</span><span class="log-level">{{ line.level }}</span><span>{{ line.message }}</span>
            </div>
          </div>
          <p v-else class="small-text muted">No log entries yet.</p>
        </section>
      </div>

      <div class="stack">
        <section class="card">
          <div class="row-between"><div><p class="eyebrow">People</p><h2 style="margin-top: 4px">Users</h2></div><span class="badge">{{ users.length }}</span></div>
          <div class="table-wrap" style="margin-top: 12px">
            <table class="table">
              <thead><tr><th>User</th><th>Role</th><th>Status</th><th></th></tr></thead>
              <tbody>
                <tr v-for="u in users" :key="u.id">
                  <td><strong>{{ u.username }}</strong></td>
                  <td>{{ u.role.toLowerCase() }}</td>
                  <td><span class="badge" :class="u.enabled ? 'ok' : 'bad'">{{ u.enabled ? 'enabled' : 'disabled' }}</span></td>
                  <td style="text-align: right"><button v-if="u.role !== 'ADMIN'" class="btn ghost tiny" type="button" :disabled="isReplica" @click="toggleUser(u)">{{ u.enabled ? 'Disable' : 'Enable' }}</button></td>
                </tr>
              </tbody>
            </table>
          </div>
        </section>

        <section class="card">
          <div class="row-between"><div><p class="eyebrow">Invite only</p><h2 style="margin-top: 4px">Invite codes</h2></div><button class="btn small" type="button" :disabled="isReplica" @click="createInvite">Create invite</button></div>
          <div v-if="lastInvite" class="token-reveal">
            <p class="eyebrow">New invite · single use</p>
            <code>{{ lastInvite.code }}</code>
            <p class="small-text faint" style="margin-top: 5px">Expires {{ formatDate(lastInvite.expiresAt) }}</p>
            <button class="btn secondary small" type="button" @click="copyInvite">Copy code</button>
          </div>
          <div v-if="invites.length" class="table-wrap" style="margin-top: 12px">
            <table class="table">
              <thead><tr><th>#</th><th>Status</th><th>Expires</th><th></th></tr></thead>
              <tbody>
                <tr v-for="inv in invites" :key="inv.id">
                  <td>#{{ inv.id }}</td>
                  <td><span class="badge" :class="inv.usedBy ? '' : 'accent'">{{ inv.usedBy ? 'used' : 'unused' }}</span></td>
                  <td class="small-text muted">{{ formatDate(inv.expiresAt) }}</td>
                  <td style="text-align: right"><button class="btn ghost tiny" type="button" :disabled="isReplica" @click="deleteInvite(inv.id)">Delete</button></td>
                </tr>
              </tbody>
            </table>
          </div>
          <p v-else class="small-text muted" style="margin-top: 12px">No invite codes yet.</p>
        </section>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { api, type BackupPeer, type InviteInfo, type PairingInfo, type ServerStatus, type User } from '../api'
import { isReplica, siteInfo } from '../site'
import { formatBytes, formatDate, timeAgo } from '../format'
import { copyText } from '../clipboard'
import { toast, toastError } from '../toast'
import PageHeader from '../components/PageHeader.vue'

const server = ref<ServerStatus | null>(null)
const users = ref<User[]>([])
const invites = ref<InviteInfo[]>([])
const peers = ref<BackupPeer[]>([])
const logs = ref<Array<{ time: number; level: string; message: string }>>([])
const pairing = ref<PairingInfo | null>(null)
const lastInvite = ref<{ code: string; expiresAt: number } | null>(null)
const error = ref('')
const generating = ref(false)

const usedBytes = computed(() => {
  const s = server.value?.storage
  return s ? s.gitBytes + s.lfsBytes + s.assetsBytes : 0
})

function formatTimeOnly(ts: number) { return new Date(ts).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }) }

async function reload() {
  error.value = ''
  try {
    ;[server.value, users.value, invites.value, peers.value, logs.value] = await Promise.all([
      api.adminServer(), api.adminUsers(), api.adminInvites(), api.adminBackup(), api.adminLogs(),
    ])
  } catch (e) { error.value = e instanceof Error ? e.message : 'Could not load admin data' }
}

async function toggleUser(u: User) {
  try { if (u.enabled) await api.adminDisableUser(u.id); else await api.adminEnableUser(u.id); await reload() }
  catch (e) { toastError(e, 'Could not change user') }
}
async function createInvite() {
  try { const inv = await api.adminCreateInvite(); lastInvite.value = inv; await reload() }
  catch (e) { toastError(e, 'Could not create invite') }
}
async function copyInvite() { if (lastInvite.value) { await copyText(lastInvite.value.code); toast('Invite code copied', 'success') } }
async function deleteInvite(id: number) {
  if (!window.confirm('Delete this invite code?')) return
  try { await api.adminDeleteInvite(id); await reload() } catch (e) { toastError(e, 'Could not delete invite') }
}
async function generatePairing() {
  generating.value = true
  try { pairing.value = await api.adminGeneratePairing(); await reload() }
  catch (e) { toastError(e, 'Could not generate a pairing token') }
  finally { generating.value = false }
}
async function copyPairing() {
  if (!pairing.value) return
  await copyText(pairing.value.url + '\n' + pairing.value.token)
  toast('Pairing details copied', 'success')
}
async function revokePeer(peer: BackupPeer) {
  if (!window.confirm('Revoke ' + peer.label + '? Its token will stop working immediately.')) return
  try { await api.adminDeleteBackupPeer(peer.id); await reload(); toast('Backup device revoked', 'success') }
  catch (e) { toastError(e, 'Could not revoke backup device') }
}

onMounted(reload)
</script>
