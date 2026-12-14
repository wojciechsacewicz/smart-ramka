import { describe, expect, it } from 'vitest';
import { denyDeviceRequest, privateResponse, DEVICE_ORIGIN } from '../../worker/device-auth';

const key = 'abcdefghijklmnopqrstuvwxyz0123456789_-ABCDE';
async function config(value = key) {
  const hash = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(value));
  return { DEVICE_KEY_SHA256: Array.from(new Uint8Array(hash), byte => byte.toString(16).padStart(2, '0')).join('') };
}
function request(path: string, cookie?: string, method = 'GET', origin = DEVICE_ORIGIN) {
  return new Request(origin + path, { method, headers: cookie ? { Cookie: cookie } : {} });
}

describe('device authorization', () => {
  it('denies every unauthenticated path and method before application routing', async () => {
    const env = await config();
    for (const path of ['/', '/ramka', '/ramka/', '/ramka/example/news', '/ramka/version.json', '/ramka/assets/app.js', '/ramka/data/nonexistent.json', '/ramka/api/market', '/outside']) {
      for (const method of ['GET', 'HEAD', 'OPTIONS', 'POST']) {
        expect((await denyDeviceRequest(request(path, undefined, method), env))?.status).toBe(401);
      }
    }
  });
  it('fails closed for missing or malformed server configuration', async () => {
    for (const env of [{}, { DEVICE_KEY_SHA256: 'bad' }]) {
      expect((await denyDeviceRequest(request('/ramka/', '__Host-ramka=' + key), env))?.status).toBe(503);
    }
  });
  it('accepts only one valid device cookie, revokes immediately on digest rotation', async () => {
    const env = await config();
    const cookie = '__Host-ramka=' + key;
    expect(await denyDeviceRequest(request('/ramka/', cookie), env)).toBeNull();
    expect(await denyDeviceRequest(request('/ramka/', 'other=a; ' + cookie), env)).toBeNull();
    for (const invalid of [cookie + '; ' + cookie, cookie + '=extra', cookie + '!', '__Host-ramka=' + env.DEVICE_KEY_SHA256, '__Host-ramka=' + 'x'.repeat(43), cookie + '; other=' + 'x'.repeat(4096)]) {
      expect((await denyDeviceRequest(request('/ramka/', invalid), env))?.status).toBe(401);
    }
    expect((await denyDeviceRequest(request('/ramka/', cookie), await config('replacement')))?.status).toBe(401);
  });
  it('binds a separate installation to its own origin', async () => {
    const origin = 'https://frame.example.org';
    const env = { ...await config(), CANONICAL_ORIGIN: origin };
    const cookie = '__Host-ramka=' + key;
    expect(await denyDeviceRequest(request('/ramka/', cookie, 'GET', origin), env)).toBeNull();
    expect((await denyDeviceRequest(request('/ramka/', cookie), env))?.status).toBe(403);
  });
  it('rejects every alternate origin even with a valid cookie', async () => {
    const env = await config();
    for (const origin of ['http://frame.example.com', 'https://frame.example.com:444', 'https://smart-ramka.example.workers.dev', 'https://preview.smart-ramka.workers.dev']) {
      expect((await denyDeviceRequest(request('/ramka/', '__Host-ramka=' + key, 'GET', origin), env))?.status).toBe(403);
    }
  });
  it('overrides public caching on assets, redirects and API responses', () => {
    const response = privateResponse(new Response('private', { headers: { 'Cache-Control': 'public, max-age=120' } }));
    expect(response.headers.get('Cache-Control')).toBe('private, no-store');
    expect(response.headers.get('Cloudflare-CDN-Cache-Control')).toBe('no-store');
    expect(response.headers.get('Referrer-Policy')).toBe('no-referrer');
    expect(response.headers.get('Content-Security-Policy')).toBe("frame-ancestors 'none'; frame-src 'none'; object-src 'none'; base-uri 'none'");
  });
  it('preserves the phone setup nonce policy when adding framing protection', () => {
    const response = privateResponse(new Response('setup', { headers: { 'Content-Security-Policy': "default-src 'none'; script-src 'nonce-test'" } }));
    expect(response.headers.get('Content-Security-Policy')).toBe("default-src 'none'; script-src 'nonce-test'; frame-ancestors 'none'; frame-src 'none'; object-src 'none'; base-uri 'none'");
  });
});
