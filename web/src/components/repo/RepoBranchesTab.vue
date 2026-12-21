<template>
  <div class="stack">
    <div class="grid grid-2">
      <section class="card">
        <div class="row-between"><h3>Branches</h3><span class="badge">{{ branches.length }}</span></div>
        <div v-if="!branches.length" class="small-text muted" style="margin-top: 12px">No branches yet.</div>
        <ul v-else class="list-clean" style="margin-top: 10px">
          <li v-for="b in branches" :key="b.name" class="branch-row">
            <span class="row"><AppIcon name="branch" :size="15" /> <strong>{{ b.name }}</strong> <span v-if="b.name === repo.defaultBranch" class="badge accent">default</span></span>
            <code>{{ b.sha.slice(0, 7) }}</code>
          </li>
        </ul>
      </section>
      <section class="card">
        <div class="row-between"><h3>Tags</h3><span class="badge">{{ tags.length }}</span></div>
        <div v-if="!tags.length" class="small-text muted" style="margin-top: 12px">No tags yet.</div>
        <ul v-else class="list-clean" style="margin-top: 10px">
          <li v-for="t in tags" :key="t.name" class="branch-row">
            <span class="row"><AppIcon name="tag" :size="15" /> <strong>{{ t.name }}</strong></span>
            <code>{{ t.sha.slice(0, 7) }}</code>
          </li>
        </ul>
      </section>
    </div>

    <section class="card">
      <h3>Create a tag</h3>
      <p class="small-text muted" style="margin: 5px 0 12px">Point a new tag at any branch.</p>
      <form class="form-row" @submit.prevent="createTag">
        <label class="field grow"><span>Tag name</span><input v-model="tagName" placeholder="v1.0.0" /></label>
        <label class="field"><span>Target</span><select v-model="targetRef"><option v-for="b in branches" :key="b.name" :value="b.name">{{ b.name }}</option></select></label>
        <button class="btn" type="submit" :disabled="!tagName.trim() || !targetRef || isReplica">Create tag</button>
      </form>
      <p v-if="error" class="error" style="margin-top: 8px">{{ error }}</p>
    </section>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { api, type Repo } from '../../api'
import { isReplica } from '../../site'
import { toast, toastError } from '../../toast'
import AppIcon from '../AppIcon.vue'

const props = defineProps<{ owner: string; repoName: string; repo: Repo; branches: Array<{ name: string; sha: string }> }>()
const emit = defineEmits<{ (e: 'changed'): void }>()
const tags = ref<Array<{ name: string; sha: string }>>([])
const tagName = ref('')
const targetRef = ref(props.branches[0]?.name || props.repo.defaultBranch)
const error = ref('')

async function loadTags() {
  try { tags.value = await api.tags(props.owner, props.repoName) }
  catch (e) { error.value = e instanceof Error ? e.message : 'Could not load tags' }
}
async function createTag() {
  error.value = ''
  try {
    await api.createTag(props.owner, props.repoName, tagName.value.trim(), targetRef.value)
    tagName.value = ''
    toast('Tag created', 'success')
    await loadTags()
    emit('changed')
  } catch (e) { error.value = e instanceof Error ? e.message : 'Could not create tag' }
}
onMounted(loadTags)
</script>
