<template>
  <div>
    <PageHeader eyebrow="New repository" title="Start something new." description="It will live on this phone and be reachable over your LAN or private VPN." />
    <div class="form-grid" style="grid-template-columns: minmax(0, 1.25fr) minmax(240px, .75fr); align-items: start">
      <section class="card">
        <p v-if="!user" class="notice warn">You need to <router-link :to="{ name: 'login' }">log in</router-link> before creating a repository.</p>
        <form v-else class="form-stack" @submit.prevent="submit">
          <label class="field"><span>Repository name</span><input v-model="name" placeholder="my-project" autocomplete="off" />
            <small class="hint">Letters, digits, dot, hyphen and underscore. No spaces.</small></label>
          <label class="field"><span>Description</span><input v-model="description" placeholder="What is this project?" /></label>
          <div class="field">
            <span>Visibility</span>
            <div class="grid grid-2" style="gap: 10px">
              <label class="visibility-option" :class="{ active: visibility === 'private' }">
                <input v-model="visibility" type="radio" value="private" />
                <span><strong>Private</strong><small>Only you and invited collaborators.</small></span>
                <AppIcon name="lock" :size="17" />
              </label>
              <label class="visibility-option" :class="{ active: visibility === 'public' }">
                <input v-model="visibility" type="radio" value="public" />
                <span><strong>Public</strong><small>Anyone on this server can view it.</small></span>
                <AppIcon name="globe" :size="17" />
              </label>
            </div>
          </div>
          <label class="checkbox-line"><input v-model="initializeReadme" type="checkbox" /> <span>Initialize with a README.md so the repository has a first commit.</span></label>
          <p v-if="error" class="error" role="alert">{{ error }}</p>
          <div class="form-actions"><button class="btn" type="submit" :disabled="submitting">{{ submitting ? 'Creating…' : 'Create repository' }}</button></div>
        </form>
      </section>
      <aside class="card">
        <p class="eyebrow">Later, from your terminal</p>
        <h2 style="margin: 8px 0 12px">Clone and push</h2>
        <p class="small-text muted">After creating the repository, use the clone address shown on its page.</p>
        <pre class="code-block">git clone http://&lt;phone-ip&gt;:{{ siteInfo?.httpPort || 8080 }}/{{ user?.username || 'you' }}/{{ name || 'repo' }}.git</pre>
        <p class="small-text faint" style="margin-top: 12px">Large files? Set up Git LFS from the repository page.</p>
        <hr class="rule" />
        <p class="eyebrow">Hosted in your pocket</p>
        <p class="small-text muted" style="margin-top: 8px">Repositories are stored privately on the phone. Use Backup to keep a second copy on another phone.</p>
      </aside>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../api'
import { currentUser } from '../auth'
import { siteInfo } from '../site'
import PageHeader from '../components/PageHeader.vue'
import AppIcon from '../components/AppIcon.vue'

const router = useRouter()
const user = currentUser
const name = ref('')
const description = ref('')
const visibility = ref('private')
const initializeReadme = ref(true)
const error = ref('')
const submitting = ref(false)

async function submit() {
  error.value = ''
  submitting.value = true
  try {
    const repo = await api.createRepo({ name: name.value.trim(), description: description.value, visibility: visibility.value, initializeReadme: initializeReadme.value })
    await router.push(`/${repo.ownerUsername}/${repo.name}`)
  } catch (e) {
    error.value = e instanceof Error ? e.message : 'Could not create repository'
  } finally { submitting.value = false }
}
</script>
