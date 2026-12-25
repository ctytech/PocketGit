<template>
  <div>
    <PageHeader eyebrow="About" title="Open source licenses." description="PocketGit is MIT licensed. The app and this web interface are built with the open-source components below, each under its own license. The same text is available as plain text at /licenses.md." />
    <section class="card licenses-card">
      <MarkdownView v-if="text" :source="text" />
      <p v-else-if="failed" class="notice bad">The notices could not be loaded from this server. In the PocketGit repository they are THIRD_PARTY_NOTICES.md.</p>
      <p v-else class="muted">Loading notices…</p>
    </section>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import MarkdownView from '../components/MarkdownView.vue'
import PageHeader from '../components/PageHeader.vue'

// THIRD_PARTY_NOTICES.md as shipped in the APK (assets/licenses.md). The Vite
// dev server proxies the path to the phone; see vite.config.ts.
const text = ref('')
const failed = ref(false)

onMounted(async () => {
  try {
    const response = await fetch('/licenses.md')
    if (!response.ok) throw new Error(String(response.status))
    // The page title is the h1; keep the document's own headings below it.
    text.value = (await response.text()).replace(/^(#{1,5}) /gm, '#$1 ')
  } catch {
    failed.value = true
  }
})
</script>
