<template>
  <div class="markdown-body" :class="{ compact: compact }" v-html="html"></div>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue'

const props = defineProps<{ source: string; compact?: boolean }>()
const html = ref('')
let renderToken = 0
let libs: Promise<{ marked: typeof import('marked'); purifier: typeof import('dompurify').default }> | null = null

function loadLibs() {
  if (!libs) {
    libs = Promise.all([import('marked'), import('dompurify')]).then(([marked, dompurify]) => ({
      marked, purifier: dompurify.default,
    }))
  }
  return libs
}

watch(() => props.source, async (source) => {
  const token = ++renderToken
  if (!source || !source.trim()) { html.value = ''; return }
  try {
    const { marked, purifier } = await loadLibs()
    const rendered = await marked.marked.parse(source)
    if (token === renderToken) html.value = purifier.sanitize(rendered)
  } catch {
    if (token === renderToken) html.value = '<p class="muted">Preview unavailable.</p>'
  }
}, { immediate: true })
</script>
