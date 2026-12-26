<template>
  <div class="diff-block" role="group" aria-label="Diff">
    <p v-if="truncated" class="diff-note">Shown up to the server's size limit; the rest of this patch is not displayed.</p>
    <code>
      <span v-for="(line, index) in lines" :key="index" class="diff-line" :class="line.cls">{{ line.text || ' ' }}</span>
    </code>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
const props = defineProps<{ patch: string; truncated?: boolean }>()

type ShownLine = { text: string; cls: string }

const HEADER_PREFIXES = ['diff --git', 'index ', 'new file', 'deleted file', 'old mode', 'new mode', 'similarity index', 'rename from', 'rename to', 'Binary files', '\ No newline at end of file']

/**
 * Classifies each line by where it sits. Only lines above the first hunk
 * header are file headers: inside a hunk the first character decides, so an
 * added line that happens to start with "---" or "index " is still an addition.
 */
function classify(text: string, inHunk: boolean): string {
  if (text.startsWith('@@')) return 'hunk'
  if (!inHunk) return HEADER_PREFIXES.some((prefix) => text.startsWith(prefix)) ? 'meta' : 'context'
  if (text[0] === '+') return 'add'
  if (text[0] === '-') return 'del'
  return 'context'
}

const lines = computed<ShownLine[]>(() => {
  let inHunk = false
  return (props.patch || '').split('\n').map((text) => {
    if (text.startsWith('@@')) inHunk = true
    return { text, cls: classify(text, inHunk) }
  })
})
</script>
