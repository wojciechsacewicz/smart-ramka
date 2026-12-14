import QRCode from 'qrcode';
import { z } from 'zod';
import { pairingMetadataSchema } from '../../src/features/cloud/schema';
import { CloudError, database, encryptionKey, hash, json, originFor, randomToken, readJson, requireOrigin, type CloudEnv } from './core';

const COOKIE = '__Host-ramka-settings';
const pairingRowSchema = z.object({ id: z.string(), expires_at: z.number(), session_hash: z.string().nullable(), comparison_code: z.string().nullable(), approved_at: z.number().nullable(), revoked_at: z.number().nullable(), session_expires: z.number().nullable(), session_revoked: z.number().nullable() });
const sessionRowSchema = z.object({ token_hash: z.string(), pairing_id: z.string(), csrf_hash: z.string(), expires_at: z.number(), revoked_at: z.number().nullable(), approved_at: z.number().nullable(), pairing_revoked: z.number().nullable(), pairing_expires: z.number(), comparison_code: z.string().nullable() });
export type PhoneSession = z.infer<typeof sessionRowSchema>;
function cookie(token: string, maxAge = 900) { return `${COOKIE}=${token}; Path=/; Max-Age=${maxAge}; HttpOnly; Secure; SameSite=Strict`; }
async function rateLimit(env: CloudEnv, identity: string, limit: number) {
  const db = database(env), now = Date.now(), id = await hash(identity);
  await db.prepare('INSERT INTO ramka_rate_limits(id,window_start,attempts) VALUES(?,?,1) ON CONFLICT(id) DO UPDATE SET attempts=CASE WHEN window_start<? THEN 1 ELSE attempts+1 END,window_start=CASE WHEN window_start<? THEN excluded.window_start ELSE window_start END').bind(id, now, now - 60_000, now - 60_000).run();
  const attempts = await db.prepare('SELECT attempts FROM ramka_rate_limits WHERE id=?').bind(id).first<number>('attempts');
  if (attempts === null || attempts > limit) throw new CloudError('pairing_rate_limited', 429);
}
function pairingMetadata(row: z.infer<typeof pairingRowSchema>) {
  const expiresAt = row.approved_at ? row.session_expires ?? row.expires_at : row.expires_at;
  const status = row.revoked_at || row.session_revoked ? 'revoked' : expiresAt <= Date.now() || row.approved_at && row.session_expires === null ? 'expired' : row.approved_at ? 'approved' : row.session_hash ? 'claimed' : 'pending';
  return pairingMetadataSchema.parse({ id: row.id, status, comparisonCode: row.comparison_code, expiresAt: new Date(expiresAt).toISOString() });
}
export async function getPhoneSession(request: Request, env: CloudEnv): Promise<PhoneSession> {
  const token = request.headers.get('Cookie')?.split(';').map((part) => part.trim()).find((part) => part.startsWith(`${COOKIE}=`))?.slice(COOKIE.length + 1);
  if (!token || !/^[A-Za-z0-9_-]{43}$/.test(token)) throw new CloudError('session_required', 401);
  const row = await database(env).prepare('SELECT s.*, p.approved_at, p.revoked_at AS pairing_revoked, p.expires_at AS pairing_expires, p.comparison_code FROM ramka_sessions s JOIN ramka_pairings p ON p.id=s.pairing_id WHERE s.token_hash=?').bind(await hash(token)).first();
  const parsed = sessionRowSchema.safeParse(row);
  if (!parsed.success || parsed.data.expires_at <= Date.now() || parsed.data.revoked_at || parsed.data.pairing_revoked || (!parsed.data.approved_at && parsed.data.pairing_expires <= Date.now())) throw new CloudError('session_expired', 401);
  return parsed.data;
}
export async function requireSettingsAccess(request: Request, env: CloudEnv, deviceAuthenticated: boolean): Promise<PhoneSession | null> {
  const unsafe = !['GET', 'HEAD'].includes(request.method);
  if (unsafe) requireOrigin(request, env);
  if (deviceAuthenticated) return null;
  const session = await getPhoneSession(request, env);
  if (!session.approved_at) throw new CloudError('approval_required', 403);
  if (unsafe && await hash(request.headers.get('X-Ramka-CSRF') ?? '') !== session.csrf_hash) throw new CloudError('csrf_denied', 403);
  return session;
}
export async function handlePairing(request: Request, env: CloudEnv, deviceAuthenticated: boolean): Promise<Response | null> {
  const path = new URL(request.url).pathname;
  const pairingMatch = path.match(/^\/ramka\/api\/settings\/pairings\/([A-Za-z0-9_-]{22})(?:\/(approve|revoke))?$/);
  const deviceOnly = path === '/ramka/api/settings/pairings' || path === '/ramka/api/settings/revoke-all' || pairingMatch;
  if (!deviceOnly && !['/ramka/api/pair/claim', '/ramka/api/pair/session', '/ramka/api/pair/done'].includes(path)) return null;
  if (deviceOnly && !deviceAuthenticated) throw new CloudError('device_required', 401);
  const db = database(env);
  const now = Date.now();
  if (path === '/ramka/api/pair/claim') {
    if (request.method !== 'POST') throw new CloudError('method_not_allowed', 405);
    requireOrigin(request, env);
    await rateLimit(env, `claim:${request.headers.get('CF-Connecting-IP') ?? 'local'}`, 20);
    const input = await readJson(request, z.object({ id: z.string().regex(/^[A-Za-z0-9_-]{22}$/), secret: z.string().regex(/^[A-Za-z0-9_-]{43}$/) }));
    const token = randomToken(), csrfToken = randomToken(), tokenHash = await hash(token);
    const comparisonCode = String(crypto.getRandomValues(new Uint32Array(1))[0] % 1_000_000).padStart(6, '0');
    const expiresAt = now + 15 * 60_000;
    // Conditional UPDATE and INSERT share one D1 transaction, so only the winning claim can create a session.
    const result = await db.batch([
      db.prepare('UPDATE ramka_pairings SET session_hash=?, comparison_code=? WHERE id=? AND secret_hash=? AND expires_at>? AND session_hash IS NULL AND revoked_at IS NULL').bind(tokenHash, comparisonCode, input.id, await hash(input.secret), now),
      db.prepare('INSERT INTO ramka_sessions(token_hash,pairing_id,csrf_hash,expires_at) SELECT ?,id,?,? FROM ramka_pairings WHERE id=? AND session_hash=?').bind(tokenHash, await hash(csrfToken), expiresAt, input.id, tokenHash),
    ]);
    if (result[0].meta.changes !== 1 || result[1].meta.changes !== 1) throw new CloudError('pairing_unavailable', 409);
    return json({ status: 'pending', comparisonCode, expiresAt: new Date(expiresAt).toISOString(), csrfToken }, 200, { 'Set-Cookie': cookie(token) });
  }
  if (path === '/ramka/api/pair/session') {
    if (request.method !== 'GET') throw new CloudError('method_not_allowed', 405);
    const session = await getPhoneSession(request, env);
    return json({ status: session.approved_at ? 'approved' : 'pending', comparisonCode: session.comparison_code, expiresAt: new Date(session.expires_at).toISOString() });
  }
  if (path === '/ramka/api/pair/done') {
    if (request.method !== 'POST') throw new CloudError('method_not_allowed', 405);
    requireOrigin(request, env);
    const session = await getPhoneSession(request, env);
    if (await hash(request.headers.get('X-Ramka-CSRF') ?? '') !== session.csrf_hash) throw new CloudError('csrf_denied', 403);
    await db.batch([
      db.prepare('UPDATE ramka_sessions SET revoked_at=? WHERE token_hash=?').bind(now, session.token_hash),
      db.prepare('UPDATE ramka_pairings SET revoked_at=? WHERE id=? AND session_hash=?').bind(now, session.pairing_id, session.token_hash),
    ]);
    return json({ ok: true }, 200, { 'Set-Cookie': cookie('', 0) });
  }
  if (request.method !== 'GET') requireOrigin(request, env);
  if (path === '/ramka/api/settings/pairings' && request.method === 'POST') {
    await encryptionKey(env);
    await rateLimit(env, 'frame:pairing-create', 6);
    const id = randomToken(16), secret = randomToken();
    await db.batch([
      db.prepare('UPDATE ramka_pairings SET revoked_at=? WHERE revoked_at IS NULL AND approved_at IS NULL').bind(now),
      db.prepare('DELETE FROM ramka_sessions WHERE expires_at<?').bind(now),
      db.prepare('DELETE FROM ramka_pairings WHERE expires_at<? AND id NOT IN (SELECT pairing_id FROM ramka_sessions)').bind(now),
      db.prepare('DELETE FROM ramka_rate_limits WHERE window_start<?').bind(now - 60_000),
      db.prepare('INSERT INTO ramka_pairings(id,secret_hash,expires_at) VALUES(?,?,?)').bind(id, await hash(secret), now + 5 * 60_000),
    ]);
    const setupUrl = `${originFor(env)}/ramka/setup#pair=${id}.${secret}`;
    const { data, size } = QRCode.create(setupUrl).modules;
    const qrRows = Array.from({ length: size }, (_, i) => data.slice(i * size, (i + 1) * size).join(''));
    return json({ id, status: 'pending', comparisonCode: null, expiresAt: new Date(now + 5 * 60_000).toISOString(), setupUrl, qrRows }, 201);
  }
  if (path === '/ramka/api/settings/revoke-all' && request.method === 'POST') {
    await db.batch([db.prepare('UPDATE ramka_sessions SET revoked_at=? WHERE revoked_at IS NULL').bind(now), db.prepare('UPDATE ramka_pairings SET revoked_at=? WHERE revoked_at IS NULL').bind(now)]);
    return json({ ok: true });
  }
  if (!pairingMatch) throw new CloudError('method_not_allowed', 405);
  const [, id, action] = pairingMatch;
  if (request.method === 'POST' && action === 'approve') {
    const result = await db.prepare('UPDATE ramka_pairings SET approved_at=? WHERE id=? AND session_hash IS NOT NULL AND approved_at IS NULL AND revoked_at IS NULL AND expires_at>? AND EXISTS (SELECT 1 FROM ramka_sessions s WHERE s.token_hash=ramka_pairings.session_hash AND s.expires_at>? AND s.revoked_at IS NULL)').bind(now, id, now, now).run();
    if (result.meta.changes !== 1) throw new CloudError('pairing_unavailable', 409);
  } else if (request.method === 'POST' && action === 'revoke') {
    await db.prepare('UPDATE ramka_pairings SET revoked_at=? WHERE id=?').bind(now, id).run();
  } else if (!(request.method === 'GET' && !action)) throw new CloudError('method_not_allowed', 405);
  const row = await db.prepare('SELECT p.*,s.expires_at AS session_expires,s.revoked_at AS session_revoked FROM ramka_pairings p LEFT JOIN ramka_sessions s ON s.token_hash=p.session_hash AND s.pairing_id=p.id WHERE p.id=?').bind(id).first();
  if (!row) throw new CloudError('not_found', 404);
  return json(pairingMetadata(pairingRowSchema.parse(row)));
}
