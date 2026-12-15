import { readFileSync } from 'node:fs';
import { z } from 'zod';
import { parseSecretToken } from './crypto.ts';
import { MigrationError } from './schema.ts';

const LOCALHOST_HOSTS = new Set(['127.0.0.1', 'localhost', '[::1]']);
const PAIR_HASH_RE = /^#pair=([A-Za-z0-9_-]{22})\.([A-Za-z0-9_-]{43})$/;
const SESSION_COOKIE = '__Host-ramka-settings';
const MAX_PAIR_RESPONSE_BYTES = 16_384;
const MAX_STDIN_SECRET_BYTES = 4096;

const claimResponseSchema = z.object({
  status: z.literal('pending'),
  comparisonCode: z.string().regex(/^\d{6}$/),
  expiresAt: z.iso.datetime({ offset: true }),
  csrfToken: z.string().regex(/^[A-Za-z0-9_-]{43}$/),
}).strict();

const pollResponseSchema = z.object({
  status: z.enum(['pending', 'approved']),
  comparisonCode: z.string().regex(/^\d{6}$/).nullable(),
  expiresAt: z.iso.datetime({ offset: true }),
}).strict();

export interface ParsedPairSetupUrl {
  origin: string;
  id: string;
  secret: string;
}

export interface WorkerPairingOptions {
  pairUrl: string;
  expectedOrigin?: string;
  allowInsecureLocalhost?: boolean;
  timeoutMs?: number;
  approvalTimeoutMs?: number;
  pollIntervalMs?: number;
  signal?: AbortSignal;
  fetchImpl?: typeof fetch;
  onComparisonCode?: (code: string, expiresAt: string) => void;
}

export interface PairedWorkerSession {
  origin: string;
  sessionToken: string;
  comparisonCode: string;
  expiresAt: string;
  close(): Promise<{ revoked: boolean; warning?: string }>;
}

export function validateOrigin(rawOrigin: string, allowInsecureLocalhost = false): string {
  let parsed: URL;
  try {
    parsed = new URL(rawOrigin);
  } catch {
    throw new MigrationError('invalid_origin', 'Invalid Worker origin URL.');
  }
  if (parsed.username || parsed.password) {
    throw new MigrationError('invalid_origin', 'Worker origin must not contain credentials.');
  }
  if (parsed.pathname !== '/' || parsed.search || parsed.hash) {
    throw new MigrationError('invalid_origin', 'Worker origin must be a bare origin without path, query, or hash.');
  }
  if (parsed.protocol === 'https:') {
    return parsed.origin;
  }
  if (allowInsecureLocalhost && parsed.protocol === 'http:' && LOCALHOST_HOSTS.has(parsed.hostname)) {
    return parsed.origin;
  }
  throw new MigrationError(
    'insecure_origin',
    'Worker origin must use https:// (use --allow-insecure-localhost only for offline local mocks).',
  );
}

export function parsePairSetupUrl(
  rawUrl: string,
  options: { expectedOrigin?: string; allowInsecureLocalhost?: boolean } = {},
): ParsedPairSetupUrl {
  const trimmed = rawUrl.trim();
  if (!trimmed) {
    throw new MigrationError('secret_missing', 'Missing Worker QR setup URL.');
  }
  let parsed: URL;
  try {
    parsed = new URL(trimmed);
  } catch {
    throw new MigrationError('invalid_pair_url', 'Invalid Worker QR setup URL (value redacted).');
  }
  if (parsed.username || parsed.password) {
    throw new MigrationError('invalid_pair_url', 'Worker QR setup URL must not contain credentials (value redacted).');
  }
  const allowInsecure = Boolean(options.allowInsecureLocalhost);
  const origin = validateOrigin(parsed.origin, allowInsecure);
  if (parsed.pathname !== '/ramka/setup' || parsed.search !== '') {
    throw new MigrationError(
      'invalid_pair_url',
      'Worker QR setup URL must target /ramka/setup#pair=<id>.<secret> (value redacted).',
    );
  }
  const match = PAIR_HASH_RE.exec(parsed.hash);
  if (!match) {
    throw new MigrationError(
      'invalid_pair_url',
      'Worker QR setup URL is missing a valid #pair=<22-char-id>.<43-char-secret> fragment (value redacted).',
    );
  }
  if (options.expectedOrigin) {
    const expected = validateOrigin(options.expectedOrigin, allowInsecure);
    if (expected !== origin) {
      throw new MigrationError(
        'origin_mismatch',
        `QR setup URL origin (${origin}) does not match --origin (${expected}).`,
      );
    }
  }
  return { origin, id: match[1], secret: match[2] };
}

