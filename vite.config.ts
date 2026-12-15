import { fileURLToPath } from 'node:url';
import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';

const repoRoot = fileURLToPath(new URL('.', import.meta.url));

export default defineConfig({
  root: fileURLToPath(new URL('web', import.meta.url)),
  base: '/ramka/',
  plugins: [react()],
  build: {
    outDir: fileURLToPath(new URL('dist/ramka', import.meta.url)),
    emptyOutDir: true,
    sourcemap: false,
    cssCodeSplit: true,
  },
  server: { port: 4173, strictPort: true, fs: { allow: [repoRoot] } },
  preview: { port: 4174, strictPort: true },
  test: {
    root: repoRoot,
    environment: 'node',
    include: ['tests/unit/**/*.test.ts'],
    coverage: { reporter: ['text', 'html'] },
  },
});
