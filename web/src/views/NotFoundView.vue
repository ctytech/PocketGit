<template>
  <div>
    <PageHeader eyebrow="404" title="There is nothing at this address." description="The link may be old, or the repository, issue or pull request may have been deleted." />
    <p><router-link class="btn secondary" to="/">Back to the start page</router-link></p>
  </div>
</template>

<script setup lang="ts">
import PageHeader from '../components/PageHeader.vue'
</script>
