export interface DeviceAuthEnv {
  CANONICAL_ORIGIN?: string;
  DEVICE_KEY_SHA256?: string;
}

export const DEVICE_ORIGIN = 'https://frame.example.com';
const COOKIE = '__Host-ramka';

export function privateResponse(response: Response): Response {
  const headers = new Headers(response.headers);
  headers.set('Cache-Control', 'private, no-store');
  headers.set('CDN-Cache-Control', 'no-store');
  headers.set('Cloudflare-CDN-Cache-Control', 'no-store');
  headers.set('Referrer-Policy', 'no-referrer');
  headers.set('X-Content-Type-Options', 'nosniff');
  headers.set('Cross-Origin-Resource-Policy', 'same-origin');
  const directives = (headers.get('Content-Security-Policy') ?? '').split(';')
    .map(part => part.trim()).filter(part => part && !/^(?:frame-ancestors|frame-src|object-src|base-uri)(?:\s|$)/i.test(part));
  headers.set('Content-Security-Policy', [...directives, "frame-ancestors 'none'", "frame-src 'none'", "object-src 'none'", "base-uri 'none'"].join('; '));
  return new Response(response.body, { status: response.status, statusText: response.statusText, headers });
}

export async function denyDeviceRequest(request: Request, env: DeviceAuthEnv): Promise<Response | null> {
  const deny = (status: number) => privateResponse(new Response('Access denied', { status }));
  if (new URL(request.url).origin !== (env.CANONICAL_ORIGIN ?? DEVICE_ORIGIN)) return deny(403);
  if (!env.DEVICE_KEY_SHA256 || !/^[a-f0-9]{64}$/.test(env.DEVICE_KEY_SHA256)) return deny(503);
  const raw = request.headers.get('Cookie') ?? '';
  if (raw.length > 4096) return deny(401);
  const matches = raw.split(';').map(part => part.trim()).filter(part => part.split('=')[0] === COOKIE);
  if (matches.length !== 1) return deny(401);
  const key = matches[0].slice(COOKIE.length + 1);
  if (!/^[A-Za-z0-9_-]{43}$/.test(key)) return deny(401);
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(key)));
  let difference = 0;
  for (let index = 0; index < digest.length; index++) {
    difference |= digest[index] ^ parseInt(env.DEVICE_KEY_SHA256.slice(index * 2, index * 2 + 2), 16);
  }
  return difference === 0 ? null : deny(401);
}
