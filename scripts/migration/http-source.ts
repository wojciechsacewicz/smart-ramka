import { parseSecretToken } from './crypto.ts';
import { validateOrigin } from './pairing.ts';
import {
  MIGRATION_LIMITS,
  MigrationError,
  canonicalizeJson,
  normalizeSettingsForBackup,
  retainedAssetIds,
  validateJpegBytes,
  validateSlideshowConsistency,
  workerSettingsResponseSchema,
  type BackupSettings,
  type WorkerSettingsResponse,
} from './schema.ts';

export { validateOrigin };

export interface HttpExtractionOptions {
  origin: string;
  secret: string;
  sourceLabel?: 'http-pair' | 'http-session';
  allowInsecureLocalhost?: boolean;
  concurrency?: number;
  timeoutMs?: number;
  maxMemoryBytes?: number;
  fetchImpl?: typeof fetch;
  onAsset?: (id: string, bytes: Uint8Array) => void;
}

export interface ExtractionResult {
  settings: BackupSettings;
  assets: Map<string, Uint8Array>;
  warnings: string[];
  stats: {
    source: 'http-pair' | 'http-session' | 'd1-sql' | 'd1-sqlite';
    revision: number;
    assetCount: number;
    totalAssetBytes: number;
    playbackAssetCount: number;
    editorSourceCount: number;
    editorSlideCount: number;
    ignoredStagedAssets: number;
  };
}

const SESSION_COOKIE = '__Host-ramka-settings';

