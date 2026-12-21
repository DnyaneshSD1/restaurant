import { reactRouter } from '@react-router/dev/vite';
import tailwindcss from '@tailwindcss/vite';
import { defineConfig } from 'vite';

export default defineConfig({
  plugins: [tailwindcss(), !process.env.VITEST && reactRouter()],
  resolve: { alias: { '~': new URL('./app', import.meta.url).pathname } },
  server: { proxy: { '/api': { target: process.env.API_ORIGIN ?? 'http://localhost:8080', ws: true } } },
  test: { setupFiles: ['./app/test-setup.ts'], environment: 'jsdom', include: ['app/**/*.test.{ts,tsx}'] },
} as Parameters<typeof defineConfig>[0]);