function extractSessionCookie(headers: Headers): string {
  const values: string[] = [];
  if (typeof headers.getSetCookie === 'function') {
    values.push(...headers.getSetCookie());
  }
  if (values.length === 0) {
    const single = headers.get('set-cookie');
    if (single) values.push(single);
  }
  for (const header of values) {
    const first = header.split(';')[0]?.trim() ?? '';
    if (first.startsWith(`${SESSION_COOKIE}=`)) {
      return parseSecretToken(first, 'Worker session cookie', SESSION_COOKIE);
    }
  }
  throw new MigrationError(
    'pairing_invalid_response',
    'Worker pairing claim succeeded without returning a __Host-ramka-settings session cookie.',
  );
}

async function readBoundedJson(response: Response, label: string): Promise<unknown> {
  const declared = Number(response.headers.get('Content-Length') ?? '0');
  if (Number.isFinite(declared) && declared > MAX_PAIR_RESPONSE_BYTES) {
    await response.body?.cancel();
    throw new MigrationError('response_too_large', `${label} exceeds maximum response size.`);
  }
  const contentType = response.headers.get('Content-Type')?.split(';')[0]?.trim().toLowerCase();
  if (contentType !== 'application/json') {
    await response.body?.cancel();
    throw new MigrationError('invalid_response', `${label} returned unexpected Content-Type: ${contentType ?? 'none'}.`);
  }
  if (!response.body) {
    throw new MigrationError('invalid_response', `${label} returned an empty body.`);
  }
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  try {
    while (true) {
      const part = await reader.read();
      if (part.done) break;
      total += part.value.byteLength;
      if (total > MAX_PAIR_RESPONSE_BYTES) {
        throw new MigrationError('response_too_large', `${label} exceeds maximum response size.`);
      }
      chunks.push(part.value);
    }
  } catch (error) {
    await reader.cancel();
    throw error;
  }
  const combined = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    combined.set(chunk, offset);
    offset += chunk.byteLength;
  }
  try {
    return JSON.parse(new TextDecoder().decode(combined));
  } catch {
    throw new MigrationError('invalid_response', `${label} returned invalid JSON.`);
  }
}

function sleep(ms: number, signal?: AbortSignal): Promise<void> {
  return new Promise((resolveSleep, rejectSleep) => {
    if (signal?.aborted) {
      rejectSleep(new MigrationError('pairing_aborted', 'Pairing cancelled.'));
      return;
    }
    const timer = setTimeout(() => {
      signal?.removeEventListener('abort', onAbort);
      resolveSleep();
    }, ms);
    const onAbort = () => {
      clearTimeout(timer);
      rejectSleep(new MigrationError('pairing_aborted', 'Pairing cancelled.'));
    };
    signal?.addEventListener('abort', onAbort, { once: true });
  });
}

async function revokeSession(
  fetchImpl: typeof fetch,
  origin: string,
  sessionToken: string,
  csrfToken: string,
  timeoutMs: number,
): Promise<{ revoked: boolean; warning?: string }> {
  try {
    const response = await fetchImpl(`${origin}/ramka/api/pair/done`, {
      method: 'POST',
      redirect: 'manual',
      headers: {
        Origin: origin,
        'Content-Type': 'application/json',
        Cookie: `${SESSION_COOKIE}=${sessionToken}`,
        'X-Ramka-CSRF': csrfToken,
        Accept: 'application/json',
      },
      body: '{}',
      signal: AbortSignal.timeout(timeoutMs),
    });
    await response.body?.cancel();
    if (response.status === 200) {
      return { revoked: true };
    }
    if (response.status === 401) {
      return { revoked: true };
    }
    return {
      revoked: false,
      warning: `Could not revoke temporary pairing session via POST /ramka/api/pair/done (HTTP ${response.status}); it will expire automatically.`,
    };
  } catch (error) {
    return {
      revoked: false,
      warning: `Could not revoke temporary pairing session (${(error as Error).message}); it will expire automatically.`,
    };
  }
}

