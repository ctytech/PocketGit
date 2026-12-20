import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// Built into web/dist, then copied into app/src/main/assets/web by Gradle
// (syncWebAssets). Relative base so the SPA works from any mount path.
export default defineConfig({
  plugins: [vue()],
  base: './',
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