async function readBoundedBytes(response: Response, maxBytes: number, label: string): Promise<Uint8Array> {
  const declared = Number(response.headers.get('Content-Length') ?? '0');
  if (Number.isFinite(declared) && declared > maxBytes) {
    await response.body?.cancel();
    throw new MigrationError('response_too_large', `${label} exceeds maximum allowed size (${maxBytes} bytes).`);
  }
  if (!response.body) return new Uint8Array(0);
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  try {
    while (true) {
      const part = await reader.read();
      if (part.done) break;
      total += part.value.byteLength;
      if (total > maxBytes) {
        throw new MigrationError('response_too_large', `${label} exceeds maximum allowed size (${maxBytes} bytes).`);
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
  return combined;
}

async function getOnly(
  fetchImpl: typeof fetch,
  url: string,
  cookieHeader: string,
  timeoutMs: number,
  label: string,
): Promise<Response> {
  let response: Response;
  try {
    response = await fetchImpl(url, {
      method: 'GET',
      redirect: 'manual',
      headers: {
        Cookie: cookieHeader,
        Accept: 'application/json, image/jpeg',
      },
      signal: AbortSignal.timeout(timeoutMs),
    });
  } catch (error) {
    throw new MigrationError('network_error', `GET ${label} failed: ${(error as Error).message}`);
  }
  if (response.status >= 300 && response.status < 400) {
    await response.body?.cancel();
    throw new MigrationError('unexpected_redirect', `GET ${label} returned unexpected redirect (${response.status}).`);
  }
  return response;
}

async function fetchSettingsSnapshot(
  fetchImpl: typeof fetch,
  origin: string,
  cookieHeader: string,
  timeoutMs: number,
): Promise<WorkerSettingsResponse> {
  const response = await getOnly(fetchImpl, `${origin}/ramka/api/settings`, cookieHeader, timeoutMs, '/ramka/api/settings');
  if (response.status === 401) {
    await response.body?.cancel();
    throw new MigrationError(
      'auth_failed',
      'Worker rejected owner session cookie (HTTP 401). Session may be expired (15 min TTL) or revoked.',
    );
  }
  if (response.status === 403) {
    await response.body?.cancel();
    throw new MigrationError(
      'approval_required',
      'Worker denied settings access (HTTP 403). Approve the pairing code on the old frame first, or verify CANONICAL_ORIGIN.',
    );
  }
  if (response.status !== 200) {
    await response.body?.cancel();
    throw new MigrationError('worker_error', `GET /ramka/api/settings failed with HTTP ${response.status}.`);
  }
  const contentType = response.headers.get('Content-Type')?.split(';')[0]?.trim().toLowerCase();
  if (contentType !== 'application/json') {
    await response.body?.cancel();
    throw new MigrationError('invalid_response', `GET /ramka/api/settings returned unexpected Content-Type: ${contentType ?? 'none'}.`);
  }
  const bytes = await readBoundedBytes(response, MIGRATION_LIMITS.maxSettingsBytes, 'settings JSON');
  let raw: unknown;
  try {
    raw = JSON.parse(new TextDecoder().decode(bytes));
  } catch {
    throw new MigrationError('invalid_response', 'GET /ramka/api/settings returned invalid JSON.');
  }
  if (raw === null || typeof raw !== 'object' || !Object.prototype.hasOwnProperty.call(raw, 'slideshowEditor')) {
    throw new MigrationError(
      'missing_slideshow_editor',
      'Worker omitted slideshowEditor from GET /ramka/api/settings. Only an approved owner session (__Host-ramka-settings without __Host-ramka) can perform a complete export.',
    );
  }
  const parsedResult = workerSettingsResponseSchema.safeParse(raw);
  if (!parsedResult.success) {
    throw new MigrationError(
      'invalid_settings_schema',
      `Settings response failed schema validation: ${parsedResult.error.issues[0]?.message ?? 'unknown issue'}.`,
    );
  }
  return parsedResult.data;
}

async function fetchAssetBytes(
  fetchImpl: typeof fetch,
  origin: string,
  cookieHeader: string,
  timeoutMs: number,
  assetId: string,
): Promise<Uint8Array> {
  // /ramka/api/settings/background/<id> uses preview=true in the Worker and serves playback, source, and retained slides.
  const path = `/ramka/api/settings/background/${assetId}`;
  const response = await getOnly(fetchImpl, `${origin}${path}`, cookieHeader, timeoutMs, path);
  if (response.status === 404) {
    await response.body?.cancel();
    throw new MigrationError('asset_missing', `Referenced asset ${assetId} is missing on Worker (HTTP 404). Aborting to prevent silent data loss.`);
  }
  if (response.status === 401 || response.status === 403) {
    await response.body?.cancel();
    throw new MigrationError('auth_failed', `Worker rejected access to asset ${assetId} (HTTP ${response.status}). Session may have expired mid-export.`);
  }
  if (response.status !== 200) {
    await response.body?.cancel();
    throw new MigrationError('worker_error', `GET ${path} failed with HTTP ${response.status}.`);
  }
  const contentType = response.headers.get('Content-Type')?.split(';')[0]?.trim().toLowerCase();
  if (contentType !== 'image/jpeg') {
    await response.body?.cancel();
    throw new MigrationError('invalid_image', `Asset ${assetId} returned unexpected Content-Type: ${contentType ?? 'none'}.`);
  }
  const bytes = await readBoundedBytes(response, MIGRATION_LIMITS.maxAssetBytes, `asset ${assetId}`);
  validateJpegBytes(bytes, assetId);
  return bytes;
}

async function runConcurrent<T>(items: readonly T[], concurrency: number, worker: (item: T) => Promise<void>): Promise<void> {
  let nextIndex = 0;
  const limit = Math.max(1, Math.min(concurrency, items.length || 1));
  const runners = Array.from({ length: limit }, async () => {
    while (true) {
      const current = nextIndex++;
      if (current >= items.length) return;
      await worker(items[current]);
    }
  });
  await Promise.all(runners);
}

export async function extractFromWorkerHttp(options: HttpExtractionOptions): Promise<ExtractionResult> {
  const origin = validateOrigin(options.origin, Boolean(options.allowInsecureLocalhost));
  const timeoutMs = options.timeoutMs ?? 30_000;
  const concurrency = Math.max(1, Math.min(options.concurrency ?? 4, 8));
  const maxMemoryBytes = options.maxMemoryBytes ?? MIGRATION_LIMITS.defaultMemoryBudgetBytes;
  const fetchImpl = options.fetchImpl ?? globalThis.fetch;

  const token = parseSecretToken(options.secret, 'RAMKA_SESSION_COOKIE', SESSION_COOKIE);
  // Send ONLY __Host-ramka-settings: combining __Host-ramka causes the Worker to drop slideshowEditor.
  const cookieHeader = `${SESSION_COOKIE}=${token}`;

  const initial = await fetchSettingsSnapshot(fetchImpl, origin, cookieHeader, timeoutMs);
  const normalizedInitial = normalizeSettingsForBackup(initial);
  validateSlideshowConsistency(normalizedInitial);

  const assetIds = retainedAssetIds(normalizedInitial);
  const assets = new Map<string, Uint8Array>();
  let totalAssetBytes = 0;

  await runConcurrent(assetIds, concurrency, async (id) => {
    const bytes = await fetchAssetBytes(fetchImpl, origin, cookieHeader, timeoutMs, id);
    totalAssetBytes += bytes.byteLength;
    if (options.onAsset) {
      options.onAsset(id, bytes);
    } else {
      if (totalAssetBytes > maxMemoryBytes) {
        throw new MigrationError(
          'memory_limit_exceeded',
          `In-memory asset buffer (${totalAssetBytes} bytes) exceeded memory budget (${maxMemoryBytes} bytes). Stream assets to disk with onAsset.`,
        );
      }
      assets.set(id, bytes);
    }
  });

  const finalSnapshot = await fetchSettingsSnapshot(fetchImpl, origin, cookieHeader, timeoutMs);
  const normalizedFinal = normalizeSettingsForBackup(finalSnapshot);
  if (normalizedFinal.revision !== normalizedInitial.revision) {
    throw new MigrationError(
      'revision_changed',
      `Settings revision changed during export (${normalizedInitial.revision} -> ${normalizedFinal.revision}). Re-run export while no edits are in progress.`,
    );
  }
  if (JSON.stringify(canonicalizeJson(normalizedFinal)) !== JSON.stringify(canonicalizeJson(normalizedInitial))) {
    throw new MigrationError(
      'settings_changed_during_export',
      'Settings payload changed between initial and final check despite matching revision. Aborting export.',
    );
  }

  const bg = normalizedInitial.display.screensaver.background;
  const playbackAssetCount = bg.kind === 'image' ? 1 : bg.kind === 'slideshow' ? bg.assetIds.length : 0;

  return {
    settings: normalizedInitial,
    assets,
    warnings: [],
    stats: {
      source: options.sourceLabel ?? 'http-session',
      revision: normalizedInitial.revision,
      assetCount: assetIds.length,
      totalAssetBytes,
      playbackAssetCount,
      editorSourceCount: normalizedInitial.slideshowEditor?.sourceAssetIds.length ?? 0,
      editorSlideCount: normalizedInitial.slideshowEditor?.slides.length ?? 0,
      ignoredStagedAssets: 0,
    },
  };
}
