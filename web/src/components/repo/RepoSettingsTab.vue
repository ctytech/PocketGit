<template>
  <div class="stack">
    <div v-if="isReplica" class="notice warn">This is a read-only replica. Repository settings are managed on the primary.</div>

    <section class="card">
      <h3>General</h3>
      <p class="small-text muted" style="margin: 4px 0 14px">Rename is intentionally not supported — it would change every clone URL and backup path.</p>
      <form class="form-stack" @submit.prevent="saveGeneral">
        <label class="field"><span>Description</span><textarea v-model="description" rows="2" placeholder="What is this repository?"></textarea></label>
        <label class="field"><span>Visibility</span>
          <select v-model="visibility"><option value="PRIVATE">Private — only you and collaborators</option><option value="PUBLIC">Public — anyone with access to this server</option></select>
        </label>
        <p v-if="generalError" class="error">{{ generalError }}</p>
        <div class="form-actions"><button class="btn" type="submit" :disabled="saving || isReplica">{{ saving ? 'Saving…' : 'Save details' }}</button></div>
      </form>
    </section>

    <section class="card">
      <div class="row-between"><h3>Collaborators</h3><span class="badge">{{ collaborators.length }}</span></div>
      <p class="small-text muted" style="margin: 4px 0 12px">Give another account read, write or admin access to this repository.</p>
      <p v-if="collabError" class="notice warn">{{ collabError }}</p>
      <template v-else>
        <ul v-if="collaborators.length" class="list-clean">
          <li v-for="c in collaborators" :key="c.userId" class="list-row">
            <span class="row"><span class="avatar" style="width: 28px; height: 28px; font-size: .65rem">{{ initials(c.username) }}</span><strong>{{ c.username }}</strong> <span class="badge">{{ c.role.toLowerCase() }}</span></span>
            <button class="btn ghost tiny" type="button" :disabled="isReplica" @click="removeCollaborator(c.username)">Remove</button>
          </li>
        </ul>
        <p v-else class="small-text faint">No direct collaborators yet.</p>
        <form class="form-row" style="margin-top: 14px" @submit.prevent="addCollaborator">
          <label class="field grow"><span>Username</span><input v-model="newCollab.username" placeholder="teammate" /></label>
          <label class="field"><span>Role</span><select v-model="newCollab.role"><option value="READ">Read</option><option value="WRITE">Write</option><option value="ADMIN">Admin</option></select></label>
          <button class="btn" type="submit" :disabled="!newCollab.username.trim() || isReplica">Add</button>
        </form>
      </template>
    </section>

    <section class="card">
      <div class="row-between"><h3>Webhooks</h3><span class="badge">{{ webhooks.length }}</span></div>
      <p class="small-text muted" style="margin: 4px 0 12px">POST a signed JSON payload to an URL when something changes. Useful for small personal automations.</p>
      <p v-if="hookError" class="notice warn">{{ hookError }}</p>
      <template v-else>
        <ul v-if="webhooks.length" class="list-clean">
          <li v-for="hook in webhooks" :key="hook.id" class="list-row">
            <div class="grow">
              <div class="row"><code>{{ hook.url }}</code><button class="btn ghost tiny" type="button" @click="toggleDeliveries(hook.id)">{{ openHook === hook.id ? 'Hide deliveries' : 'Deliveries' }}</button></div>
              <p class="small-text faint">events: {{ hook.events }}</p>
              <ul v-if="openHook === hook.id" class="deliveries list-clean">
                <li v-if="deliveryError" class="error">{{ deliveryError }}</li>
                <li v-else-if="loadingHook === hook.id" class="small-text faint">Loading…</li>
                <li v-else-if="!deliveries[hook.id]?.length" class="small-text faint">No deliveries recorded yet. Each push tries this URL once.</li>
                <li v-for="d in deliveries[hook.id] ?? []" :key="d.id">
                  <span class="badge" :class="d.success ? 'ok' : 'bad'">{{ d.success ? 'delivered' : 'failed' }}</span>
                  <span>{{ d.event }}</span>
                  <span v-if="d.responseCode !== null">HTTP {{ d.responseCode }}</span>
                  <span v-else class="why">{{ d.error }}</span>
                  <span class="faint" style="margin-left: auto">{{ formatDate(d.createdAt) }}</span>
                </li>
              </ul>
            </div>
            <button class="btn ghost tiny" type="button" :disabled="isReplica" @click="deleteWebhook(hook.id)">Delete</button>
          </li>
        </ul>
        <p v-else class="small-text faint">No webhooks configured.</p>
        <form class="form-stack" style="margin-top: 14px" @submit.prevent="addWebhook">
          <div class="form-grid">
            <label class="field"><span>Payload URL</span><input v-model="newHook.url" placeholder="https://example.test/hook" /></label>
            <label class="field"><span>Events (comma separated)</span><input v-model="newHook.events" placeholder="push" /></label>
          </div>
          <label class="field"><span>Secret</span><input v-model="newHook.secret" type="password" placeholder="optional HMAC secret" /></label>
          <div class="form-actions"><button class="btn" type="submit" :disabled="!newHook.url.trim() || isReplica">Add webhook</button></div>
        </form>
      </template>
    </section>

    <section class="card danger-zone">
      <h3 style="color: var(--bad)">Danger zone</h3>
      <p class="small-text muted" style="margin: 4px 0 12px">Deleting removes the repository, issues, releases, LFS objects and assets. This cannot be undone. A replica will lose it on the next sync.</p>
      <button class="btn danger" type="button" :disabled="deleting || isReplica" @click="deleteRepo">{{ deleting ? 'Deleting…' : 'Delete this repository' }}</button>
    </section>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api, type Collaborator, type Repo, type WebhookDelivery, type WebhookInfo } from '../../api'