export async function pairWithWorker(options: WorkerPairingOptions): Promise<PairedWorkerSession> {
  const { origin, id, secret } = parsePairSetupUrl(options.pairUrl, {
    expectedOrigin: options.expectedOrigin,
    allowInsecureLocalhost: options.allowInsecureLocalhost,
  });
  const fetchImpl = options.fetchImpl ?? globalThis.fetch;
  const timeoutMs = options.timeoutMs ?? 30_000;
  const approvalTimeoutMs = options.approvalTimeoutMs ?? 300_000;
  const pollIntervalMs = Math.max(10, options.pollIntervalMs ?? 2000);

  let claimResponse: Response;
  try {
    // Worker requires Origin + application/json on POST /ramka/api/pair/claim.
    claimResponse = await fetchImpl(`${origin}/ramka/api/pair/claim`, {
      method: 'POST',
      redirect: 'manual',
      headers: {
        Origin: origin,
        'Content-Type': 'application/json',
        Accept: 'application/json',
      },
      body: JSON.stringify({ id, secret }),
      signal: options.signal ? AbortSignal.any([options.signal, AbortSignal.timeout(timeoutMs)]) : AbortSignal.timeout(timeoutMs),
    });
  } catch (error) {
    if (options.signal?.aborted) {
      throw new MigrationError('pairing_aborted', 'Pairing cancelled.');
    }
    throw new MigrationError('network_error', `POST /ramka/api/pair/claim failed: ${(error as Error).message}`);
  }

  if (claimResponse.status >= 300 && claimResponse.status < 400) {
    await claimResponse.body?.cancel();
    throw new MigrationError('unexpected_redirect', `POST /ramka/api/pair/claim returned unexpected redirect (${claimResponse.status}).`);
  }
  if (claimResponse.status === 409) {
    await claimResponse.body?.cancel();
    throw new MigrationError(
      'pairing_unavailable',
      'Worker rejected the QR pairing link (HTTP 409). It may have expired, been revoked, or already been opened in a browser. Start a fresh QR pairing on the old frame and copy the link without opening it.',
    );
  }
  if (claimResponse.status === 429) {
    await claimResponse.body?.cancel();
    throw new MigrationError('pairing_rate_limited', 'Worker rate-limited pairing claims (HTTP 429). Wait 60 seconds and retry.');
  }
  if (claimResponse.status === 403) {
    await claimResponse.body?.cancel();
    throw new MigrationError('origin_denied', 'Worker denied pairing origin (HTTP 403). Verify CANONICAL_ORIGIN matches the Worker URL.');
  }
  if (claimResponse.status !== 200) {
    await claimResponse.body?.cancel();
    throw new MigrationError('worker_error', `POST /ramka/api/pair/claim failed with HTTP ${claimResponse.status}.`);
  }

  const sessionToken = extractSessionCookie(claimResponse.headers);
  const rawClaim = await readBoundedJson(claimResponse, 'POST /ramka/api/pair/claim');
  const parsedClaim = claimResponseSchema.safeParse(rawClaim);
  if (!parsedClaim.success) {
    throw new MigrationError('pairing_invalid_response', 'Worker returned an invalid pairing claim payload.');
  }

  const { comparisonCode, expiresAt, csrfToken } = parsedClaim.data;
  options.onComparisonCode?.(comparisonCode, expiresAt);

  let closed = false;
  const close = async (): Promise<{ revoked: boolean; warning?: string }> => {
    if (closed) return { revoked: true };
    closed = true;
    return revokeSession(fetchImpl, origin, sessionToken, csrfToken, timeoutMs);
  };

  const deadline = Math.min(Date.now() + approvalTimeoutMs, Date.parse(expiresAt));
  let alreadyDeadOnServer = false;

  try {
    while (true) {
      if (options.signal?.aborted) {
        throw new MigrationError('pairing_aborted', 'Pairing cancelled before frame approval.');
      }
      if (Date.now() >= deadline) {
        throw new MigrationError(
          'pairing_timeout',
          'Timed out waiting for approval on the old frame. Start a fresh QR pairing and approve the matching code.',
        );
      }

      let pollResponse: Response;
      try {
        pollResponse = await fetchImpl(`${origin}/ramka/api/pair/session`, {
          method: 'GET',
          redirect: 'manual',
          headers: {
            Cookie: `${SESSION_COOKIE}=${sessionToken}`,
            Accept: 'application/json',
          },
          signal: options.signal ? AbortSignal.any([options.signal, AbortSignal.timeout(timeoutMs)]) : AbortSignal.timeout(timeoutMs),
        });
      } catch (error) {
        if (options.signal?.aborted) {
          throw new MigrationError('pairing_aborted', 'Pairing cancelled.');
        }
        throw new MigrationError('network_error', `GET /ramka/api/pair/session failed: ${(error as Error).message}`);
      }

      if (pollResponse.status >= 300 && pollResponse.status < 400) {
        await pollResponse.body?.cancel();
        throw new MigrationError('unexpected_redirect', `GET /ramka/api/pair/session returned unexpected redirect (${pollResponse.status}).`);
      }
      if (pollResponse.status === 401) {
        await pollResponse.body?.cancel();
        alreadyDeadOnServer = true;
        throw new MigrationError(
          'pairing_rejected_or_expired',
          'Pairing was rejected on the frame or expired before approval.',
        );
      }
      if (pollResponse.status !== 200) {
        await pollResponse.body?.cancel();
        throw new MigrationError('worker_error', `GET /ramka/api/pair/session failed with HTTP ${pollResponse.status}.`);
      }

      const rawPoll = await readBoundedJson(pollResponse, 'GET /ramka/api/pair/session');
      const parsedPoll = pollResponseSchema.safeParse(rawPoll);
      if (!parsedPoll.success) {
        throw new MigrationError('pairing_invalid_response', 'Worker returned an invalid pairing status payload.');
      }
      if (parsedPoll.data.comparisonCode !== null && parsedPoll.data.comparisonCode !== comparisonCode) {
        throw new MigrationError('pairing_code_mismatch', 'Worker returned a mismatched pairing comparison code.');
      }
      if (parsedPoll.data.status === 'approved') {
        return {
          origin,
          sessionToken,
          comparisonCode,
          expiresAt: parsedPoll.data.expiresAt,
          close,
        };
      }

      const remaining = deadline - Date.now();
      if (remaining <= 0) {
        throw new MigrationError(
          'pairing_timeout',
          'Timed out waiting for approval on the old frame. Start a fresh QR pairing and approve the matching code.',
        );
      }
      await sleep(Math.min(pollIntervalMs, remaining), options.signal);
    }
  } catch (error) {
    if (!alreadyDeadOnServer) {
      await close();
    } else {
      closed = true;
    }
    throw error;
  }
}

