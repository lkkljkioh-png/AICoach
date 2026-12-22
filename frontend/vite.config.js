import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

// https://vite.dev/config/
export default defineConfig({
  plugins: [react(), {
    name: 'same-origin-api',
    apply: 'build',
    enforce: 'pre',
    transform(source, id) {
      if (/\/src\/.*\.jsx?$/.test(id.replaceAll('\\', '/'))) {
        return source.replaceAll('http://localhost:8080/api', '/api')
      }
    },
  }],
})
