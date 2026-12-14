import { denyDeviceRequest, privateResponse, type DeviceAuthEnv } from './device-auth';
import { handleCloudRequest } from './cloud';
import { privacyPage } from './privacy';
import { prefersEnglish, originFor, type CloudEnv } from './cloud/core';

interface Env extends DeviceAuthEnv, CloudEnv {
  ASSETS: Fetcher;
}

const jsonHeaders = {
  'Content-Type': 'application/json; charset=utf-8',
  'X-Content-Type-Options': 'nosniff',
  'Referrer-Policy': 'no-referrer',
};

function json(value: unknown, status = 200, extra: Record<string, string> = {}) {
  return new Response(JSON.stringify(value), { status, headers: { ...jsonHeaders, ...extra } });
}

async function serve(request: Request, env: Env): Promise<Response> {
  const url = new URL(request.url);
  if (url.pathname === '/') return Response.redirect(url.origin + '/ramka/', 302);
  if (url.pathname === '/ramka') return Response.redirect(url.origin + '/ramka/', 308);
  if (url.pathname.startsWith('/ramka/api/')) return json({ error: 'Not found' }, 404);
  if (request.method !== 'GET' && request.method !== 'HEAD') return json({ error: 'Method not allowed' }, 405);
  if (!url.pathname.startsWith('/ramka/')) return json({ error: 'Not found' }, 404);
  const asset = await env.ASSETS.fetch(request);
  if (asset.status !== 404) {
    const headers = new Headers(asset.headers);
    headers.set('X-Content-Type-Options', 'nosniff');
    headers.set('Referrer-Policy', 'no-referrer');
    if (url.pathname === '/ramka/version.json') headers.set('Cache-Control', 'no-store');
    return new Response(asset.body, { status: asset.status, statusText: asset.statusText, headers });
  }
  if (/\.[a-zA-Z0-9]+$/.test(url.pathname)) return json({ error: 'Asset not found' }, 404);
  const shell = await env.ASSETS.fetch(new Request(url.origin + '/ramka/index.html'));
  const headers = new Headers(shell.headers);
  headers.set('Cache-Control', 'no-cache');
  headers.set('X-Content-Type-Options', 'nosniff');
  return new Response(shell.body, { status: shell.status, headers });
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    if (url.origin === originFor(env) && (request.method === 'GET' || request.method === 'HEAD')
        && (url.pathname === '/ramka/fonts/intern.woff2' || url.pathname === '/ramka/fonts/OFL.txt')) {
      const asset = await env.ASSETS.fetch(new Request(url.origin + url.pathname, { method: request.method }));
      if (asset.status !== 200) return json({ error: 'Asset not found' }, 404);
      const headers = new Headers(asset.headers);
      headers.set('Cache-Control', 'public, max-age=86400');
      headers.set('Cross-Origin-Resource-Policy', 'same-origin');
      headers.set('X-Content-Type-Options', 'nosniff');
      return new Response(asset.body, { headers });
    }
    if (url.origin === originFor(env) && url.pathname === '/ramka/privacy' && (request.method === 'GET' || request.method === 'HEAD')) {
      return privateResponse(privacyPage(request.method === 'HEAD', prefersEnglish(request)));
    }
    const denied = await denyDeviceRequest(request, env);
    if (url.origin !== originFor(env)) return denied ?? privateResponse(new Response('Access denied', { status: 403 }));
    const cloud = await handleCloudRequest(request, env, { deviceAuthenticated: denied === null });
    if (cloud) return privateResponse(cloud);
    if (denied) return denied;
    return privateResponse(await serve(request, env));
  },
};
