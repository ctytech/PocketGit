import { defineConfig, type Plugin } from 'vite'
import vue from '@vitejs/plugin-vue'
import { gzipSync } from 'node:zlib'
import { mkdirSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs'
import { dirname, join, relative, resolve } from 'node:path'

// Pre-compress text assets at build time, then serve the .gz sibling with
// Content-Encoding: gzip. Saves megabytes on phone links without bringing a
// compression dependency into the Android runtime.
function precompressAssets() {
  const root = resolve(process.cwd(), 'dist')
  const walk = (dir: string) => {
    for (const name of readdirSync(dir)) {
      const full = join(dir, name)
      if (statSync(full).isDirectory()) walk(full)
      else if (/\.(js|css|html|svg|json)$/.test(name) && statSync(full).size > 1024) {
        // Android's asset merger rejects foo.js and foo.js.gz side by side
        // (it treats them as the same resource). Keep the pre-compressed
        // twins in a parallel precompressed tree and let the server pick them.
        const gz = join(root, 'precompressed', relative(root, full) + '.gzbin')
        mkdirSync(dirname(gz), { recursive: true })
        writeFileSync(gz, gzipSync(readFileSync(full), { level: 9 }))
      }
    }
  }
  return {
    name: 'pocketgit-precompress',
    apply: 'build' as const,
    closeBundle() { walk(root) },
  }
}

// The license header at the top of a package's source file, as a /*! */
// comment, which minifiers keep.
function licenseHeader(file: string): string {
  const source = readFileSync(resolve(process.cwd(), 'node_modules', file), 'utf8')
  const header = source.match(/^\s*\/\*\*[\s\S]*?\*\//)?.[0]
  if (!header) throw new Error(`No license header at the top of ${file}`)
  return header.replace(/^\/\*\*/, '/*!')
}

// Rollup drops ordinary comments when it renders a chunk. That removes the
// license header of a library whose header is not a legal-comment marker
// (marked). Put the header back at the top of the chunk that carries the code.
function preserveLicenseHeaders(): Plugin {
  const headers: Array<[RegExp, string]> = [
    [/node_modules[\\/]marked[\\/]/, licenseHeader('marked/lib/marked.esm.js')],
  ]
  return {
    name: 'pocketgit-license-headers',
    apply: 'build' as const,
    renderChunk(code, chunk) {
      const header = headers.find(([pattern]) => Object.keys(chunk.modules).some((id) => pattern.test(id)))?.[1]
      return header ? { code: header + '\n' + code, map: null } : null
    },
  }
}

// Built into web/dist, then copied into app/src/main/assets/web by Gradle
// (syncWebAssets). Absolute base: with a relative base, deep links such
// as /owner/repo would request ./assets/... relative to the route and
// the SPA handler would fall back to index.html for the JS bundle, so
// the app never mounts. The server always serves the SPA at the root.
export default defineConfig({
  plugins: [vue(), precompressAssets(), preserveLicenseHeaders()],
  base: '/',
  build: {
    outDir: 'dist',
    emptyOutDir: true,
    rollupOptions: {
      output: {
        // A chunk handed to someone on its own still points at the full notices.
        banner: '/*! PocketGit third-party notices: /licenses */',
        manualChunks: { 'vue-vendor': ['vue', 'vue-router'] },
      },
    },
  },
  server: {
    proxy: {
      '/api': 'http://127.0.0.1:8080',
      '/backup': 'http://127.0.0.1:8080',
      '/licenses.md': 'http://127.0.0.1:8080',
      '/**/*.git': 'http://127.0.0.1:8080',
    },
  },
})
