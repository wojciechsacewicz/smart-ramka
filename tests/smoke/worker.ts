import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { createHash, randomBytes } from 'node:crypto';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { z } from 'zod';
import { unstable_dev } from 'wrangler';
import production from '../../wrangler.json' with { type: 'json' };
import { checkPairing } from './pairing.ts';

assert.equal(production.assets.run_worker_first, true);
assert.equal(production.workers_dev, false);
assert.equal(production.preview_urls, false);
const key = randomBytes(32).toString('base64url');
const cookie = '__Host-ramka=' + key;
const scratch = mkdtempSync(join(tmpdir(), 'ramka-'));
const config = join(scratch, 'wrangler.json');
const persistTo = join(scratch, 'state');
const main = resolve('tests/smoke/worker-entry.ts');
try {
  writeFileSync(config, JSON.stringify({
    name: 'ramka-smoke', main, compatibility_date: production.compatibility_date,
    assets: { directory: resolve('dist'), binding: 'ASSETS', run_worker_first: true },
    vars: {
      DEVICE_KEY_SHA256: createHash('sha256').update(key).digest('hex'),
      SETTINGS_ENCRYPTION_KEY: randomBytes(32).toString('base64url'),
    },
    d1_databases: [{
      binding: 'RAMKA_DATA', database_name: 'ramka-smoke',
      database_id: '00000000-0000-0000-0000-000000000001', migrations_dir: resolve('migrations'),
    }],
  }));
  execFileSync(process.execPath, ['node_modules/wrangler/bin/wrangler.js', 'd1', 'migrations', 'apply',
    'RAMKA_DATA', '--local', '--config', config, '--persist-to', persistTo],
    { env: { ...process.env, CI: 'true' }, stdio: 'inherit' });
  const worker = await unstable_dev(main, {
    config, persistTo, logLevel: 'warn', local: true, ip: '127.0.0.1', port: 0, inspectorPort: 0,
    experimental: { disableExperimentalWarning: true },
  });
  try {
    await verify('http://127.0.0.1:' + worker.port);
  } finally {
    await worker.stop();
  }
} finally {
  rmSync(scratch, { recursive: true, force: true });
}

async function verify(base: string) {
  async function check(status: number, path: string, auth = true, method = 'GET') {
    const response = await fetch(base + path, {
      method, redirect: 'manual', headers: auth ? { Cookie: cookie } : {}, signal: AbortSignal.timeout(5000),
    });
    assert.equal(response.status, status, method + ' ' + path + ' auth=' + auth);
    return response;
  }

  const asset = readFileSync('dist/ramka/index.html', 'utf8').match(/src="([^"]+\/index-[^"]+\.js)"/)?.[1];
  assert.ok(asset);
  const pages = ['/ramka/', '/ramka/pair', '/ramka/version.json', asset];
  for (const path of ['/', '/ramka', ...pages, '/ramka/api/market', '/ramka/assets/missing.js', '/outside']) {
    for (const method of ['GET', 'HEAD', 'OPTIONS']) await check(401, path, false, method);
  }
  for (const file of ['intern.woff2', 'OFL.txt']) {
    const path = '/ramka/fonts/' + file;
    const response = await check(200, path, false);
    assert.deepEqual(Buffer.from(await response.arrayBuffer()), readFileSync('public/fonts/' + file));
    await check(200, path, false, 'HEAD');
  }
  await check(401, '/ramka/fonts/other.woff2', false);
  await check(401, '/ramka/fonts/intern.woff2', false, 'POST');
  await check(302, '/');
  await check(308, '/ramka');
  for (const path of pages) await check(200, path);
  for (const path of ['/ramka/assets/not-a-real-file.js', '/outside', '/ramka/api/market']) await check(404, path);
  const setup = await check(200, '/ramka/setup', false);
  assert.match(setup.headers.get('content-security-policy') ?? '', /script-src 'nonce-.*connect-src 'self'/);
  const version = await check(200, '/ramka/version.json');
  z.object({ version: z.string().min(1) }).parse(await version.json());
  assert.match(version.headers.get('cache-control') ?? '', /^private, no-store/);
  assert.match(version.headers.get('content-security-policy') ?? '', /frame-src 'none'/);

  const settings = '/ramka/api/settings';
  await check(401, '/ramka/api/weather', false);
  await check(401, settings, false);
  await check(200, settings);
  await checkPairing(base, cookie);
  const note = { text: 'Pranie do wyjęcia', expiresAt: null };
  const display = {
    sleep: { enabled: true, startMinute: 1320, endMinute: 420, timezone: 'Europe/Warsaw' },
    screensaver: { enabled: true, idleMinutes: 1, background: { kind: 'palette', palette: 'dark' }, winterTheme: 'on', note },
  };
  for (const expected of [200, 409]) {
    const response = await fetch(base + settings, {
      method: 'PATCH', headers: { Cookie: cookie, Origin: 'https://frame.example.com', 'Content-Type': 'application/json' },
      body: JSON.stringify({ expectedRevision: 0, display }),
    });
    assert.equal(response.status, expected);
  }
  for (const query of ['', '?view=display']) {
    const response = await check(200, settings + query);
    assert.match(response.headers.get('cache-control') ?? '', /private, no-store/);
    assert.partialDeepStrictEqual(await response.json(), {
      revision: 1, display: { screensaver: { note: { text: note.text }, winterTheme: 'on' } },
    });
  }
  const unchanged = await check(204, settings + '?view=display&locale=1&since=1');
  assert.match(unchanged.headers.get('cache-control') ?? '', /private, no-store/);
  assert.equal(await unchanged.text(), '');
  console.log('Worker authorization, assets, deep links, private caching, D1 migrations and settings revisions passed');
}
