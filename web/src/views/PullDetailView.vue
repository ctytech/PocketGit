<template>
  <div v-if="error" class="card"><h2>Pull request not found</h2><p class="muted" style="margin-top: 6px">{{ error }}</p></div>
  <div v-else-if="pr" class="detail-layout">
    <div class="detail-main">
      <router-link class="back-link" :to="{ name: 'repo', params: { owner, repo }, query: { tab: 'pulls' } }"><AppIcon name="arrowLeft" :size="15" /> All pull requests</router-link>
      <header class="page-head" style="margin-top: 14px">
        <div>
          <p class="eyebrow">Pull request #{{ pr.number }} · {{ pr.authorUsername }}</p>
          <h1>{{ pr.title }}</h1>
          <p class="lede">
            <code>{{ pr.headOwner && pr.headRepo ? pr.headOwner + '/' + pr.headRepo + ':' : '' }}{{ pr.headBranch }}</code>
            <span class="arrow-sep">→</span>
            <code>{{ pr.baseBranch }}</code>
          </p>
        </div>
        <span class="badge" :class="pr.state === 'OPEN' ? 'ok' : ''">{{ pr.state.toLowerCase() }}</span>
      </header>
      <section class="card">
        <div v-if="pr.body" class="markdown-wrap"><MarkdownView :source="pr.body" /></div>
        <p v-else class="small-text muted">No description was added.</p>
      </section>
      <div class="section-title" style="margin-top: 24px"><h2>Changes</h2><span>{{ diffFiles.length }} files</span></div>
      <div class="stack">
        <details v-for="(file, index) in diffFiles" :key="file.path" class="card diff-file" :open="index === 0">
          <summary><strong>{{ file.path }}</strong><span class="badge">{{ file.changeType.toLowerCase() }}</span></summary>
          <DiffView :patch="file.patch" />
        </details>
        <p v-if="diffFiles.length === 0" class="small-text muted">No differences between the branches.</p>
      </div>
      <div class="section-title" style="margin-top: 24px"><h2>Conversation</h2><span>{{ comments.length }} comments</span></div>
      <div class="stack" style="gap: 10px">
        <article v-for="comment in comments" :key="comment.id" class="card comment-card">
          <div class="row-between"><strong>{{ comment.authorUsername }}</strong><span class="small-text faint">{{ timeAgo(comment.createdAt) }}</span></div>
          <MarkdownView :source="comment.body" compact />
        </article>
        <p v-if="comments.length === 0" class="small-text muted">No comments yet.</p>
      </div>
      <form class="card" style="margin-top: 14px" @submit.prevent="addComment">
        <label class="field"><span>Add a comment</span><textarea v-model="newBody" rows="4" placeholder="Write a reply…"></textarea></label>
        <div class="form-actions"><button class="btn" type="submit" :disabled="!newBody.trim() || isReplica">Comment</button></div>
      </form>
    </div>
    <aside class="detail-side card">
      <p class="eyebrow">Review</p>
      <p style="margin: 8px 0 14px"><span class="badge" :class="pr.state === 'OPEN' ? 'ok' : ''">{{ pr.state.toLowerCase() }}</span></p>
      <button v-if="pr.state === 'OPEN'" class="btn block" type="button" :disabled="merging || isReplica" @click="merge">{{ merging ? 'Merging…' : 'Merge pull request' }}</button>
      <button v-if="pr.state === 'OPEN'" class="btn secondary small block" style="margin-top: 8px" type="button" :disabled="isReplica" @click="closePull">Close pull request</button>
      <button v-if="pr.state === 'CLOSED'" class="btn secondary small block" type="button" :disabled="isReplica" @click="reopen">Reopen</button>
      <p v-if="pr.mergedSha" class="small-text faint" style="margin-top: 10px">Merged as <code>{{ pr.mergedSha.slice(0, 7) }}</code></p>
      <hr class="rule" />
      <div class="side-data">
        <div class="data-pair"><span>Author</span><strong>{{ pr.authorUsername }}</strong></div>
        <div class="data-pair"><span>From</span><strong>{{ pr.headBranch }}</strong></div>
        <div class="data-pair"><span>Into</span><strong>{{ pr.baseBranch }}</strong></div>
        <div class="data-pair"><span>Opened</span><strong>{{ formatDate(pr.createdAt) }}</strong></div>
      </div>
    </aside>
  </div>
  <div v-else class="loading">Loading pull request</div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { api, type Comment, type PullRequest } from '../api'
import { formatDate, timeAgo } from '../format'
import { isReplica } from '../site'
import { toastError } from '../toast'
import AppIcon from '../components/AppIcon.vue'
import DiffView from '../components/DiffView.vue'
import MarkdownView from '../components/MarkdownView.vue'

const props = defineProps<{ owner: string; repo: string; number: string }>()
const pr = ref<PullRequest | null>(null)
const comments = ref<Comment[]>([])
const diffFiles = ref<Array<{ path: string; oldPath: string | null; newPath: string | null; changeType: string; patch: string }>>([])
const newBody = ref('')
const error = ref('')
const merging = ref(false)

async function reload() {
  comments.value = await api.pullComments(props.owner, props.repo, Number(props.number))
}
async function addComment() {
  try { await api.addPullComment(props.owner, props.repo, Number(props.number), newBody.value); newBody.value = ''; await reload() }
  catch (e) { toastError(e, 'Could not add comment') }
}
async function refresh() { pr.value = await api.getPull(props.owner, props.repo, Number(props.number)) }
async function merge() {
  merging.value = true
  try { await api.mergePull(props.owner, props.repo, Number(props.number)); await refresh() }
  catch (e) { toastError(e, 'Merge failed') }
  finally { merging.value = false }
}
async function closePull() {
  try { await api.updatePull(props.owner, props.repo, Number(props.number), { state: 'CLOSED' }); await refresh() }
  catch (e) { toastError(e, 'Could not close pull request') }
}
async function reopen() {
  try { await api.updatePull(props.owner, props.repo, Number(props.number), { state: 'OPEN' }); await refresh() }
  catch (e) { toastError(e, 'Could not reopen pull request') }
}
onMounted(async () => {
  try {
    pr.value = await api.getPull(props.owner, props.repo, Number(props.number))
    await reload()
    try { diffFiles.value = await api.pullDiff(props.owner, props.repo, Number(props.number)) }
    catch { diffFiles.value = [] }
  } catch (e) { error.value = e instanceof Error ? e.message : 'Pull request not found' }
})
</script>
