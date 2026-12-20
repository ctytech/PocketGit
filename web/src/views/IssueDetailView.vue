<template>
  <div v-if="error" class="error">{{ error }}</div>
  <template v-else-if="issue">
    <p><router-link :to="{ name: 'repo', params: { owner, repo }, query: { tab: 'issues' } }">← {{ owner }}/{{ repo }}</router-link></p>
    <h1>#{{ issue.number }} {{ issue.title }}</h1>
    <p class="muted">by {{ issue.authorUsername }} · {{ formatDate(issue.createdAt) }} · {{ issue.state.toLowerCase() }}</p>
    <div class="card markdown-body" v-html="bodyHtml"></div>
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
import { api, formatDate, type Comment, type Issue } from '../api'

const props = defineProps<{ owner: string; repo: string; number: string }>()
const issue = ref<Issue | null>(null)
const comments = ref<Comment[]>([])
const newBody = ref('')
const error = ref('')
const bodyHtml = computed(() => (issue.value ? DOMPurify.sanitize(marked.parse(issue.value.body) as string) : ''))

async function reload() {
  comments.value = await api.issueComments(props.owner, props.repo, Number(props.number))
}

async function addComment() {
  await api.addIssueComment(props.owner, props.repo, Number(props.number), newBody.value)
  newBody.value = ''
  await reload()
}

onMounted(async () => {
  try {
    issue.value = await api.getIssue(props.owner, props.repo, Number(props.number))
    await reload()
  } catch (e) {
    error.value = e instanceof Error ? e.message : 'Issue not found'
  }
})
</script>
