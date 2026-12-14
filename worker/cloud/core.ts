import { DEVICE_ORIGIN } from '../device-auth';
import { z } from 'zod';

export interface CloudEnv {
  RAMKA_DATA?: D1Database;
  SETTINGS_ENCRYPTION_KEY?: string;
  CANONICAL_ORIGIN?: string;
}
export class CloudError extends Error {
  constructor(public code: string, public status = 400) { super(code); }
}
export const json = (body: unknown, status = 200, headers: Record<string, string> = {}) => new Response(JSON.stringify(body), { status, headers: {
  'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'private, no-store',
  'Referrer-Policy': 'no-referrer', 'X-Content-Type-Options': 'nosniff', ...headers,
} });
export const originFor = (env: CloudEnv) => env.CANONICAL_ORIGIN ?? DEVICE_ORIGIN;
export function requireOrigin(request: Request, env: CloudEnv) {
  if (request.headers.get('Origin') !== originFor(env)) throw new CloudError('origin_denied', 403);
}
export async function readLimited(response: Response | Request, maxBytes: number): Promise<string> {
  if (Number(response.headers.get('Content-Length') ?? '0') > maxBytes) throw new CloudError('body_too_large', 413);
  if (!response.body) return '';
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let size = 0;
  try {
    while (true) {
      const part = await reader.read();
      if (part.done) break;
      size += part.value.byteLength;
      if (size > maxBytes) throw new CloudError('body_too_large', 413);
      chunks.push(part.value);
    }
  } catch (error) { await reader.cancel(); throw error; }
  const bytes = new Uint8Array(size);
  let offset = 0;
  for (const chunk of chunks) { bytes.set(chunk, offset); offset += chunk.length; }
  return new TextDecoder().decode(bytes);
}
export async function readJson<T>(request: Request, schema: z.ZodType<T>, maxBytes = 16_384): Promise<T> {
  if (request.headers.get('Content-Type')?.split(';')[0].trim() !== 'application/json') throw new CloudError('json_required', 415);
  let input: unknown;
  try { input = JSON.parse(await readLimited(request, maxBytes)); } catch (error) {
    if (error instanceof CloudError) throw error;
    throw new CloudError('invalid_json');
  }
  const result = schema.safeParse(input);
  if (!result.success) throw new CloudError('invalid_input', 422);
  return result.data;
}
export function randomToken(bytes = 32): string {
  return encode64(crypto.getRandomValues(new Uint8Array(bytes)));
}
function encode64(bytes: Uint8Array): string {
  let binary = '';
  for (let offset = 0; offset < bytes.length; offset += 8192) {
    binary += String.fromCharCode(...bytes.subarray(offset, offset + 8192));
  }
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}
function decode64(value: string): Uint8Array<ArrayBuffer> {
  if (!/^[A-Za-z0-9_-]+$/.test(value)) throw new CloudError('storage_unavailable', 503);
  try { return Uint8Array.from(atob(value.replace(/-/g, '+').replace(/_/g, '/')), (char) => char.charCodeAt(0)); }
  catch { throw new CloudError('storage_unavailable', 503); }
}
export async function hash(value: string): Promise<string> {
  return encode64(new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(value))));
}
export async function encryptionKey(env: CloudEnv): Promise<CryptoKey> {
  if (!env.RAMKA_DATA || !env.SETTINGS_ENCRYPTION_KEY) throw new CloudError('storage_unconfigured', 503);
  const bytes = decode64(env.SETTINGS_ENCRYPTION_KEY);
  if (bytes.byteLength !== 32) throw new CloudError('storage_unconfigured', 503);
  return crypto.subtle.importKey('raw', bytes, 'AES-GCM', false, ['encrypt', 'decrypt']);
}
export async function encrypt(env: CloudEnv, id: string, value: unknown): Promise<string> {
  const key = await encryptionKey(env);
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const ciphertext = await crypto.subtle.encrypt({ name: 'AES-GCM', iv, additionalData: new TextEncoder().encode(`ramka:v1:${id}`) }, key, new TextEncoder().encode(JSON.stringify(value)));
  return `v1.${encode64(iv)}.${encode64(new Uint8Array(ciphertext))}`;
}
export async function decrypt<T>(env: CloudEnv, id: string, cipher: string, schema: z.ZodType<T>): Promise<T> {
  const [version, iv, ciphertext, extra] = cipher.split('.');
  if (version !== 'v1' || !iv || !ciphertext || extra) throw new CloudError('storage_invalid', 503);
  try {
    const plaintext = await crypto.subtle.decrypt({ name: 'AES-GCM', iv: decode64(iv), additionalData: new TextEncoder().encode(`ramka:v1:${id}`) }, await encryptionKey(env), decode64(ciphertext));
    return schema.parse(JSON.parse(new TextDecoder().decode(plaintext)));
  } catch { throw new CloudError('storage_invalid', 503); }
}
export function database(env: CloudEnv): D1Database {
  if (!env.RAMKA_DATA) throw new CloudError('storage_unconfigured', 503);
  return env.RAMKA_DATA;
}
export async function boundedFetch(url: URL, maxBytes: number): Promise<string> {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 10_000);
  try {
    const response = await fetch(url.toString(), { redirect: 'manual', signal: controller.signal });
    if (!response.ok) {
      await response.body?.cancel();
      throw new CloudError(response.status >= 300 && response.status < 400 ? 'upstream_redirect_denied' : 'upstream_unavailable', 502);
    }
    return await readLimited(response, maxBytes);
  } catch (error) {
    if (error instanceof CloudError) throw error;
    throw new CloudError('upstream_unavailable', 502);
  } finally { clearTimeout(timeout); }
}

export function prefersEnglish(request: Request) {
  const override = new URL(request.url).searchParams.get('lang');
  if (override === 'pl' || override === 'en') return override === 'en';
  const first = request.headers.get('Accept-Language')?.split(',')[0]?.trim();
  return !!first && first !== '*' && !/^pl(?:-|;|$)/i.test(first);
}
