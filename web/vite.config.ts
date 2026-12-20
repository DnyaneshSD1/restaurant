import { reactRouter } from '@react-router/dev/vite';
import tailwindcss from '@tailwindcss/vite';
import { defineConfig } from 'vite';

export default defineConfig({
  plugins: [tailwindcss(), !process.env.VITEST && reactRouter()],
  resolve: { alias: { '~': new URL('./app', import.meta.url).pathname } },
  test: { environment: 'jsdom', include: ['app/**/*.test.{ts,tsx}'] },
} as Parameters<typeof defineConfig>[0]);
