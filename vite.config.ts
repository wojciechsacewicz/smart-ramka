import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import type { Plugin } from 'vite';

function getBuildVersion():string {
  let revision = process.env.GITHUB_SHA ?? 'local';
  if (!process.env.GITHUB_SHA && existsSync('.git/HEAD')) {
    try { revision = execFileSync('git',['rev-parse','HEAD'],{encoding:'utf-8'}).trim(); }
    catch { /* Source hashes also identify builds outside a Git checkout. */ }
  }
  const files = ['index.html', 'package.json', 'pnpm-lock.yaml', 'vite.config.ts'];
  for (const directory of ['src', 'public']) {
    if (!existsSync(directory)) continue;
    for (const entry of readdirSync(directory, { recursive:true, withFileTypes:true })) {
      if (entry.isFile()) files.push(entry.parentPath + '/' + entry.name);
    }
  }
  const hash = createHash('sha256');
  for (const file of files.sort()) hash.update(file).update('\0').update(readFileSync(file));
  return revision.slice(0, 12) + '-' + hash.digest('hex').slice(0, 12);
}
const buildVersion=getBuildVersion();
function versionAsset(): Plugin {
  return {
    name:'smart-ramka-version', apply:'build',
    generateBundle() {
      this.emitFile({type:'asset',fileName:'version.json',source:JSON.stringify({version:buildVersion})});
    }
  };
}

export default defineConfig({
  base: '/ramka/',
  define: { __SMART_RAMKA_BUILD__: JSON.stringify(buildVersion) },
  plugins: [react(), versionAsset()],
  build: {
    outDir: 'dist/ramka',
    emptyOutDir: true,
    sourcemap: false,
    cssCodeSplit: true,
  },
  server: { port: 4173, strictPort: true },
  preview: { port: 4174, strictPort: true },
  test: {
    environment: 'node',
    include: ['tests/unit/**/*.test.ts'],
    coverage: { reporter: ['text', 'html'] },
  },
});
