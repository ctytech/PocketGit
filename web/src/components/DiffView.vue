<template>
  <div class="diff-block" role="group" aria-label="Diff">
    <code>
      <span v-for="(line, index) in lines" :key="index" class="diff-line" :class="lineClass(line)">{{ line || ' ' }}</span>
    </code>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
const props = defineProps<{ patch: string }>()
const lines = computed(() => (props.patch || '').split('\n'))
function lineClass(line: string): string {
  if (line.startsWith('@@')) return 'hunk'
  if (line.startsWith('+++') || line.startsWith('---') || line.startsWith('diff --git') || line.startsWith('index ') || line.startsWith('new file') || line.startsWith('deleted file')) return 'meta'
  if (line.startsWith('+')) return 'add'
  if (line.startsWith('-')) return 'del'
  return 'context'
}
</script>
