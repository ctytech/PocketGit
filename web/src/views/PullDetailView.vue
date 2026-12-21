<template>
  <div v-if="error" class="error">{{ error }}</div>
  <template v-else-if="pr">
    <p><router-link :to="{ name: 'repo', params: { owner, repo }, query: { tab: 'pulls' } }">← {{ owner }}/{{ repo }}</router-link></p>
    <h1>#{{ pr.number }} {{ pr.title }}</h1>
    <p class="muted">{{ pr.headOwner && pr.headRepo ? `${pr.headOwner}/${pr.headRepo}:` : '' }}{{ pr.headBranch }} → {{ pr.baseBranch }} · by {{ pr.authorUsername }} · {{ pr.state.toLowerCase() }}</p>
    <div class="card markdown-body" v-html="bodyHtml"></div>
    <h2>Changes</h2>
    <div v-for="file in diffFiles" :key="file.path" class="card">
      <p><strong>{{ file.path }}</strong> <span class="badge">{{ file.changeType.toLowerCase() }}</span></p>
      <pre class="patch">{{ file.patch }}</pre>
    </div>
    <p v-if="diffFiles.length === 0" class="muted">No differences between the branches.</p>
    <button v-if="pr.state === 'OPEN'" @click="merge">Merge pull request</button>
    <p v-if="pr.mergedSha" class="muted">Merged as <code>{{ pr.mergedSha.slice(0, 7) }}</code></p>
    <h2>Comments</h2>
    <div v-for="comment in comments" :key="comment.id" class="card">
      <p class="muted">{{ comment.authorUsername }} · {{ formatDate(comment.createdAt) }}</p>
      <p>{{ comment.body }}</p>
    </div>
    <form @submit.prevent="addComment" class="card">
      <label>Comment</label>
      <textarea v-model="newBody" rows="3"></textarea>
      <button type="submit" style="margin-top: 0.5rem">Add comment</button>
    </form>
  </template>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import DOMPurify from 'dompurify'
import { marked } from 'marked'
import { api, formatDate, type Comment, type PullRequest } from '../api'

const props = defineProps<{ owner: string; repo: string; number: string }>()
const pr = ref<PullRequest | null>(null)
const comments = ref<Comment[]>([])
const diffFiles = ref<Array<{ path: string; oldPath: string | null; newPath: string | null; changeType: string; patch: string }>>([])
const newBody = ref('')
const error = ref('')
const bodyHtml = computed(() => (pr.value ? DOMPurify.sanitize(marked.parse(pr.value.body) as string) : ''))

async function reload() {
  comments.value = await api.pullComments(props.owner, props.repo, Number(props.number))
}

async function addComment() {
  await api.addPullComment(props.owner, props.repo, Number(props.number), newBody.value)
  newBody.value = ''
  await reload()
}

async function merge() {
  try {
    await api.mergePull(props.owner, props.repo, Number(props.number))
    pr.value = await api.getPull(props.owner, props.repo, Number(props.number))
  } catch (e) {
    error.value = e instanceof Error ? e.message : 'Merge failed'
  }
}

onMounted(async () => {
  try {
    pr.value = await api.getPull(props.owner, props.repo, Number(props.number))
    await reload()
    try {
      diffFiles.value = await api.pullDiff(props.owner, props.repo, Number(props.number))
    } catch {
      diffFiles.value = []
    }
  } catch (e) {
    error.value = e instanceof Error ? e.message : 'Pull request not found'
  }
})
</script>
