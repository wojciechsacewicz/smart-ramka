import photoLimits from '../../config/photo-limits.json' with { type: 'json' };
/// <reference types="@cloudflare/workers-types" />
import { afterAll, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { getPlatformProxy } from 'wrangler';
import { readFile, mkdtemp, writeFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { randomBytes } from 'node:crypto';
import { weatherSnapshotSchema } from '../../src/features/cloud/schema';
import { handleCloudRequest } from '../../worker/cloud';
import { decrypt, encrypt, type CloudEnv } from '../../worker/cloud/core';
import { z } from 'zod';

const origin = 'https://frame.example.com';
let env: CloudEnv, dispose: (() => Promise<void>), directory: string;
async function request(path: string, options: { method?: string; body?: unknown; cookie?: string; csrf?: string; origin?: string; device?: boolean } = {}) {
  const headers = new Headers();
  if (options.body !== undefined) headers.set('Content-Type', 'application/json');
  if (options.method && options.method !== 'GET') { headers.set('Origin', options.origin ?? origin); headers.set('Content-Type', 'application/json'); }
  if (options.cookie) headers.set('Cookie', options.cookie);
  if (options.csrf) headers.set('X-Ramka-CSRF', options.csrf);
  const result = await handleCloudRequest(new Request(origin + path, { method: options.method, headers, body: options.body === undefined ? undefined : JSON.stringify(options.body) }), env, { deviceAuthenticated: options.device ?? false });
  if (!result) throw new Error('Unexpected non-cloud route');
  return result;
}
async function ticket() {
  const response = await request('/ramka/api/settings/pairings', { method: 'POST', device: true });
  expect(response.status).toBe(201);
  const body = z.object({ id: z.string(), setupUrl: z.string() }).parse(await response.json());
  const secret = new URL(body.setupUrl).hash.split('.')[1];
  return { id: body.id, secret };
}
async function claim(pairing: Awaited<ReturnType<typeof ticket>>) {
  const response = await request('/ramka/api/pair/claim', { method: 'POST', body: pairing });
  const body = z.object({ csrfToken: z.string(), comparisonCode: z.string(), expiresAt: z.string() }).parse(await response.json());
  return { ...body, cookie: response.headers.get('Set-Cookie')?.split(';')[0] ?? '' };
}
beforeAll(async () => {
  directory = await mkdtemp(join(tmpdir(), 'ramka-d1-tests-'));
  const configPath = join(directory, 'wrangler.json');
  await writeFile(configPath, JSON.stringify({ name: 'ramka-cloud-tests', compatibility_date: '2026-10-13', d1_databases: [{ binding: 'RAMKA_DATA', database_name: 'test-cloud', database_id: '00000000-0000-0000-0000-000000000001' }] }));
  const proxy = await getPlatformProxy<{ RAMKA_DATA: D1Database }>({ configPath, persist: false });
  dispose = proxy.dispose;
  env = { RAMKA_DATA: proxy.env.RAMKA_DATA, SETTINGS_ENCRYPTION_KEY: Buffer.alloc(32, 7).toString('base64url') };
  await env.RAMKA_DATA?.exec((await readFile(new URL('../../migrations/0001_frame.sql', import.meta.url), 'utf8')).replace(/\n/g, ' '));
}, 30_000);
beforeEach(async () => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  const db = env.RAMKA_DATA;
  if (!db) throw new Error('D1 initialization failed');
  await db.batch(['ramka_assets', 'ramka_sessions', 'ramka_pairings', 'ramka_snapshots', 'ramka_settings', 'ramka_rate_limits'].map((table) => db.prepare(`DELETE FROM ${table}`)));
});
afterAll(async () => { await dispose?.(); if (directory) await rm(directory, { recursive: true, force: true }); });

it('serves a week to the frame and keeps the original 24-hour response on the same cached forecast', async () => {
  const start = Date.parse('2026-12-13T00:00:00Z') / 1000;
  const time = Array.from({ length: 168 }, (_, i) => start + i * 3600);
  const fetcher = vi.fn(async () => Response.json({
    current: { time: start, temperature_2m: 2, apparent_temperature: 1, weather_code: 3, wind_speed_10m: 8, is_day: 0 },
    hourly: { time, temperature_2m: time.map(() => 2), precipitation_probability: time.map(() => 0),
      weather_code: time.map(() => 3), is_day: time.map((_, i) => i % 24 >= 7 && i % 24 < 15 ? 1 : 0) },
    daily: { time: [start], temperature_2m_max: [4], temperature_2m_min: [0], weather_code: [3],
      sunrise: [null], sunset: [null], precipitation_probability_max: [0] },
  }));
  vi.stubGlobal('fetch', fetcher);
  const device = { device: true };
  const full = weatherSnapshotSchema.parse(await (await request('/ramka/api/weather?range=week', device)).json());
  const compact = weatherSnapshotSchema.parse(await (await request('/ramka/api/weather', device)).json());
  expect(full.data?.hourly).toHaveLength(168);
  expect(full.data?.hourly[55].isDay).toBe(true);
  expect(compact.data?.hourly).toHaveLength(24);
  expect(fetcher).toHaveBeenCalledTimes(1);
});

it('sends only changed display revisions to the frame, including the first default and a note update', async () => {
  const path = '/ramka/api/settings?view=display';
  const frame = { device: true };
  const initial = await (await request(path, frame)).json() as { revision: number; display: { screensaver: object } };
  expect(Object.keys(initial).sort()).toEqual(['display', 'revision']);
  expect(initial.revision).toBe(0);
  expect((await request(path + '&since=0')).status).toBe(401);
  expect((await request(path + '&since=0', frame)).status).toBe(204);
  const note = { text: 'Zakupy', expiresAt: null };
  const display = { ...initial.display, screensaver: { ...initial.display.screensaver, note } };
  expect((await request('/ramka/api/settings', { ...frame, method: 'PATCH', body: { expectedRevision: 0, display } })).status).toBe(200);
  expect(await (await request(path + '&since=0', frame)).json()).toEqual({ revision: 1, display });
  const unchanged = await request(path + '&since=1', frame);
  expect(unchanged.status).toBe(204);
  expect(await unchanged.text()).toBe('');
  expect((await request(path + '&since=99', frame)).status).toBe(200);
});

describe('actual local D1 phone authorization', () => {
  it('atomically consumes a ticket under concurrent claims', async () => {
    const pairing = await ticket();
    const responses = await Promise.all(Array.from({ length: 8 }, () => request('/ramka/api/pair/claim', { method: 'POST', body: pairing })));
    expect(responses.map((response) => response.status).sort()).toEqual([200, 409, 409, 409, 409, 409, 409, 409]);
    const rows = await env.RAMKA_DATA?.prepare('SELECT COUNT(*) AS n FROM ramka_sessions').first('n');
    expect(rows).toBe(1);
    const cookie = responses.find((response) => response.status === 200)?.headers.get('Set-Cookie');
    expect(cookie).toMatch(/^__Host-ramka-settings=/);
    expect(cookie).toContain('Secure; SameSite=Strict');
    expect(cookie).toContain('HttpOnly');
  });
  it('requires frame approval then allows only settings, requires CSRF and revokes on Done', async () => {
    const pairing = await ticket(), phone = await claim(pairing);
    expect((await request('/ramka/api/settings', phone)).status).toBe(403);
    expect((await request(`/ramka/api/settings/pairings/${pairing.id}/approve`, { method: 'POST', ...phone })).status).toBe(401);
    const frameState = await request(`/ramka/api/settings/pairings/${pairing.id}`, { device: true });
    expect(await frameState.json()).toMatchObject({ comparisonCode: phone.comparisonCode, status: 'claimed' });
    expect((await request(`/ramka/api/settings/pairings/${pairing.id}/approve`, { method: 'POST', device: true })).status).toBe(200);
    expect((await request('/ramka/api/settings', phone)).status).toBe(200);
    expect((await request('/ramka/api/weather', phone)).status).toBe(401);
    const body = { expectedRevision: 0, weatherLocation: { label: 'Warsaw', latitude: 54.5, longitude: 18.5, timezone: 'Europe/Warsaw' } };
    expect((await request('/ramka/api/settings', { method: 'PATCH', body, ...phone })).status).toBe(403);
    expect((await request('/ramka/api/settings', { method: 'PATCH', body, ...phone, csrf: phone.csrfToken, origin: 'https://evil.test' })).status).toBe(403);
    expect((await request('/ramka/api/settings', { method: 'PATCH', body, ...phone, csrf: phone.csrfToken })).status).toBe(200);
    expect((await request('/ramka/api/pair/done', { method: 'POST', ...phone, csrf: phone.csrfToken })).status).toBe(200);
    expect((await request('/ramka/api/settings', phone)).status).toBe(401);
    expect(await (await request(`/ramka/api/settings/pairings/${pairing.id}`, { device: true })).json()).toMatchObject({ status: 'revoked' });
  });
  it('uses the approved phone session deadline instead of the QR ticket deadline', async () => {
    const pairing = await ticket(), phone = await claim(pairing);
    expect((await request(`/ramka/api/settings/pairings/${pairing.id}/approve`, { method: 'POST', device: true })).status).toBe(200);
    await env.RAMKA_DATA?.prepare('UPDATE ramka_pairings SET expires_at=? WHERE id=?').bind(Date.now() - 1, pairing.id).run();
    expect(await (await request(`/ramka/api/settings/pairings/${pairing.id}`, { device: true })).json()).toMatchObject({ status: 'approved', expiresAt: phone.expiresAt });
    expect((await request('/ramka/api/settings', phone)).status).toBe(200);
    await env.RAMKA_DATA?.prepare('UPDATE ramka_sessions SET expires_at=? WHERE pairing_id=?').bind(Date.now() - 1, pairing.id).run();
    expect(await (await request(`/ramka/api/settings/pairings/${pairing.id}`, { device: true })).json()).toMatchObject({ status: 'expired' });
    expect((await request('/ramka/api/settings', phone)).status).toBe(401);
  });
  it('rejects expired claims, approvals, sessions and replays', async () => {
    const pairing = await ticket();
    await env.RAMKA_DATA?.prepare('UPDATE ramka_pairings SET expires_at=?').bind(Date.now() - 1).run();
    expect((await request('/ramka/api/pair/claim', { method: 'POST', body: pairing })).status).toBe(409);
    await env.RAMKA_DATA?.prepare('UPDATE ramka_pairings SET expires_at=?').bind(Date.now() + 60_000).run();
    const phone = await claim(pairing);
    expect((await request('/ramka/api/pair/claim', { method: 'POST', body: pairing })).status).toBe(409);
    await env.RAMKA_DATA?.prepare('UPDATE ramka_pairings SET expires_at=?').bind(Date.now() - 1).run();
    expect((await request(`/ramka/api/settings/pairings/${pairing.id}/approve`, { method: 'POST', device: true })).status).toBe(409);
    await env.RAMKA_DATA?.prepare('UPDATE ramka_sessions SET expires_at=?').bind(Date.now() - 1).run();
    expect((await request('/ramka/api/pair/session', phone)).status).toBe(401);
  });
  it('invalidates prior QR tickets and rate-limits public claim attempts', async () => {
    const previous = await ticket(), current = await ticket();
    expect((await request('/ramka/api/pair/claim', { method: 'POST', body: previous })).status).toBe(409);
    for (let attempt = 0; attempt < 19; attempt++) await request('/ramka/api/pair/claim', { method: 'POST', body: { ...current, secret: 'A'.repeat(43) } });
    expect((await request('/ramka/api/pair/claim', { method: 'POST', body: current })).status).toBe(429);
  });
  it('fails closed without encryption and keeps the public shell selfcontained', async () => {
    const response = await handleCloudRequest(new Request(origin + '/ramka/api/settings/pairings', { method: 'POST', headers: { Origin: origin, 'Content-Type': 'application/json' } }), { RAMKA_DATA: env.RAMKA_DATA }, { deviceAuthenticated: true });
    expect(response?.status).toBe(503);
    const shell = await handleCloudRequest(new Request(origin + '/ramka/setup'), {}, { deviceAuthenticated: false });
    const text = await shell?.text();
    expect(shell?.status).toBe(200);
    expect(shell?.headers.get('Content-Security-Policy')).toContain("frame-ancestors 'none'");
    expect(text).not.toMatch(/<script[^>]+src=|<link[^>]+href=/);
    expect(text).not.toContain('private-a123');
    expect(await handleCloudRequest(new Request(origin + '/ramka/alex'), env, { deviceAuthenticated: false })).toBeNull();
    const nonJson = await handleCloudRequest(new Request(origin + '/ramka/api/settings/pairings', { method: 'POST', headers: { Origin: origin, 'Content-Type': 'text/plain' } }), env, { deviceAuthenticated: true });
    expect(nonJson?.status).toBe(415);
  });
});
describe('encrypted persistence', () => {
  it('round-trips a maximum-size JPEG payload without losing bytes', async () => {
    const jpeg = randomBytes(1024 * 1024);
    jpeg.set([255, 216, 255, 192, 0, 11, 8, 3, 32, 5, 0, 1, 1, 17, 0]);
    jpeg.set([255, 217], jpeg.length - 2);
    const payload = { data: jpeg.toString('base64') };
    const cipher = await encrypt(env, 'asset:large-photo', payload);
    expect(cipher.length).toBeLessThan(2_000_000); // Cloudflare D1 maximum string/row size.
    const restored = await decrypt(env, 'asset:large-photo', cipher, z.object({ data: z.string().max(1398104) }));
    expect(Buffer.from(restored.data, 'base64').equals(jpeg)).toBe(true);
    await env.RAMKA_DATA?.prepare('INSERT INTO ramka_assets(id,cipher,created_at) VALUES(?,?,?)').bind('large-photo', cipher, Date.now()).run();
    const persisted = await env.RAMKA_DATA?.prepare('SELECT cipher FROM ramka_assets WHERE id=?').bind('large-photo').first<string>('cipher');
    expect(persisted).toBe(cipher);
  });
  it('encrypts with random IV and binds ciphertext to its record', async () => {
    const schema = z.object({ secret: z.string() });
    const first = await encrypt(env, 'source:first', { secret: 'private credential' });
    const second = await encrypt(env, 'source:first', { secret: 'private credential' });
    expect(first).not.toBe(second);
    expect(first).not.toContain('private credential');
    expect(await decrypt(env, 'source:first', first, schema)).toEqual({ secret: 'private credential' });
    await expect(decrypt(env, 'source:other', first, schema)).rejects.toThrow('storage_invalid');
    await expect(decrypt({ ...env, SETTINGS_ENCRYPTION_KEY: 'QQ' }, 'source:first', first, schema)).rejects.toThrow('storage_invalid');
  });
});

describe('settings revisions and device access', () => {
  it('preserves defaults and rejects conflicting revisions without overwriting', async () => {
    const initial = await request('/ramka/api/settings', {device:true});
    expect(await initial.json()).toMatchObject({schemaVersion:2,revision:0,display:{sleep:{enabled:true,startMinute:1320,endMinute:420}},nativeDisplay:{appliedRevision:null}});
    const body = {expectedRevision:0,weatherLocation:{label:'Warsaw',latitude:52.2297,longitude:21.0122,timezone:'Europe/Warsaw'}};
    const writes = await Promise.all([request('/ramka/api/settings',{device:true,method:'PATCH',body}),request('/ramka/api/settings',{device:true,method:'PATCH',body})]);
    expect(writes.map(response=>response.status).sort()).toEqual([200,409]);
    const ack = {revision:1,status:'applied',errorCode:null};
    expect((await request('/ramka/api/settings/display-applied',{device:true,method:'POST',body:ack})).status).toBe(200);
    expect(await (await request('/ramka/api/settings',{device:true})).json()).toMatchObject({revision:1,nativeDisplay:{appliedRevision:1}});
    expect((await request('/ramka/api/settings/display-applied',{device:true,method:'POST',body:{...ack,revision:0}})).status).toBe(409);
  });
  it('reserves native ack and background for the frame', async () => {
    const pairing = await ticket(), phone = await claim(pairing);
    await request(`/ramka/api/settings/pairings/${pairing.id}/approve`,{device:true,method:'POST'});
    expect((await request('/ramka/api/settings/display-applied',{...phone,csrf:phone.csrfToken,method:'POST',body:{revision:0,status:'applied',errorCode:null}})).status).toBe(401);
    expect((await request('/ramka/api/background/00000000-0000-0000-0000-000000000000',phone)).status).toBe(401);
  });
  it('replaces more than four custom images while keeping only the selected encrypted asset', async () => {
    const jpeg = Uint8Array.from([255,216,255,192,0,11,8,3,32,5,0,1,1,17,0,255,217]); let previous: string|null = null;
    for (let revision = 0; revision < 6; revision++) {
      const upload = await handleCloudRequest(new Request(origin+'/ramka/api/settings/background',{method:'POST',headers:{Origin:origin,'Content-Type':'image/jpeg'},body:jpeg}),env,{deviceAuthenticated:true});
      expect(upload?.status).toBe(201); const {assetId} = await upload!.json() as {assetId:string};
      const current = await (await request('/ramka/api/settings',{device:true})).json() as {display:{screensaver:{background:unknown}}};
      current.display.screensaver.background={kind:'image',assetId};
      expect((await request('/ramka/api/settings',{method:'PATCH',device:true,body:{expectedRevision:revision,display:current.display}})).status).toBe(200);
      expect((await request('/ramka/api/background/'+assetId,{device:true})).status).toBe(200);
      if(previous) expect((await request('/ramka/api/background/'+previous,{device:true})).status).toBe(404);
      expect(await env.RAMKA_DATA?.prepare('SELECT COUNT(*) AS n FROM ramka_assets').first('n')).toBe(1); previous=assetId;
    }
  });

});


async function uploadPhoto() {
  const jpeg = Uint8Array.from([255,216,255,192,0,11,8,3,32,5,0,1,1,17,0,255,217]);
  const response = await handleCloudRequest(new Request(origin + '/ramka/api/settings/background', { method: 'POST', headers: { Origin: origin, 'Content-Type': 'image/jpeg' }, body: jpeg }), env, { deviceAuthenticated: true });
  return { response, data: z.object({ assetId: z.string().uuid() }).safeParse(await response?.json()) };
}
// Seed otherwise unused, encrypted-row-shaped records so quota tests remain fast at large limits.
async function seedStagedAssets(count: number) {
  const db = env.RAMKA_DATA; if (!db) throw new Error('D1 unavailable');
  const statements = Array.from({ length: count }, () => db.prepare('INSERT INTO ramka_assets(id,cipher,created_at) VALUES(?,?,?)').bind(crypto.randomUUID(), 'staged-quota-fixture', Date.now()));
  for (let index = 0; index < statements.length; index += 50) await db.batch(statements.slice(index, index + 50));
}

async function savePhotos(ids: string[], revision: number) {
  const current = z.object({ display: z.object({ sleep: z.unknown(), screensaver: z.object({ enabled: z.boolean(), idleMinutes: z.number(), background: z.unknown() }) }) }).parse(await (await request('/ramka/api/settings', { device: true })).json());
  return request('/ramka/api/settings', { method: 'PATCH', device: true, body: { expectedRevision: revision, display: { ...current.display, screensaver: { ...current.display.screensaver, background: { kind: 'slideshow', assetIds: ids, intervalSeconds: 15, fit: 'contain' } } } } });
}

describe('private slideshow assets on real D1', () => {
  it('allows an approved phone preview without exposing the device route or anonymous access', async () => {
    const uploaded = await uploadPhoto(); expect(uploaded.response?.status).toBe(201);
    if (!uploaded.data.success) throw new Error('Upload failed');
    const id = uploaded.data.data.assetId;
    const pairing = await ticket(), phone = await claim(pairing);
    await request(`/ramka/api/settings/pairings/${pairing.id}/approve`, { method: 'POST', device: true });
    expect((await request('/ramka/api/settings/background/' + id)).status).toBe(401);
    const preview = await request('/ramka/api/settings/background/' + id, phone);
    expect(preview.status).toBe(200); expect(preview.headers.get('Cache-Control')).toBe('private, no-store');
    expect((await request('/ramka/api/background/' + id, phone)).status).toBe(401);
    expect((await request('/ramka/api/background/' + id, { device: true })).status).toBe(404);
    expect((await request('/ramka/api/settings/background/' + id, { method: 'DELETE', ...phone })).status).toBe(403);
    expect((await savePhotos([id], 0)).status).toBe(200);
    expect((await request('/ramka/api/settings/background/' + id, { method: 'DELETE', ...phone, csrf: phone.csrfToken })).status).toBe(200);
    expect((await request('/ramka/api/background/' + id, { device: true })).status).toBe(200);
    await request('/ramka/api/pair/done', { method: 'POST', ...phone, csrf: phone.csrfToken });
    expect((await request('/ramka/api/settings/background/' + id, phone)).status).toBe(401);
    const cipher = await env.RAMKA_DATA?.prepare('SELECT cipher FROM ramka_assets WHERE id=?').bind(id).first<string>('cipher');
    expect(cipher).toBeTruthy(); expect(cipher).not.toContain('/9j/');
  });
  it('preserves active images while atomically bounding a large staged gallery', async () => {
    const active: string[] = [];
    for (let index = 0; index < 24; index++) { const photo = await uploadPhoto(); if (!photo.data.success) throw new Error('Upload failed'); active.push(photo.data.data.assetId); }
    expect((await savePhotos(active, 0)).status).toBe(200);
    await env.RAMKA_DATA?.prepare('UPDATE ramka_assets SET created_at=0').run();
    await seedStagedAssets(photoLimits.maxStagedAssets - 24);
    const staged = await Promise.all(Array.from({ length: 27 }, uploadPhoto));
    expect(staged.filter(photo => photo.response?.status === 201)).toHaveLength(24);
    expect(staged.filter(photo => photo.response?.status === 422)).toHaveLength(3);
    expect(await env.RAMKA_DATA?.prepare('SELECT COUNT(*) AS n FROM ramka_assets').first('n')).toBe(active.length + photoLimits.maxStagedAssets);
    for (const id of active) expect((await request('/ramka/api/background/' + id, { device: true })).status).toBe(200);
    const next = staged.flatMap(photo => photo.data.success ? [photo.data.data.assetId] : []);
    expect((await request('/ramka/api/settings/background/' + next[0], { method: 'DELETE', device: true })).status).toBe(200);
    const replacement = await uploadPhoto(); if (!replacement.data.success) throw new Error('Replacement failed'); next[0] = replacement.data.data.assetId;
    await env.RAMKA_DATA?.prepare('UPDATE ramka_assets SET created_at=0 WHERE created_at>0').run();
    expect((await savePhotos(next, 1)).status).toBe(200);
    expect(await env.RAMKA_DATA?.prepare('SELECT COUNT(*) AS n FROM ramka_assets').first('n')).toBe(next.length);
    for (const id of next) expect((await request('/ramka/api/background/' + id, { device: true })).status).toBe(200);
  }, 45_000);
  it('keeps the winning CAS slideshow under concurrent replacements and rejects missing assets atomically', async () => {
    const ids: string[] = [];
    for (let index = 0; index < 3; index++) { const photo = await uploadPhoto(); if (!photo.data.success) throw new Error('Upload failed'); ids.push(photo.data.data.assetId); }
    expect((await savePhotos([ids[0]], 0)).status).toBe(200);
    const results = await Promise.all([savePhotos([ids[1]], 1), savePhotos([ids[2]], 1)]);
    expect(results.map(result => result.status).sort()).toEqual([200, 409]);
    const winner = results[0].status === 200 ? ids[1] : ids[2];
    expect((await request('/ramka/api/background/' + winner, { device: true })).status).toBe(200);
    expect((await savePhotos([crypto.randomUUID()], 2)).status).toBe(422);
    expect((await request('/ramka/api/background/' + winner, { device: true })).status).toBe(200);
  });
});

describe('editable slideshow retention on real D1', () => {
  async function asset() { const uploaded = await uploadPhoto(); if (!uploaded.data.success) throw new Error('Upload failed'); return uploaded.data.data.assetId; }
  async function saveEditor(sourceAssetIds: string[], rendered: string[], revision: number, palette = false) {
    const { defaultDisplayPreferences } = await import('../../src/features/cloud/schema');
    return request('/ramka/api/settings', { method: 'PATCH', device: true, body: {
      expectedRevision: revision, slideshowEditor: { sourceAssetIds, slides: rendered.map((assetId, index) => ({ sources: [index % sourceAssetIds.length], assetId, fit: 'contain', background: 'blur' })) },
      display: { ...defaultDisplayPreferences, screensaver: { enabled: true, idleMinutes: 1, background: palette ? { kind: 'palette', palette: 'dark' } : { kind: 'slideshow', assetIds: rendered, intervalSeconds: 7, fit: 'contain', transition: { kind: 'slide', durationMs: 1200 } } } },
    } });
  }
  it('retains source and compiled photos through palette and omitted patches while keeping sources off the device route', async () => {
    const source = await asset(), render = await asset();
    expect((await saveEditor([source], [render], 0)).status).toBe(200);
    expect((await request('/ramka/api/background/' + source, { device: true })).status).toBe(404);
    expect((await request('/ramka/api/background/' + render, { device: true })).status).toBe(200);
    expect(await (await request('/ramka/api/settings', { device: true })).json()).not.toHaveProperty('slideshowEditor');
    const pairing = await ticket(), phone = await claim(pairing);
    await request(`/ramka/api/settings/pairings/${pairing.id}/approve`, { method: 'POST', device: true });
    expect(await (await request('/ramka/api/settings', phone)).json()).toMatchObject({ slideshowEditor: { sourceAssetIds: [source], slides: [{ assetId: render }] } });
    expect((await request('/ramka/api/settings/background/' + source, { method: 'DELETE', device: true })).status).toBe(200);
    expect((await request('/ramka/api/settings/background/' + source, phone)).status).toBe(200);
    expect((await saveEditor([source], [render], 1, true)).status).toBe(200);
    expect((await request('/ramka/api/background/' + render, { device: true })).status).toBe(404);
    expect((await request('/ramka/api/settings', { method: 'PATCH', device: true, body: { expectedRevision: 2 } })).status).toBe(200);
    await env.RAMKA_DATA?.prepare('UPDATE ramka_assets SET created_at=0').run();
    await asset();
    expect((await request('/ramka/api/settings/background/' + source, phone)).status).toBe(200);
    expect((await request('/ramka/api/settings/background/' + render, phone)).status).toBe(200);
    expect((await request('/ramka/api/settings', { method: 'PATCH', device: true, body: { expectedRevision: 3, slideshowEditor: null } })).status).toBe(200);
    expect((await request('/ramka/api/settings/background/' + source, phone)).status).toBe(404);
    expect((await request('/ramka/api/settings/background/' + render, phone)).status).toBe(404);
  });
  it('validates the whole retained union and commits editor order in the same CAS', async () => {
    const source = await asset(), render = await asset(), alternative = await asset();
    expect((await saveEditor([source], [render], 0)).status).toBe(200);
    expect((await saveEditor([crypto.randomUUID()], [render], 1)).status).toBe(422);
    const results = await Promise.all([saveEditor([source], [render], 1), saveEditor([source], [alternative], 1)]);
    expect(results.map(response => response.status).sort()).toEqual([200, 409]);
    const stored = await env.RAMKA_DATA?.prepare("SELECT preferences_json FROM ramka_settings WHERE id='frame'").first<string>('preferences_json');
    const saved = JSON.parse(stored!); expect(saved.display.screensaver.background.assetIds).toEqual(saved.slideshowEditor.slides.map((slide: { assetId: string }) => slide.assetId));
    const response = await request('/ramka/api/settings', { method: 'PATCH', device: true, body: { expectedRevision: 2, slideshowEditor: { ...saved.slideshowEditor, slides: [{ ...saved.slideshowEditor.slides[0], assetId: source }] } } });
    expect(response.status).toBe(422);
    expect((await request('/ramka/api/background/' + saved.slideshowEditor.slides[0].assetId, { device: true })).status).toBe(200);
  });
  it('bounds editing staging without expiring active photographs', async () => {
    const sources: string[] = [], renders: string[] = [];
    for (let index = 0; index < 24; index++) { sources.push(await asset()); renders.push(await asset()); }
    expect((await saveEditor(sources, renders, 0)).status).toBe(200);
    await env.RAMKA_DATA?.prepare('UPDATE ramka_assets SET created_at=0').run();
    await seedStagedAssets(photoLimits.maxStagedAssets - 3);
    const staged = await Promise.all(Array.from({ length: 6 }, uploadPhoto));
    expect(staged.filter(photo => photo.response?.status === 201)).toHaveLength(3);
    expect(staged.filter(photo => photo.response?.status === 422)).toHaveLength(3);
    expect(await env.RAMKA_DATA?.prepare('SELECT COUNT(*) AS n FROM ramka_assets').first('n')).toBe(48 + photoLimits.maxStagedAssets);
    const draft = staged.find(photo => photo.data.success); if (!draft?.data.success) throw new Error('Missing draft');
    await env.RAMKA_DATA?.prepare('UPDATE ramka_assets SET created_at=? WHERE id=?').bind(Date.now() - 20 * 60_000, draft.data.data.assetId).run();
    expect((await uploadPhoto()).response?.status).toBe(422);
    await env.RAMKA_DATA?.prepare('UPDATE ramka_assets SET created_at=0 WHERE id=?').bind(draft.data.data.assetId).run();
    expect((await uploadPhoto()).response?.status).toBe(201);
    for (const id of renders) expect((await request('/ramka/api/background/' + id, { device: true })).status).toBe(200);
  }, 45_000);
  it('commits 200 photo sources and slides in one D1 CAS without overloading SQL bindings', async () => {
    const db = env.RAMKA_DATA; if (!db) throw new Error('D1 unavailable');
    const ids: string[] = [];
    const statements = Array.from({ length: photoLimits.maxRetainedAssets }, () => {
      const id = crypto.randomUUID(); ids.push(id);
      return db.prepare('INSERT INTO ramka_assets(id,cipher,created_at) VALUES(?,?,?)').bind(id, 'encrypted-row-fixture', Date.now());
    });
    for (let index = 0; index < statements.length; index += 50) await db.batch(statements.slice(index, index + 50));
    const sources = ids.slice(0, photoLimits.maxSourcePhotos), renders = ids.slice(photoLimits.maxSourcePhotos);
    expect((await saveEditor(sources, renders, 0)).status).toBe(200);
    const stored = await db.prepare("SELECT preferences_json FROM ramka_settings WHERE id='frame'").first<string>('preferences_json');
    const settings = JSON.parse(stored!);
    expect(settings.slideshowEditor.sourceAssetIds).toHaveLength(photoLimits.maxSourcePhotos);
    expect(settings.slideshowEditor.slides).toHaveLength(photoLimits.maxSlides);
    expect((await saveEditor(sources, renders.slice().reverse(), 1)).status).toBe(200);
    expect((await saveEditor([...sources, crypto.randomUUID()], renders, 2)).status).toBe(422);
  }, 45_000);

});

it('keeps stored private fields out of responses and retains pinned notes across regional setup and display-only edits', async () => {
  const path = '/ramka/api/settings';
  const frame = { device: true };
  const get = async (suffix = '') => (await request(path + suffix, frame)).json() as Promise<Record<string, any>>;
  const patch = async (body: unknown) => request(path, { ...frame, method: 'PATCH', body });
  const first = await get();
  expect(first.profilePreferences).toBeUndefined();
  expect(await get('?view=display&locale=1')).toMatchObject({ needsSetup: true });
  const profiles = { example: { private: true } };
  const note = { text: 'Do not replace', expiresAt: null };
  const display = first.display;
  display.screensaver.note = note;
  expect((await patch({ expectedRevision: 0, display })).status).toBe(200);
  const db = env.RAMKA_DATA!;
  await db.prepare("UPDATE ramka_settings SET preferences_json=json_set(preferences_json,'$.profilePreferences',json(?)) WHERE id='frame'").bind(JSON.stringify(profiles)).run();
  expect((await get()).profilePreferences).toBeUndefined();
  expect((await get()).household).toBeUndefined();
  const weatherLocation = { label: 'New York', timezone: 'America/New_York', latitude: 40.71, longitude: -74 };
  const household = { language: 'en', shortcuts: ['Lunch', 'Laundry', 'Dishes', 'See you soon'] };
  expect((await patch({ expectedRevision: 1, household, weatherLocation, members: ['Alex'] })).status).toBe(200);
  const local = await get('?view=display&locale=1&since=1');
  expect(local).toMatchObject({ household, weatherLocation, display: { sleep: { timezone: weatherLocation.timezone }, screensaver: { note } } });
  expect(local.profilePreferences).toBeUndefined();
  expect(local.members).toBeUndefined();
  expect(local.needsSetup).toBeUndefined();
  expect((await request(path + '?view=display&locale=1&since=2', frame)).status).toBe(204);
  expect((await patch({ expectedRevision: 2, display })).status).toBe(200);
  expect(await get()).toMatchObject({ household, members: ['Alex'], display: { sleep: { timezone: weatherLocation.timezone } } });
  expect((await patch({ expectedRevision: 3, household: { language: 'en', shortcuts: [''] } })).status).toBe(422);
  expect((await get()).revision).toBe(3);
  const stored = await db.prepare("SELECT preferences_json FROM ramka_settings WHERE id='frame'").first<string>('preferences_json');
  expect(JSON.parse(stored!).profilePreferences).toEqual(profiles);
});
