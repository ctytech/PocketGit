import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// Built into web/dist, then copied into app/src/main/assets/web by Gradle
// (syncWebAssets). Absolute base: with a relative base, deep links such
// as /owner/repo would request ./assets/... relative to the route and
// the SPA handler would fall back to index.html for the JS bundle, so
// the app never mounts. The server always serves the SPA at the root.
export default defineConfig({
  plugins: [vue()],
  base: '/',
  build: {
    outDir: 'dist',
    emptyOutDir: true,
  },
  server: {
    proxy: {
      '/api': 'http://127.0.0.1:8080',
      '/backup': 'http://127.0.0.1:8080',
      '/**/*.git': 'http://127.0.0.1:8080',
    },
  },
})
