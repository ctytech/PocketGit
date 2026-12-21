<template>
  <div v-if="error" class="card"><h2>Issue not found</h2><p class="muted" style="margin-top: 6px">{{ error }}</p></div>
  <div v-else-if="issue" class="detail-layout">
    <div class="detail-main">
      <router-link class="back-link" :to="{ name: 'repo', params: { owner, repo }, query: { tab: 'issues' } }"><AppIcon name="arrowLeft" :size="15" /> All issues</router-link>
      <header class="page-head" style="margin-top: 14px">
        <div>
          <p class="eyebrow">Issue #{{ issue.number }} · {{ issue.authorUsername }}</p>
          <h1>{{ issue.title }}</h1>
          <p class="lede">Opened {{ formatDate(issue.createdAt) }}</p>
        </div>
        <span class="badge" :class="issue.state === 'OPEN' ? 'ok' : ''">{{ issue.state.toLowerCase() }}</span>
      </header>
      <section class="card">
        <div v-if="issue.body" class="markdown-wrap"><MarkdownView :source="issue.body" /></div>
        <p v-else class="muted small-text">No description was added.</p>
      </section>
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
      <p class="eyebrow">State</p>
      <p style="margin: 8px 0 16px"><span class="badge" :class="issue.state === 'OPEN' ? 'ok' : ''">{{ issue.state.toLowerCase() }}</span></p>
      <button class="btn secondary small block" type="button" :disabled="isReplica" @click="toggleState">{{ issue.state === 'OPEN' ? 'Close issue' : 'Reopen issue' }}</button>
      <hr class="rule" />
      <div class="side-data">
        <div class="data-pair"><span>Author</span><strong>{{ issue.authorUsername }}</strong></div>
        <div class="data-pair"><span>Opened</span><strong>{{ formatDate(issue.createdAt) }}</strong></div>
        <div class="data-pair"><span>Updated</span><strong>{{ formatDate(issue.updatedAt) }}</strong></div>
      </div>
    </aside>
  </div>
  <div v-else class="loading">Loading issue</div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { api, type Comment, type Issue } from '../api'
import { formatDate, timeAgo } from '../format'
import { isReplica } from '../site'
import { toastError } from '../toast'
import AppIcon from '../components/AppIcon.vue'
import MarkdownView from '../components/MarkdownView.vue'

const props = defineProps<{ owner: string; repo: string; number: string }>()
const issue = ref<Issue | null>(null)
const comments = ref<Comment[]>([])
const newBody = ref('')
const error = ref('')

async function reload() {
  comments.value = await api.issueComments(props.owner, props.repo, Number(props.number))
}
async function addComment() {
  try { await api.addIssueComment(props.owner, props.repo, Number(props.number), newBody.value); newBody.value = ''; await reload() }
  catch (e) { toastError(e, 'Could not add comment') }
}
async function toggleState() {
  if (!issue.value) return
  const state = issue.value.state === 'OPEN' ? 'CLOSED' : 'OPEN'
  try { await api.updateIssue(props.owner, props.repo, Number(props.number), { state }); issue.value = { ...issue.value, state } }
  catch (e) { toastError(e, 'Could not change issue state') }
}
onMounted(async () => {
  try {
    issue.value = await api.getIssue(props.owner, props.repo, Number(props.number))
    await reload()
  } catch (e) { error.value = e instanceof Error ? e.message : 'Issue not found' }
})
</script>
