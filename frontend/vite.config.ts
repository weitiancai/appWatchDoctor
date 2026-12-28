import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

// base './' so the built SPA can be served both at "/" (port 18081) and "/watchdoctor/" (port 80)
export default defineConfig({
  plugins: [react()],
  base: './',
  build: {
    outDir: 'dist',
    assetsDir: 'assets',
    chunkSizeWarningLimit: 1200
  },
  server: {
    port: 5173,
    proxy: {
      '/api': 'http://127.0.0.1:18080'
    }
  }
})
