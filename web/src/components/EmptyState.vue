<template>
  <div class="empty-state">
    <div class="empty-icon"><AppIcon :name="icon || 'repos'" :size="24" /></div>
    <h3>{{ title }}</h3>
    <p v-if="text">{{ text }}</p>
    <div v-if="$slots.default" class="empty-actions"><slot /></div>
  </div>
</template>

<script setup lang="ts">
import AppIcon from './AppIcon.vue'
withDefaults(defineProps<{ icon?: string; title: string; text?: string }>(), { icon: 'repos' })
</script>
