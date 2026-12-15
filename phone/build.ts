import { build } from 'vite';
import { existsSync, mkdirSync, rmSync } from 'node:fs';
import { join, resolve } from 'node:path';

const phoneRoot = resolve(import.meta.dirname);
const outDir = join(phoneRoot, 'dist');

rmSync(outDir, { recursive: true, force: true });
mkdirSync(outDir, { recursive: true });

await build({
  configFile: false,
  root: phoneRoot,
  base: '/',
  publicDir: join(phoneRoot, '..', 'web', 'public'),
  build: {
    outDir,
    emptyOutDir: true,
    sourcemap: false,
    target: 'es2020',
    assetsInlineLimit: 0,
  },
  logLevel: 'info',
});

if (!existsSync(join(outDir, 'index.html'))) {
  throw new Error('phone/build.ts did not produce phone/dist/index.html');
}