import { formatDate, initials } from '../../format'
import { isReplica } from '../../site'
import { toast, toastError } from '../../toast'

const props = defineProps<{ owner: string; repoName: string; repo: Repo }>()
const emit = defineEmits<{ (e: 'changed'): void }>()
const router = useRouter()

const description = ref(props.repo.description)
const visibility = ref(props.repo.visibility)
const saving = ref(false)
const deleting = ref(false)
const generalError = ref('')
const collabError = ref('')
const hookError = ref('')
const collaborators = ref<Collaborator[]>([])
const webhooks = ref<WebhookInfo[]>([])
const newCollab = reactive({ username: '', role: 'WRITE' })
const newHook = reactive({ url: '', events: 'push', secret: '' })
const openHook = ref<number | null>(null)
const deliveries = reactive<Record<number, WebhookDelivery[]>>({})
const loadingHook = ref<number | null>(null)
const deliveryError = ref('')

async function loadAccess() {
  try { collaborators.value = await api.listCollaborators(props.owner, props.repoName); collabError.value = '' }
  catch (e) { collabError.value = e instanceof Error ? e.message : 'Could not load collaborators' }
  try { webhooks.value = await api.listWebhooks(props.owner, props.repoName); hookError.value = '' }
  catch (e) { hookError.value = e instanceof Error ? e.message : 'Could not load webhooks' }
}

async function saveGeneral() {
  generalError.value = ''; saving.value = true
  try {
    await api.updateRepo(props.owner, props.repoName, { description: description.value, visibility: visibility.value })
    toast('Repository details saved', 'success')
    emit('changed')
  } catch (e) { generalError.value = e instanceof Error ? e.message : 'Could not save details' }
  finally { saving.value = false }
}

async function addCollaborator() {
  try {
    await api.setCollaborator(props.owner, props.repoName, newCollab.username.trim(), newCollab.role)
    newCollab.username = ''
    await loadAccess()
    toast('Collaborator added', 'success')
  } catch (e) { collabError.value = e instanceof Error ? e.message : 'Could not add collaborator' }
}
async function removeCollaborator(username: string) {
  try { await api.removeCollaborator(props.owner, props.repoName, username); await loadAccess() }
  catch (e) { collabError.value = e instanceof Error ? e.message : 'Could not remove collaborator' }
}

async function addWebhook() {
  try {
    await api.createWebhook(props.owner, props.repoName, {
      url: newHook.url.trim(), secret: newHook.secret, events: newHook.events.split(',').map((s) => s.trim()).filter(Boolean),
    })
    newHook.url = ''; newHook.secret = ''
    await loadAccess()
    toast('Webhook added', 'success')
  } catch (e) { hookError.value = e instanceof Error ? e.message : 'Could not add webhook' }
}
/** Opens or closes the delivery list of one hook. It is fetched on every open, so it shows the latest pushes. */
async function toggleDeliveries(id: number) {
  if (openHook.value === id) { openHook.value = null; return }
  openHook.value = id
  deliveries[id] = []
  deliveryError.value = ''
  loadingHook.value = id
  try { deliveries[id] = await api.listWebhookDeliveries(props.owner, props.repoName, id) }
  catch (e) { if (openHook.value === id) deliveryError.value = e instanceof Error ? e.message : 'Could not load deliveries' }
  finally { if (loadingHook.value === id) loadingHook.value = null }
}
async function deleteWebhook(id: number) {
  try { await api.deleteWebhook(props.owner, props.repoName, id); delete deliveries[id]; await loadAccess() }
  catch (e) { hookError.value = e instanceof Error ? e.message : 'Could not delete webhook' }
}

async function deleteRepo() {
  if (!window.confirm('Delete ' + props.owner + '/' + props.repoName + ' and all of its history? This cannot be undone.')) return
  deleting.value = true
  try {
    await api.deleteRepo(props.owner, props.repoName)
    toast('Repository deleted')
    await router.push({ name: 'repositories' })
  } catch (e) { toastError(e, 'Could not delete repository') }
  finally { deleting.value = false }
}

onMounted(loadAccess)
</script>
