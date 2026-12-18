import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [
    vue({
      template: {
        compilerOptions: {
          isCustomElement: (tag) => tag === 'math-field',
        },
      },
    }),
  ],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  build: {
    rollupOptions: {
      output: {
        manualChunks(id) {
          if (!id.includes('node_modules')) return undefined
          const norm = id.replace(/\\/g, '/')
          if (
            norm.includes('/node_modules/vue/') ||
            norm.includes('/node_modules/@vue/') ||
            norm.includes('/node_modules/vue-router/') ||
            norm.includes('/node_modules/pinia/') ||
            norm.includes('/node_modules/axios/')
          ) {
            return 'vendor-vue'
          }
          if (
            norm.includes('/node_modules/element-plus/') ||
            norm.includes('/node_modules/@element-plus/')
          ) {
            return 'vendor-element'
          }
          if (
            norm.includes('/node_modules/echarts/') ||
            norm.includes('/node_modules/zrender/')
          ) {
            return 'vendor-echarts'
          }
          if (
            norm.includes('/node_modules/@tiptap/') ||
            norm.includes('/node_modules/prosemirror-')
          ) {
            return 'vendor-tiptap'
          }
          if (
            norm.includes('/node_modules/katex/') ||
            norm.includes('/node_modules/highlight.js/') ||
            norm.includes('/node_modules/dompurify/')
          ) {
            return 'vendor-markdown-kit'
          }
          if (norm.includes('/node_modules/lucide-vue-next/')) {
            return 'vendor-icons'
          }
          return undefined
        },
      },
    },
  },
  server: {
    port: 5173,
    proxy: {
      '/api': {
        target: process.env.VITE_API_PROXY_TARGET || 'http://127.0.0.1:8080',
        changeOrigin: true,
      },
    },
  },
})