export async function readConfidentialStdin(promptText: string): Promise<string> {
  if (!process.stdin.isTTY) {
    const raw = readFileSync(0, 'utf8');
    if (Buffer.byteLength(raw, 'utf8') > MAX_STDIN_SECRET_BYTES) {
      throw new MigrationError('invalid_secret_format', 'Confidential stdin input exceeds maximum length.');
    }
    const firstLine = raw.split(/\r?\n/).find((line) => line.trim().length > 0)?.trim() ?? '';
    if (!firstLine) {
      throw new MigrationError('secret_missing', 'No secret value received on stdin.');
    }
    return firstLine;
  }

  return new Promise<string>((resolveInput, rejectInput) => {
    const stdin = process.stdin;
    const wasRaw = stdin.isRaw;
    let buffer = '';

    const cleanup = () => {
      stdin.off('data', onData);
      if (typeof stdin.setRawMode === 'function') {
        stdin.setRawMode(Boolean(wasRaw));
      }
      stdin.pause();
    };

    const onData = (chunk: Buffer | string) => {
      const text = typeof chunk === 'string' ? chunk : chunk.toString('utf8');
      for (const ch of text) {
        if (ch === '\u0003') {
          cleanup();
          process.stderr.write('\n');
          rejectInput(new MigrationError('pairing_aborted', 'Input cancelled.'));
          return;
        }
        if (ch === '\r' || ch === '\n' || ch === '\u0004') {
          cleanup();
          process.stderr.write('\n');
          const value = buffer.trim();
          if (!value) {
            rejectInput(new MigrationError('secret_missing', 'Empty input provided.'));
          } else {
            resolveInput(value);
          }
          return;
        }
        if (ch === '\u007f' || ch === '\b') {
          buffer = buffer.slice(0, -1);
          continue;
        }
        if (buffer.length < MAX_STDIN_SECRET_BYTES) {
          buffer += ch;
        }
      }
    };

    process.stderr.write(promptText);
    if (typeof stdin.setRawMode === 'function') {
      stdin.setRawMode(true);
    }
    stdin.resume();
    stdin.on('data', onData);
  });
}
