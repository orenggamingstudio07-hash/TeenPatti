import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'

// https://vite.dev/config/
export default defineConfig({
  plugins: [react(), tailwindcss()],
  server: {
    port: 5174,
    proxy: {
      '/api/v1/admin/tournaments': {
        target: 'http://localhost:4100',
        changeOrigin: true,
      },
      '/api/tournaments': {
        target: 'http://localhost:4100',
        changeOrigin: true,
      },
      '/api': {
        target: 'http://localhost:4200',
        changeOrigin: true,
      },
    },
  },
})
