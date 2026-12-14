import { describe, expect, it, vi } from 'vitest';
import worker from '../../worker';
import { DEVICE_ORIGIN } from '../../worker/device-auth';

function environment() {
  return {
    DEVICE_KEY_SHA256: '0'.repeat(64),
    ASSETS: { fetch: vi.fn(() => Promise.resolve(new Response('private asset'))) } as unknown as Fetcher,
  };
}

describe('public privacy disclosure', () => {
  it('serves readable HTML without authentication only on the exact production path', async () => {
    const env = environment();
    const response = await worker.fetch(new Request(`${DEVICE_ORIGIN}/ramka/privacy`), env);
    expect(response.status).toBe(200);
    expect(response.headers.get('Content-Type')).toBe('text/html; charset=utf-8');
    const html = await response.text();
    expect(html).toContain('<html lang="pl">');
    expect(html).toContain('Prywatność Smart Ramki');
    expect(html).not.toMatch(/[\w.+-]+@[\w.-]+\.[a-z]{2,}/i);
    expect(html).toContain('Open-Meteo');
    const english = await worker.fetch(new Request(`${DEVICE_ORIGIN}/ramka/privacy?lang=en`), env);
    expect(await english.text()).toContain('If LAN control is enabled');
    expect(html).not.toMatch(/<script|<img|<iframe|<form|client_secret|client_id/);
    expect(env.ASSETS.fetch).not.toHaveBeenCalled();
  });

  it('allows HEAD without a body and confines style execution to its nonce', async () => {
    for (const method of ['GET', 'HEAD']) {
      const response = await worker.fetch(new Request(`${DEVICE_ORIGIN}/ramka/privacy`, { method }), environment());
      expect(response.status).toBe(200);
      expect(response.headers.get('Cache-Control')).toBe('private, no-store');
      const policy = response.headers.get('Content-Security-Policy')!;
      expect(policy).toContain("default-src 'none'");
      expect(policy).toContain("frame-ancestors 'none'");
      expect(policy).not.toMatch(/unsafe-inline|unsafe-eval/);
      const html = await response.text();
      if (method === 'HEAD') expect(html).toBe('');
      else {
        const nonce = html.match(/<style nonce="([^"]+)"/)![1];
        expect(policy).toContain(`style-src 'nonce-${nonce}'`);
      }
    }
  });

  it('keeps sibling pages, private APIs, assets and every other method private', async () => {
    const env = environment();
    for (const path of ['/ramka/privacy/', '/ramka/privacy.html', '/ramka/privacy/anything', '/ramka/', '/ramka/settings', '/ramka/api/settings', '/ramka/api/settings', '/ramka/assets/app.js']) {
      expect((await worker.fetch(new Request(DEVICE_ORIGIN + path), env)).status).toBe(401);
    }
    for (const method of ['POST', 'PUT', 'DELETE', 'OPTIONS']) {
      expect((await worker.fetch(new Request(`${DEVICE_ORIGIN}/ramka/privacy`, { method }), env)).status).toBe(401);
    }
    expect(env.ASSETS.fetch).not.toHaveBeenCalled();
  });

  it('rejects alternate origins before exposing the disclosure', async () => {
    for (const origin of ['http://frame.example.com', 'https://preview.smart-ramka.workers.dev', 'https://frame.example.com:444']) {
      for (const method of ['GET', 'HEAD']) {
        expect((await worker.fetch(new Request(`${origin}/ramka/privacy`, { method }), environment())).status).toBe(403);
      }
    }
  });
});
