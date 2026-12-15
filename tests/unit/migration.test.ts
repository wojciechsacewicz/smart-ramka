import { execFile, execFileSync, spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { existsSync, mkdtempSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { createServer, type IncomingMessage, type ServerResponse } from 'node:http';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { promisify } from 'node:util';
import { crc32, deflateRawSync, deflateSync } from 'node:zlib';
import { afterEach, describe, expect, it } from 'vitest';
import {
  compareBackupArchives,
  verifyBackupArchive,
  writeBackupArchive,
} from '../../scripts/migration/backup.ts';
import { encryptWorkerAsset, importAesKey, sha256Hex } from '../../scripts/migration/crypto.ts';
import { extractFromD1Export } from '../../scripts/migration/d1-source.ts';
import { extractFromWorkerHttp } from '../../scripts/migration/http-source.ts';
import { pairWithWorker, parsePairSetupUrl } from '../../scripts/migration/pairing.ts';
import { MigrationError, type BackupSettings } from '../../scripts/migration/schema.ts';
import { readBackupZip } from '../../scripts/migration/zip.ts';

const tempDirs: string[] = [];

function makeTempDir(prefix = 'ramka-migration-test-'): string {
  const dir = mkdtempSync(join(tmpdir(), prefix));
  tempDirs.push(dir);
  return dir;
}

afterEach(() => {
  while (tempDirs.length > 0) {
    rmSync(tempDirs.pop()!, { recursive: true, force: true });
  }
});

function makeValidJpeg(
  tag: number,
  width = 800,
  height = 600,
  options?: { progressive?: boolean; includeRestartMarker?: boolean },
): Uint8Array {
  const sofMarker = options?.progressive ? 0xc2 : 0xc0;
  const parts: number[] = [
    0xff, 0xd8,
    0xff, 0xfe, 0x00, 0x05, tag & 0xff, (tag >> 8) & 0xff, 0x42,
  ];
  if (options?.includeRestartMarker) {
    parts.push(0xff, 0xd0);
  }
  parts.push(
    0xff, sofMarker, 0x00, 0x0b, 0x08,
    (height >> 8) & 0xff, height & 0xff,
    (width >> 8) & 0xff, width & 0xff,
    0x01, 0x01, 0x11, 0x00,
    0xff, 0xd9,
  );
  return Uint8Array.from(parts);
}

function makeUuid(index: number): string {
  return `00000000-0000-4000-8000-${String(index).padStart(12, '0')}`;
}

function makeRichSettings(ids: { sourceA: string; sourceB: string; slideA: string; slideB: string }): BackupSettings {
  return {
    schemaVersion: 2,
    revision: 7,
    weatherLocation: {
      label: 'Gdańsk, Pomorskie, Poland',
      latitude: 54.352,
      longitude: 18.6466,
      timezone: 'Europe/Warsaw',
    },
    members: ['Ala', 'Olek'],
    household: {
      language: 'pl',
      shortcuts: ['Dinner in fridge', 'Laundry ready', 'Dishwasher', 'Have a great day!'],
    },
    display: {
      sleep: { enabled: true, startMinute: 1350, endMinute: 390, timezone: 'Europe/Warsaw' },
      screensaver: {
        enabled: true,
        idleMinutes: 2,
        background: {
          kind: 'slideshow',
          assetIds: [ids.slideA, ids.slideB],
          intervalSeconds: 15,
          fit: 'contain',
          transition: { kind: 'fade', durationMs: 900 },
        },
        clock: { x: 22.5, y: 78, scale: 1.15, color: 'light', showDate: true },
        winterTheme: 'auto',
        note: {
          text: 'Private note must never leak',
          drawing: 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=',
          expiresAt: '2026-12-20T18:00:00.000Z',
        },
      },
    },
    slideshowEditor: {
      renderVersion: 2,
      sourceAssetIds: [ids.sourceA, ids.sourceB],
      slides: [
        { sources: [0], assetId: ids.slideA, fit: 'contain', background: 'blur' },
        { sources: [0, 1], assetId: ids.slideB, fit: 'cover', background: 'black' },
      ],
    },
    nativeDisplay: {
      appliedRevision: 7,
      acknowledgedAt: '2026-12-15T07:00:00.000Z',
      errorCode: null,
    },
    sessionExpiresAt: null,
  };
}

interface MockWorkerOptions {
  sessionToken?: string;
  settings: BackupSettings;
  assets: Map<string, Uint8Array>;
  sessionApproved?: boolean;
  omitSlideshowEditor?: boolean;
  extraSettingsField?: Record<string, unknown>;
  bumpRevisionAfterFirstSettingsGet?: boolean;
  corruptAssetId?: string;
  pairing?: {
    id: string;
    secret: string;
    comparisonCode: string;
    approveAfterPolls?: number;
    rejectOnPoll?: boolean;
    claimStatus?: number;
  };
}

async function startMockWorker(options: MockWorkerOptions) {
  const requests: Array<{ method: string; path: string; cookie: string; origin?: string; csrf?: string }> = [];
  let settingsGets = 0;
  let activeSessionToken = options.sessionToken ?? '';
  let activeCsrfToken = '';
  let activeApproved = options.sessionApproved !== false;
  let activeRevoked = false;
  let pairingClaimed = false;
  let pollCount = 0;
  let doneCalls = 0;
  let origin = '';

  const server = createServer(async (req: IncomingMessage, res: ServerResponse) => {
    const method = req.method ?? 'GET';
    const url = new URL(req.url ?? '/', 'http://127.0.0.1');
    const cookie = req.headers.cookie ?? '';
    const reqOrigin = typeof req.headers.origin === 'string' ? req.headers.origin : undefined;
    const reqCsrf = typeof req.headers['x-ramka-csrf'] === 'string' ? req.headers['x-ramka-csrf'] : undefined;
    requests.push({ method, path: url.pathname + url.search, cookie, origin: reqOrigin, csrf: reqCsrf });

    const cookies = Object.fromEntries(
      cookie
        .split(';')
        .map((part) => part.trim())
        .filter(Boolean)
        .map((part) => {
          const eq = part.indexOf('=');
          return eq === -1 ? [part, ''] : [part.slice(0, eq), part.slice(eq + 1)];
        }),
    );

    const sendJson = (status: number, body: unknown, extraHeaders: Record<string, string> = {}) => {
      res.writeHead(status, {
        'Content-Type': 'application/json; charset=utf-8',
        'Cache-Control': 'private, no-store',
        ...extraHeaders,
      });
      res.end(JSON.stringify(body));
    };

    const readBodyText = () =>
      new Promise<string>((resolveBody) => {
        const chunks: Buffer[] = [];
        req.on('data', (chunk: Buffer) => chunks.push(chunk));
        req.on('end', () => resolveBody(Buffer.concat(chunks).toString('utf8')));
      });

    if (url.pathname === '/ramka/api/pair/claim') {
      if (method !== 'POST') {
        sendJson(405, { error: 'method_not_allowed' });
        return;
      }
      if (reqOrigin !== origin) {
        sendJson(403, { error: 'origin_denied' });
        return;
      }
      if (req.headers['content-type']?.split(';')[0]?.trim() !== 'application/json') {
        sendJson(415, { error: 'json_required' });
        return;
      }
      const body = JSON.parse(await readBodyText()) as { id?: string; secret?: string };
      if (!options.pairing) {
        sendJson(409, { error: 'pairing_unavailable' });
        return;
      }
      if (options.pairing.claimStatus && options.pairing.claimStatus !== 200) {
        sendJson(options.pairing.claimStatus, { error: 'pairing_unavailable' });
        return;
      }
      if (pairingClaimed || body.id !== options.pairing.id || body.secret !== options.pairing.secret) {
        sendJson(409, { error: 'pairing_unavailable' });
        return;
      }
      pairingClaimed = true;
      activeSessionToken = randomBytes(32).toString('base64url');
      activeCsrfToken = randomBytes(32).toString('base64url');
      activeApproved = false;
      activeRevoked = false;
      const expiresAt = new Date(Date.now() + 15 * 60_000).toISOString();
      sendJson(
        200,
        {
          status: 'pending',
          comparisonCode: options.pairing.comparisonCode,
          expiresAt,
          csrfToken: activeCsrfToken,
        },
        {
          'Set-Cookie': `__Host-ramka-settings=${activeSessionToken}; Path=/; Max-Age=900; HttpOnly; Secure; SameSite=Strict`,
        },
      );
      return;
    }

    const sessionAuth = Boolean(activeSessionToken) && !activeRevoked && cookies['__Host-ramka-settings'] === activeSessionToken;

    if (url.pathname === '/ramka/api/pair/session') {
      if (method !== 'GET') {
        sendJson(405, { error: 'method_not_allowed' });
        return;
      }
      if (!sessionAuth) {
        sendJson(401, { error: 'session_expired' });
        return;
      }
      pollCount++;
      if (options.pairing?.rejectOnPoll) {
        activeRevoked = true;
        sendJson(401, { error: 'session_expired' });
        return;
      }
      if (
        options.pairing?.approveAfterPolls !== undefined &&
        pollCount >= options.pairing.approveAfterPolls
      ) {
        activeApproved = true;
      }
      sendJson(200, {
        status: activeApproved ? 'approved' : 'pending',
        comparisonCode: options.pairing?.comparisonCode ?? null,
        expiresAt: new Date(Date.now() + 15 * 60_000).toISOString(),
      });
      return;
    }

    if (url.pathname === '/ramka/api/pair/done') {
      if (method !== 'POST') {
        sendJson(405, { error: 'method_not_allowed' });
        return;
      }
      if (reqOrigin !== origin) {
        sendJson(403, { error: 'origin_denied' });
        return;
      }
      if (req.headers['content-type']?.split(';')[0]?.trim() !== 'application/json') {
        sendJson(415, { error: 'json_required' });
        return;
      }
      if (!sessionAuth) {
        sendJson(401, { error: 'session_expired' });
        return;
      }
      if (reqCsrf !== activeCsrfToken) {
        sendJson(403, { error: 'csrf_denied' });
        return;
      }
      activeRevoked = true;
      doneCalls++;
      sendJson(
        200,
        { ok: true },
        { 'Set-Cookie': '__Host-ramka-settings=; Path=/; Max-Age=0; HttpOnly; Secure; SameSite=Strict' },
      );
      return;
    }

    if (method !== 'GET') {
      sendJson(405, { error: 'method_not_allowed' });
      return;
    }

    if (url.pathname === '/ramka/api/settings') {
      if (!sessionAuth) {
        sendJson(401, { error: 'session_required' });
        return;
      }
      if (!activeApproved) {
        sendJson(403, { error: 'approval_required' });
        return;
      }
      settingsGets++;
      const revision =
        options.bumpRevisionAfterFirstSettingsGet && settingsGets > 1
          ? options.settings.revision + 1
          : options.settings.revision;
      const { slideshowEditor, ...withoutEditor } = options.settings;
      const payload = {
        ...withoutEditor,
        revision,
        ...(options.omitSlideshowEditor ? {} : { slideshowEditor }),
        sessionExpiresAt: '2026-12-15T09:15:00.000Z',
        ...options.extraSettingsField,
      };
      sendJson(200, payload);
      return;
    }

    const previewMatch = /^\/ramka\/api\/settings\/background\/([a-f0-9-]{36})$/.exec(url.pathname);
    if (previewMatch) {
      if (!sessionAuth) {
        sendJson(401, { error: 'session_required' });
        return;
      }
      if (!activeApproved) {
        sendJson(403, { error: 'approval_required' });
        return;
      }
      const id = previewMatch[1];
      if (options.corruptAssetId === id) {
        res.writeHead(200, { 'Content-Type': 'image/jpeg', 'Cache-Control': 'private, no-store' });
        res.end(Buffer.from('not-a-valid-jpeg'));
        return;
      }
      const bytes = options.assets.get(id);
      if (!bytes) {
        sendJson(404, { error: 'not_found' });
        return;
      }
      res.writeHead(200, { 'Content-Type': 'image/jpeg', 'Cache-Control': 'private, no-store' });
      res.end(Buffer.from(bytes));
      return;
    }

    sendJson(404, { error: 'not_found' });
  });

  await new Promise<void>((resolveListen) => {
    server.listen(0, '127.0.0.1', () => resolveListen());
  });
  const address = server.address();
  if (!address || typeof address === 'string') throw new Error('Failed to bind mock server');
  origin = `http://127.0.0.1:${address.port}`;

  return {
    origin,
    requests,
    getDoneCalls: () => doneCalls,
    getIssuedSessionToken: () => activeSessionToken,
    getIssuedCsrfToken: () => activeCsrfToken,
    approveNow: () => {
      activeApproved = true;
    },
    close: () => new Promise<void>((resolveClose) => server.close(() => resolveClose())),
  };
}

function sqlQuote(value: string): string {
  return `'${value.replace(/'/g, "''")}'`;
}

async function seedD1Files(
  dir: string,
  settings: BackupSettings,
  assets: Map<string, Uint8Array>,
  encryptionKey: string,
  extra?: {
    includeStagedAsset?: boolean;
    includeLegacyProfilePreferences?: boolean;
    extraPrefsField?: Record<string, unknown>;
    omitAssetId?: string;
  },
): Promise<{ sqlitePath: string; sqlDumpPath: string }> {
  const sqlitePath = join(dir, 'frame.sqlite');
  const db = new DatabaseSync(sqlitePath);
  const schemaSql = [
    "CREATE TABLE ramka_settings (id TEXT PRIMARY KEY CHECK (id = 'frame'), location_json TEXT NOT NULL, revision INTEGER NOT NULL DEFAULT 0, preferences_json TEXT, native_json TEXT);",
    'CREATE TABLE ramka_snapshots (id TEXT PRIMARY KEY, cipher TEXT NOT NULL, updated_at INTEGER NOT NULL);',
    'CREATE TABLE ramka_pairings (id TEXT PRIMARY KEY, secret_hash TEXT NOT NULL, expires_at INTEGER NOT NULL, session_hash TEXT UNIQUE, comparison_code TEXT, approved_at INTEGER, revoked_at INTEGER);',
    'CREATE TABLE ramka_sessions (token_hash TEXT PRIMARY KEY, pairing_id TEXT NOT NULL UNIQUE, csrf_hash TEXT NOT NULL, expires_at INTEGER NOT NULL, revoked_at INTEGER);',
    'CREATE TABLE ramka_rate_limits (id TEXT PRIMARY KEY, window_start INTEGER NOT NULL, attempts INTEGER NOT NULL);',
    'CREATE TABLE ramka_assets (id TEXT PRIMARY KEY, cipher TEXT NOT NULL, created_at INTEGER NOT NULL);',
  ];
  for (const statement of schemaSql) db.exec(statement);

  const prefsObj: Record<string, unknown> = {
    ...(settings.members ? { members: settings.members } : {}),
    ...(settings.household ? { household: settings.household } : {}),
    display: settings.display,
    slideshowEditor: settings.slideshowEditor,
    ...(extra?.includeLegacyProfilePreferences ? { profilePreferences: { legacy: true } } : {}),
    ...extra?.extraPrefsField,
  };

  db.prepare(
    "INSERT INTO ramka_settings(id, location_json, revision, preferences_json, native_json) VALUES('frame', ?, ?, ?, ?)",
  ).run(
    JSON.stringify(settings.weatherLocation),
    settings.revision,
    JSON.stringify(prefsObj),
    settings.nativeDisplay ? JSON.stringify(settings.nativeDisplay) : null,
  );

  const key = await importAesKey(encryptionKey);
  const sqlInserts: string[] = [
    'PRAGMA defer_foreign_keys=TRUE;',
    ...schemaSql,
    `INSERT INTO "ramka_settings" VALUES('frame', ${sqlQuote(JSON.stringify(settings.weatherLocation))}, ${settings.revision}, ${sqlQuote(JSON.stringify(prefsObj))}, ${settings.nativeDisplay ? sqlQuote(JSON.stringify(settings.nativeDisplay)) : 'NULL'});`,
  ];

  const insertAsset = db.prepare('INSERT INTO ramka_assets(id, cipher, created_at) VALUES(?, ?, ?)');
  for (const [id, bytes] of assets.entries()) {
    if (extra?.omitAssetId === id) continue;
    const cipher = await encryptWorkerAsset(key, id, bytes);
    insertAsset.run(id, cipher, 1_700_000_000_000);
    sqlInserts.push(`INSERT INTO "ramka_assets" VALUES(${sqlQuote(id)}, ${sqlQuote(cipher)}, 1700000000000);`);
  }

  if (extra?.includeStagedAsset) {
    const stagedId = makeUuid(999);
    const cipher = await encryptWorkerAsset(key, stagedId, makeValidJpeg(999));
    insertAsset.run(stagedId, cipher, 1_700_000_000_123);
    sqlInserts.push(`INSERT INTO "ramka_assets" VALUES(${sqlQuote(stagedId)}, ${sqlQuote(cipher)}, 1700000000123);`);
  }

  db.close();
  const sqlDumpPath = join(dir, 'd1-export.sql');
  writeFileSync(sqlDumpPath, `${sqlInserts.join('\n')}\n`, { mode: 0o600 });
  return { sqlitePath, sqlDumpPath };
}

function buildCustomZip(
  targetPath: string,
  entries: Array<{
    name: string;
    data: Uint8Array;
    method?: 0 | 8;
    useDataDescriptor?: boolean;
    isDirectory?: boolean;
    isSymlink?: boolean;
    overrideUncompressedSize?: number;
    overrideCrc?: number;
  }>,
): string {
  const chunks: Buffer[] = [];
  const cdEntries: Buffer[] = [];
  let offset = 0;

  for (const entry of entries) {
    const nameBytes = Buffer.from(entry.name, 'utf8');
    const method = entry.method ?? (entry.isDirectory ? 0 : 8);
    const crc = entry.overrideCrc ?? (crc32(entry.data) >>> 0);
    const payload = method === 8 ? deflateRawSync(entry.data) : Buffer.from(entry.data);
    const uncompressedSize = entry.overrideUncompressedSize ?? entry.data.byteLength;
    const gpFlags = 0x0800 | (entry.useDataDescriptor ? 0x0008 : 0);

    const lfh = Buffer.alloc(30 + nameBytes.length);
    lfh.writeUInt32LE(0x04034b50, 0);
    lfh.writeUInt16LE(20, 4);
    lfh.writeUInt16LE(gpFlags, 6);
    lfh.writeUInt16LE(method, 8);
    lfh.writeUInt16LE(0, 10);
    lfh.writeUInt16LE(0x0021, 12);
    lfh.writeUInt32LE(entry.useDataDescriptor ? 0 : crc, 14);
    lfh.writeUInt32LE(entry.useDataDescriptor ? 0 : payload.byteLength, 18);
    lfh.writeUInt32LE(entry.useDataDescriptor ? 0 : uncompressedSize, 22);
    lfh.writeUInt16LE(nameBytes.length, 26);
    lfh.writeUInt16LE(0, 28);
    nameBytes.copy(lfh, 30);

    const localOffset = offset;
    chunks.push(lfh, payload);
    offset += lfh.byteLength + payload.byteLength;

    if (entry.useDataDescriptor) {
      const dd = Buffer.alloc(16);
      dd.writeUInt32LE(0x08074b50, 0);
      dd.writeUInt32LE(crc, 4);
      dd.writeUInt32LE(payload.byteLength, 8);
      dd.writeUInt32LE(uncompressedSize, 12);
      chunks.push(dd);
      offset += dd.byteLength;
    }

    const unixMode = entry.isSymlink ? 0o120777 : entry.isDirectory ? 0o040755 : 0o100644;
    const cd = Buffer.alloc(46 + nameBytes.length);
    cd.writeUInt32LE(0x02014b50, 0);
    cd.writeUInt16LE((3 << 8) | 20, 4);
    cd.writeUInt16LE(20, 6);
    cd.writeUInt16LE(gpFlags, 8);
    cd.writeUInt16LE(method, 10);
    cd.writeUInt16LE(0, 12);
    cd.writeUInt16LE(0x0021, 14);
    cd.writeUInt32LE(crc, 16);
    cd.writeUInt32LE(payload.byteLength, 20);
    cd.writeUInt32LE(uncompressedSize, 24);
    cd.writeUInt16LE(nameBytes.length, 28);
    cd.writeUInt16LE(0, 30);
    cd.writeUInt16LE(0, 32);
    cd.writeUInt16LE(0, 34);
    cd.writeUInt16LE(0, 36);
    cd.writeUInt32LE((unixMode << 16) >>> 0, 38);
    cd.writeUInt32LE(localOffset, 42);
    nameBytes.copy(cd, 46);
    cdEntries.push(cd);
  }

  const cdOffset = offset;
  let cdSize = 0;
  for (const cd of cdEntries) {
    chunks.push(cd);
    cdSize += cd.byteLength;
  }

  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(0, 4);
  eocd.writeUInt16LE(0, 6);
  eocd.writeUInt16LE(cdEntries.length, 8);
  eocd.writeUInt16LE(cdEntries.length, 10);
  eocd.writeUInt32LE(cdSize, 12);
  eocd.writeUInt32LE(cdOffset, 16);
  eocd.writeUInt16LE(0, 20);
  chunks.push(eocd);

  writeFileSync(targetPath, Buffer.concat(chunks), { mode: 0o600 });
  return targetPath;
}

function runCliWithStdin(
  cliPath: string,
  args: string[],
  stdinText: string,
  env: NodeJS.ProcessEnv = process.env,
): Promise<{ code: number; stdout: string; stderr: string }> {
  return new Promise((resolveRun, rejectRun) => {
    const child = spawn(process.execPath, [cliPath, ...args], { env, stdio: ['pipe', 'pipe', 'pipe'] });
    let stdout = '';
    let stderr = '';
    child.stdout.setEncoding('utf8');
    child.stderr.setEncoding('utf8');
    child.stdout.on('data', (chunk: string) => {
      stdout += chunk;
    });
    child.stderr.on('data', (chunk: string) => {
      stderr += chunk;
    });
    child.on('error', rejectRun);
    child.on('close', (code) => {
      resolveRun({ code: code ?? 1, stdout, stderr });
    });
    child.stdin.end(stdinText);
  });
}

describe('One-time CLI owner pairing handshake', () => {
  it('claims Worker QR link, displays comparison code, waits for frame approval, exports via GET-only, and revokes session', async () => {
    const ids = { sourceA: makeUuid(1), sourceB: makeUuid(2), slideA: makeUuid(3), slideB: makeUuid(4) };
    const settings = makeRichSettings(ids);
    const assets = new Map<string, Uint8Array>([
      [ids.sourceA, makeValidJpeg(1, 1600, 1200)],
      [ids.sourceB, makeValidJpeg(2, 1200, 1600)],
      [ids.slideA, makeValidJpeg(3, 1920, 1080)],
      [ids.slideB, makeValidJpeg(4, 1920, 1080)],
    ]);
    const pairId = randomBytes(16).toString('base64url');
    const pairSecret = randomBytes(32).toString('base64url');
    const mock = await startMockWorker({
      settings,
      assets,
      pairing: { id: pairId, secret: pairSecret, comparisonCode: '482913', approveAfterPolls: 2 },
    });

    try {
      const setupUrl = `${mock.origin}/ramka/setup#pair=${pairId}.${pairSecret}`;
      let seenCode = '';
      const paired = await pairWithWorker({
        pairUrl: setupUrl,
        expectedOrigin: mock.origin,
        allowInsecureLocalhost: true,
        pollIntervalMs: 10,
        onComparisonCode(code) {
          seenCode = code;
        },
      });
      expect(seenCode).toBe('482913');
      expect(paired.origin).toBe(mock.origin);

      const extracted = await extractFromWorkerHttp({
        origin: paired.origin,
        secret: paired.sessionToken,
        sourceLabel: 'http-pair',
        allowInsecureLocalhost: true,
      });
      const closed = await paired.close();
      expect(closed.revoked).toBe(true);
      expect(mock.getDoneCalls()).toBe(1);
      expect(extracted.stats.assetCount).toBe(4);
      expect(extracted.stats.source).toBe('http-pair');

      const postPaths = mock.requests.filter((r) => r.method === 'POST').map((r) => r.path);
      expect(postPaths).toEqual(['/ramka/api/pair/claim', '/ramka/api/pair/done']);
      const dataRequests = mock.requests.filter((r) => r.path.startsWith('/ramka/api/settings'));
      expect(dataRequests.every((r) => r.method === 'GET')).toBe(true);
    } finally {
      await mock.close();
    }
  });

  it('rejects bad QR links, origin mismatches, unavailable links, frame rejection, and revokes on timeout', async () => {
    const pairId = randomBytes(16).toString('base64url');
    const pairSecret = randomBytes(32).toString('base64url');

    expect(() =>
      parsePairSetupUrl(`https://frame.example.org/ramka/setup#pair=${pairId}.${pairSecret}`, {
        expectedOrigin: 'https://other.example.org',
      }),
    ).toThrow(/origin/i);

    let badError = '';
    try {
      parsePairSetupUrl(`https://frame.example.org/wrong#pair=${pairId}.${pairSecret}`);
    } catch (error) {
      badError = (error as Error).message;
    }
    expect(badError).not.toContain(pairSecret);

    const ids = { sourceA: makeUuid(5), sourceB: makeUuid(6), slideA: makeUuid(7), slideB: makeUuid(8) };
    const settings = makeRichSettings(ids);

    const mock409 = await startMockWorker({
      settings,
      assets: new Map(),
      pairing: { id: pairId, secret: pairSecret, comparisonCode: '111222', claimStatus: 409 },
    });
    try {
      await expect(
        pairWithWorker({
          pairUrl: `${mock409.origin}/ramka/setup#pair=${pairId}.${pairSecret}`,
          allowInsecureLocalhost: true,
          pollIntervalMs: 10,
        }),
      ).rejects.toMatchObject({ code: 'pairing_unavailable' });
    } finally {
      await mock409.close();
    }

    const mockReject = await startMockWorker({
      settings,
      assets: new Map(),
      pairing: { id: pairId, secret: pairSecret, comparisonCode: '333444', rejectOnPoll: true },
    });
    try {
      await expect(
        pairWithWorker({
          pairUrl: `${mockReject.origin}/ramka/setup#pair=${pairId}.${pairSecret}`,
          allowInsecureLocalhost: true,
          pollIntervalMs: 10,
        }),
      ).rejects.toMatchObject({ code: 'pairing_rejected_or_expired' });
    } finally {
      await mockReject.close();
    }

    const mockTimeout = await startMockWorker({
      settings,
      assets: new Map(),
      pairing: { id: pairId, secret: pairSecret, comparisonCode: '555666', approveAfterPolls: 999 },
    });
    try {
      await expect(
        pairWithWorker({
          pairUrl: `${mockTimeout.origin}/ramka/setup#pair=${pairId}.${pairSecret}`,
          allowInsecureLocalhost: true,
          pollIntervalMs: 15,
          approvalTimeoutMs: 40,
        }),
      ).rejects.toMatchObject({ code: 'pairing_timeout' });
      expect(mockTimeout.getDoneCalls()).toBe(1);
    } finally {
      await mockTimeout.close();
    }
  });
});

describe('HTTP GET-only Worker migration (non-interactive session)', () => {
  it('exports full settings, notes, location, slideshowEditor sources and playback strictly via GET and writes a verified 0600 ZIP', async () => {
    const ids = { sourceA: makeUuid(10), sourceB: makeUuid(11), slideA: makeUuid(12), slideB: makeUuid(13) };
    const settings = makeRichSettings(ids);
    const assets = new Map<string, Uint8Array>([
      [ids.sourceA, makeValidJpeg(10, 1600, 1200)],
      [ids.sourceB, makeValidJpeg(11, 1200, 1600, { progressive: true, includeRestartMarker: true })],
      [ids.slideA, makeValidJpeg(12, 1920, 1080)],
      [ids.slideB, makeValidJpeg(13, 1920, 1080)],
    ]);
    const sessionToken = randomBytes(32).toString('base64url');
    const mock = await startMockWorker({ sessionToken, settings, assets });
    try {
      const extracted = await extractFromWorkerHttp({
        origin: mock.origin,
        secret: `__Host-ramka-settings=${sessionToken}`,
        allowInsecureLocalhost: true,
      });

      expect(mock.requests.length).toBe(6);
      expect(mock.requests.every((entry) => entry.method === 'GET')).toBe(true);
      expect(extracted.stats.revision).toBe(7);
      expect(extracted.stats.assetCount).toBe(4);

      const dir = makeTempDir();
      const outZip = join(dir, 'backup.zip');
      const written = writeBackupArchive(outZip, extracted.settings, extracted.assets);

      expect(statSync(outZip).mode & 0o777).toBe(0o600);
      expect(written.report.ok).toBe(true);
      expect(written.report.slideshowEditorPresent).toBe(true);

      const { entries } = readBackupZip(outZip);
      const manifest = JSON.parse(new TextDecoder().decode(entries.get('manifest.json')!)) as {
        version: number;
        files: Record<string, string>;
      };
      expect(manifest.version).toBe(1);
      expect(Object.keys(manifest.files).sort()).toEqual([
        `assets/${ids.sourceA}.jpg`,
        `assets/${ids.sourceB}.jpg`,
        `assets/${ids.slideA}.jpg`,
        `assets/${ids.slideB}.jpg`,
        'settings.json',
      ]);
      for (const [path, hash] of Object.entries(manifest.files)) {
        expect(hash).toBe(sha256Hex(entries.get(path)!));
      }
    } finally {
      await mock.close();
    }
  });

  it('preserves retained slideshowEditor sources and slides even when active background is palette or single image', async () => {
    const ids = { sourceA: makeUuid(15), sourceB: makeUuid(16), slideA: makeUuid(17), slideB: makeUuid(18) };
    const activeImage = makeUuid(19);
    const base = makeRichSettings(ids);

    for (const bg of [
      { kind: 'palette' as const, palette: 'dark' as const },
      { kind: 'image' as const, assetId: activeImage },
    ]) {
      const settings: BackupSettings = {
        ...base,
        display: {
          ...base.display,
          screensaver: { ...base.display.screensaver, background: bg },
        },
      };
      const assets = new Map<string, Uint8Array>([
        [ids.sourceA, makeValidJpeg(15)],
        [ids.sourceB, makeValidJpeg(16)],
        [ids.slideA, makeValidJpeg(17)],
        [ids.slideB, makeValidJpeg(18)],
        ...(bg.kind === 'image' ? [[activeImage, makeValidJpeg(19)] as const] : []),
      ]);
      const sessionToken = randomBytes(32).toString('base64url');
      const mock = await startMockWorker({ sessionToken, settings, assets });
      try {
        const extracted = await extractFromWorkerHttp({
          origin: mock.origin,
          secret: sessionToken,
          allowInsecureLocalhost: true,
        });
        expect([...extracted.assets.keys()].sort()).toEqual([...assets.keys()].sort());
      } finally {
        await mock.close();
      }
    }
  });

  it('aborts on revision change, missing/corrupt assets, missing slideshowEditor, unknown settings keys, and memory budget overflow', async () => {
    const ids = { sourceA: makeUuid(20), sourceB: makeUuid(21), slideA: makeUuid(22), slideB: makeUuid(23) };
    const settings = makeRichSettings(ids);
    const fullAssets = new Map<string, Uint8Array>([
      [ids.sourceA, makeValidJpeg(20)],
      [ids.sourceB, makeValidJpeg(21)],
      [ids.slideA, makeValidJpeg(22)],
      [ids.slideB, makeValidJpeg(23)],
    ]);
    const sessionToken = randomBytes(32).toString('base64url');

    const mockBump = await startMockWorker({
      sessionToken,
      settings,
      assets: fullAssets,
      bumpRevisionAfterFirstSettingsGet: true,
    });
    try {
      await expect(
        extractFromWorkerHttp({ origin: mockBump.origin, secret: sessionToken, allowInsecureLocalhost: true }),
      ).rejects.toMatchObject({ code: 'revision_changed' });
    } finally {
      await mockBump.close();
    }

    const missingAssets = new Map(fullAssets);
    missingAssets.delete(ids.sourceB);
    const mockMissing = await startMockWorker({ sessionToken, settings, assets: missingAssets });
    try {
      await expect(
        extractFromWorkerHttp({ origin: mockMissing.origin, secret: sessionToken, allowInsecureLocalhost: true }),
      ).rejects.toMatchObject({ code: 'asset_missing' });
    } finally {
      await mockMissing.close();
    }

    const mockCorrupt = await startMockWorker({ sessionToken, settings, assets: fullAssets, corruptAssetId: ids.slideA });
    try {
      await expect(
        extractFromWorkerHttp({ origin: mockCorrupt.origin, secret: sessionToken, allowInsecureLocalhost: true }),
      ).rejects.toMatchObject({ code: 'invalid_image' });
    } finally {
      await mockCorrupt.close();
    }

    const mockIncomplete = await startMockWorker({ sessionToken, settings, assets: fullAssets, omitSlideshowEditor: true });
    try {
      await expect(
        extractFromWorkerHttp({ origin: mockIncomplete.origin, secret: sessionToken, allowInsecureLocalhost: true }),
      ).rejects.toMatchObject({ code: 'missing_slideshow_editor' });
    } finally {
      await mockIncomplete.close();
    }

    const mockUnknownKey = await startMockWorker({
      sessionToken,
      settings,
      assets: fullAssets,
      extraSettingsField: { undocumentedSetting: 'must-not-be-silently-dropped' },
    });
    try {
      await expect(
        extractFromWorkerHttp({ origin: mockUnknownKey.origin, secret: sessionToken, allowInsecureLocalhost: true }),
      ).rejects.toMatchObject({ code: 'invalid_settings_schema' });
    } finally {
      await mockUnknownKey.close();
    }

    const mockMem = await startMockWorker({ sessionToken, settings, assets: fullAssets });
    try {
      await expect(
        extractFromWorkerHttp({
          origin: mockMem.origin,
          secret: sessionToken,
          allowInsecureLocalhost: true,
          maxMemoryBytes: 30,
        }),
      ).rejects.toMatchObject({ code: 'memory_limit_exceeded' });

      const streamedIds: string[] = [];
      const streamed = await extractFromWorkerHttp({
        origin: mockMem.origin,
        secret: sessionToken,
        allowInsecureLocalhost: true,
        maxMemoryBytes: 30,
        onAsset: (id) => streamedIds.push(id),
      });
      expect(streamed.assets.size).toBe(0);
      expect(streamedIds.sort()).toEqual([...fullAssets.keys()].sort());
    } finally {
      await mockMem.close();
    }
  });

  it('refuses insecure non-localhost HTTP origins and unapproved sessions', async () => {
    const token = randomBytes(32).toString('base64url');
    await expect(
      extractFromWorkerHttp({ origin: 'http://frame.example.com', secret: token, allowInsecureLocalhost: true }),
    ).rejects.toMatchObject({ code: 'insecure_origin' });

    const ids = { sourceA: makeUuid(45), sourceB: makeUuid(46), slideA: makeUuid(47), slideB: makeUuid(48) };
    const mock = await startMockWorker({
      sessionToken: token,
      settings: makeRichSettings(ids),
      assets: new Map(),
      sessionApproved: false,
    });
    try {
      await expect(
        extractFromWorkerHttp({ origin: mock.origin, secret: token, allowInsecureLocalhost: true }),
      ).rejects.toMatchObject({ code: 'approval_required' });
    } finally {
      await mock.close();
    }
  });
});

describe('D1 local export (.sql dump and .sqlite) and HTTP parity', () => {
  it('decrypts D1 exports identically to HTTP session exports and rejects unknown settings keys without silent drops', async () => {
    const dir = makeTempDir();
    const ids = { sourceA: makeUuid(50), sourceB: makeUuid(51), slideA: makeUuid(52), slideB: makeUuid(53) };
    const settings = makeRichSettings(ids);
    const assets = new Map<string, Uint8Array>([
      [ids.sourceA, makeValidJpeg(50)],
      [ids.sourceB, makeValidJpeg(51)],
      [ids.slideA, makeValidJpeg(52)],
      [ids.slideB, makeValidJpeg(53)],
    ]);
    const encryptionKey = randomBytes(32).toString('base64url');
    const { sqlitePath, sqlDumpPath } = await seedD1Files(dir, settings, assets, encryptionKey, {
      includeStagedAsset: true,
      includeLegacyProfilePreferences: true,
    });

    const fromSql = await extractFromD1Export({ inputPath: sqlDumpPath, encryptionKey });
    const fromSqlite = await extractFromD1Export({ inputPath: sqlitePath, encryptionKey });

    expect(fromSql.stats.source).toBe('d1-sql');
    expect(fromSqlite.stats.source).toBe('d1-sqlite');
    expect(fromSql.stats.ignoredStagedAssets).toBe(1);
    expect(fromSql.warnings.some((warning) => warning.includes('profilePreferences'))).toBe(true);
    expect(fromSql.warnings.some((warning) => warning.includes('unreferenced staged'))).toBe(true);

    const unknownDir = makeTempDir();
    const { sqlDumpPath: unknownDump } = await seedD1Files(unknownDir, settings, assets, encryptionKey, {
      extraPrefsField: { futureSetting: { enabled: true } },
    });
    await expect(extractFromD1Export({ inputPath: unknownDump, encryptionKey })).rejects.toThrow();

    const sessionToken = randomBytes(32).toString('base64url');
    const mock = await startMockWorker({ sessionToken, settings, assets });
    try {
      const fromHttp = await extractFromWorkerHttp({
        origin: mock.origin,
        secret: sessionToken,
        allowInsecureLocalhost: true,
      });

      const httpZip = join(dir, 'http.zip');
      const sqlZip = join(dir, 'sql.zip');
      const sqliteZip = join(dir, 'sqlite.zip');
      const httpWritten = writeBackupArchive(httpZip, fromHttp.settings, fromHttp.assets);
      const sqlWritten = writeBackupArchive(sqlZip, fromSql.settings, fromSql.assets);
      const sqliteWritten = writeBackupArchive(sqliteZip, fromSqlite.settings, fromSqlite.assets);

      expect(sqlWritten.manifest).toEqual(httpWritten.manifest);
      expect(sqliteWritten.manifest).toEqual(httpWritten.manifest);
      expect(compareBackupArchives(httpZip, sqlZip).identical).toBe(true);
      expect(compareBackupArchives(httpZip, sqliteZip).identical).toBe(true);
    } finally {
      await mock.close();
    }
  });

  it('fails closed on missing key, wrong key, missing asset row, or oversized SQL dump, and exports empty revision-0 DB without a key', async () => {
    const dir = makeTempDir();
    const ids = { sourceA: makeUuid(60), sourceB: makeUuid(61), slideA: makeUuid(62), slideB: makeUuid(63) };
    const settings = makeRichSettings(ids);
    const assets = new Map<string, Uint8Array>([
      [ids.sourceA, makeValidJpeg(60)],
      [ids.sourceB, makeValidJpeg(61)],
      [ids.slideA, makeValidJpeg(62)],
      [ids.slideB, makeValidJpeg(63)],
    ]);
    const encryptionKey = randomBytes(32).toString('base64url');
    const wrongKey = randomBytes(32).toString('base64url');
    const { sqlDumpPath } = await seedD1Files(dir, settings, assets, encryptionKey);

    await expect(extractFromD1Export({ inputPath: sqlDumpPath })).rejects.toMatchObject({
      code: 'encryption_key_required',
    });
    await expect(extractFromD1Export({ inputPath: sqlDumpPath, encryptionKey: wrongKey })).rejects.toMatchObject({
      code: 'asset_decrypt_failed',
    });
    await expect(
      extractFromD1Export({ inputPath: sqlDumpPath, encryptionKey, maxSqlDumpBytes: 100 }),
    ).rejects.toMatchObject({ code: 'd1_dump_too_large' });

    const missingDir = makeTempDir();
    const { sqlDumpPath: missingDump } = await seedD1Files(missingDir, settings, assets, encryptionKey, {
      omitAssetId: ids.sourceB,
    });
    await expect(extractFromD1Export({ inputPath: missingDump, encryptionKey })).rejects.toMatchObject({
      code: 'asset_missing',
    });

    const emptyDump = join(dir, 'empty.sql');
    writeFileSync(
      emptyDump,
      "CREATE TABLE ramka_settings (id TEXT PRIMARY KEY CHECK (id = 'frame'), location_json TEXT NOT NULL, revision INTEGER NOT NULL DEFAULT 0, preferences_json TEXT, native_json TEXT);\nCREATE TABLE ramka_assets (id TEXT PRIMARY KEY, cipher TEXT NOT NULL, created_at INTEGER NOT NULL);\n",
    );
    const emptyResult = await extractFromD1Export({ inputPath: emptyDump });
    expect(emptyResult.settings.revision).toBe(0);
    expect(emptyResult.assets.size).toBe(0);
  });
});

describe('Large Android re-export (>200 photos/slides, >400 files), Local*.java compatibility, and safety checks', () => {
  it('verifies and compares a 260-photo / 260-slide (520-asset) gallery including Android ZipOutputStream data descriptors and manifest-last layout', () => {
    const dir = makeTempDir();
    const count = 260;
    const sourceAssetIds: string[] = [];
    const slideAssetIds: string[] = [];
    const slides: NonNullable<BackupSettings['slideshowEditor']>['slides'] = [];
    const assets = new Map<string, Uint8Array>();

    for (let i = 0; i < count; i++) {
      const srcId = makeUuid(1000 + i);
      const slideId = makeUuid(2000 + i);
      sourceAssetIds.push(srcId);
      slideAssetIds.push(slideId);
      slides.push({
        sources: [i],
        assetId: slideId,
        fit: i % 2 === 0 ? 'contain' : 'cover',
        background: i % 2 === 0 ? 'blur' : 'black',
      });
      assets.set(srcId, makeValidJpeg(1000 + i, 1280, 800, { progressive: i % 5 === 0 }));
      assets.set(slideId, makeValidJpeg(2000 + i, 1920, 1080, { includeRestartMarker: i % 7 === 0 }));
    }

    const largeSettings: BackupSettings = {
      schemaVersion: 2,
      revision: 42,
      weatherLocation: {
        label: 'Kraków, Poland',
        latitude: 50.0647,
        longitude: 19.945,
        timezone: 'Europe/Warsaw',
      },
      members: ['Anna', 'Piotr'],
      household: { language: 'en', shortcuts: ['Dinner', 'Keys', 'Walk', 'Hello!'] },
      display: {
        sleep: { enabled: true, startMinute: 1320, endMinute: 420, timezone: 'Europe/Warsaw' },
        screensaver: {
          enabled: true,
          idleMinutes: 3,
          background: {
            kind: 'slideshow',
            assetIds: slideAssetIds,
            intervalSeconds: 20,
            fit: 'cover',
            transition: { kind: 'fade', durationMs: 700 },
          },
          clock: { x: 20, y: 80, scale: 1, color: 'light', showDate: true },
          winterTheme: 'auto',
          note: null,
        },
      },
      slideshowEditor: {
        renderVersion: 2,
        sourceAssetIds,
        slides,
      },
      nativeDisplay: { appliedRevision: 42, acknowledgedAt: null, errorCode: null },
      sessionExpiresAt: null,
    };

    const originalZip = join(dir, 'large-original.zip');
    const written = writeBackupArchive(originalZip, largeSettings, assets);
    expect(written.report.ok).toBe(true);
    expect(written.report.assetCount).toBe(520);
    expect(written.report.editorSourceCount).toBe(260);
    expect(written.report.editorSlideCount).toBe(260);
    expect(written.report.manifestFilesCount).toBe(521);

    // Simulate Android LocalBackupArchive.writeZip: unsorted minified settings.json first,
    // assets/ directory entry, data-descriptor deflated entries, and manifest.json written LAST.
    const androidSettingsJson = Buffer.from(
      JSON.stringify({
        display: largeSettings.display,
        revision: largeSettings.revision,
        weatherLocation: largeSettings.weatherLocation,
        schemaVersion: 2,
        members: largeSettings.members,
        household: largeSettings.household,
        slideshowEditor: largeSettings.slideshowEditor,
        nativeDisplay: { appliedRevision: null, acknowledgedAt: null, errorCode: null },
        sessionExpiresAt: null,
      }),
    );
    const manifestFiles: Record<string, string> = {
      'settings.json': sha256Hex(androidSettingsJson),
    };
    const androidEntries: Parameters<typeof buildCustomZip>[1] = [
      { name: 'settings.json', data: androidSettingsJson, method: 8, useDataDescriptor: true },
      { name: 'assets/', data: new Uint8Array(0), method: 0, isDirectory: true },
    ];
    for (const id of [...assets.keys()].sort()) {
      const bytes = assets.get(id)!;
      const rel = `assets/${id}.jpg`;
      manifestFiles[rel] = sha256Hex(bytes);
      androidEntries.push({ name: rel, data: bytes, method: 8, useDataDescriptor: true });
    }
    androidEntries.push({
      name: 'manifest.json',
      data: Buffer.from(JSON.stringify({ version: 1, files: manifestFiles })),
      method: 8,
      useDataDescriptor: true,
    });

    const androidZip = buildCustomZip(join(dir, 'android-reexport-520.zip'), androidEntries);
    const androidReport = verifyBackupArchive(androidZip);
    expect(androidReport.ok).toBe(true);
    expect(androidReport.assetCount).toBe(520);

    const compared = compareBackupArchives(originalZip, androidZip);
    expect(compared.identical).toBe(true);
    expect(compared.differences).toEqual([]);
    expect(compared.warnings.some((w) => w.includes('nativeDisplay'))).toBe(true);

    // Interoperability check with system unzip -t when available.
    try {
      execFileSync('unzip', ['-tq', originalZip], { stdio: 'ignore' });
    } catch (error) {
      if ((error as NodeJS.ErrnoException).code !== 'ENOENT') {
        throw error;
      }
    }
  });

  it('enforces overwrite protection and disk-space reserve safety', () => {
    const dir = makeTempDir();
    const outZip = join(dir, 'existing.zip');
    writeFileSync(outZip, 'keep-existing-content', { mode: 0o600 });

    const ids = { sourceA: makeUuid(70), sourceB: makeUuid(71), slideA: makeUuid(72), slideB: makeUuid(73) };
    const settings = makeRichSettings(ids);
    const assets = new Map<string, Uint8Array>([
      [ids.sourceA, makeValidJpeg(70)],
      [ids.sourceB, makeValidJpeg(71)],
      [ids.slideA, makeValidJpeg(72)],
      [ids.slideB, makeValidJpeg(73)],
    ]);

    expect(() => writeBackupArchive(outZip, settings, assets)).toThrow(MigrationError);
    expect(readFileSync(outZip, 'utf8')).toBe('keep-existing-content');

    const tightZip = join(dir, 'tight-disk.zip');
    expect(() =>
      writeBackupArchive(tightZip, settings, assets, { reserveBytes: Number.MAX_SAFE_INTEGER }),
    ).toThrow(/Insufficient disk space/);
    expect(existsSync(tightZip)).toBe(false);

    writeBackupArchive(outZip, settings, assets, { force: true });
    expect(statSync(outZip).mode & 0o777).toBe(0o600);
    expect(verifyBackupArchive(outZip).ok).toBe(true);
  });

  it('detects tampered files, CRC corruption, missing/orphan assets, missing slideshowEditor, unknown keys, symlinks, duplicates, path traversal, and ZIP bombs', () => {
    const dir = makeTempDir();
    const ids = { sourceA: makeUuid(80), sourceB: makeUuid(81), slideA: makeUuid(82), slideB: makeUuid(83) };
    const settings = makeRichSettings(ids);
    const assets = new Map<string, Uint8Array>([
      [ids.sourceA, makeValidJpeg(80)],
      [ids.sourceB, makeValidJpeg(81)],
      [ids.slideA, makeValidJpeg(82)],
      [ids.slideB, makeValidJpeg(83)],
    ]);
    const validZip = join(dir, 'valid.zip');
    writeBackupArchive(validZip, settings, assets);
    const baseEntries = readBackupZip(validZip).entries;
    const baseManifest = JSON.parse(new TextDecoder().decode(baseEntries.get('manifest.json')!)) as {
      version: number;
      files: Record<string, string>;
    };

    const toList = (files: Record<string, Uint8Array | string>) =>
      Object.entries(files).map(([name, val]) => ({
        name,
        data: typeof val === 'string' ? Buffer.from(val) : val,
      }));
    const baseMap: Record<string, Uint8Array> = Object.fromEntries(baseEntries.entries());

    expect(verifyBackupArchive(validZip).noteHasDrawing).toBe(true);
    const original = JSON.parse(Buffer.from(baseMap['settings.json']).toString());
    const note = original.display.screensaver.note;
    expect(note.drawing).toEqual(settings.display.screensaver.note?.drawing);
    const png = Buffer.from(note.drawing.split(',')[1], 'base64');
    const withRows = (rows: number[]) => {
      const data = deflateSync(Buffer.from(rows));
      const chunk = Buffer.alloc(data.length + 12);
      chunk.writeUInt32BE(data.length);
      chunk.write('IDAT', 4);
      data.copy(chunk, 8);
      chunk.writeUInt32BE(crc32(chunk.subarray(4, -4)), chunk.length - 4);
      return Buffer.concat([png.subarray(0, 33), chunk, png.subarray(-12)]).toString('base64');
    };
    const damaged = Buffer.from(png);
    damaged[42] ^= 1;
    const corruptCrc = damaged.toString('base64');
    damaged.writeUInt32BE(crc32(damaged.subarray(37, -16)), damaged.length - 16);
    for (const payload of [
      'AAAA', corruptCrc, damaged.toString('base64'), png.toString('base64') + '!',
      withRows([5, 0, 0]), withRows([0, 0]), withRows([0, 0, 0, 0]),
    ]) {
      note.drawing = 'data:image/png;base64,' + payload;
      const bytes = Buffer.from(JSON.stringify(original));
      const badDrawing = buildCustomZip(join(dir, 'bad-drawing.zip'), toList({
        ...baseMap,
        'settings.json': bytes,
        'manifest.json': JSON.stringify({
          version: 1,
          files: { ...baseManifest.files, 'settings.json': sha256Hex(bytes) },
        }),
      }));
      expect(() => verifyBackupArchive(badDrawing)).toThrow(/schema validation/);
    }

    const manifest = JSON.stringify(baseManifest);
    const limit = 8 * 1024 * 1024;
    for (const size of [limit, limit + 1]) {
      const padded = buildCustomZip(
        join(dir, `manifest-${size}.zip`),
        toList({ ...baseMap, 'manifest.json': manifest.padEnd(size) }),
      );
      if (size === limit) expect(verifyBackupArchive(padded).manifestFilesCount).toBe(5);
      else expect(() => verifyBackupArchive(padded)).toThrow(/manifest.json.*exceeds limit/);
    }

    const tamperedSettings = buildCustomZip(
      join(dir, 'tampered-settings.zip'),
      toList({ ...baseMap, 'settings.json': `${new TextDecoder().decode(baseMap['settings.json'])} ` }),
    );
    expect(() => verifyBackupArchive(tamperedSettings)).toThrow(/SHA-256 mismatch/);

    const badCrc = buildCustomZip(
      join(dir, 'bad-crc.zip'),
      toList(baseMap).map((e) => (e.name === 'settings.json' ? { ...e, overrideCrc: 0xdeadbeef } : e)),
    );
    expect(() => verifyBackupArchive(badCrc)).toThrow(/CRC-32 mismatch/);

    const extraZip = buildCustomZip(
      join(dir, 'extra-file.zip'),
      toList({ ...baseMap, [`assets/${makeUuid(999)}.jpg`]: makeValidJpeg(999) }),
    );
    expect(() => verifyBackupArchive(extraZip)).toThrow(/missing from manifest\.json/);

    const selfManifestZip = buildCustomZip(
      join(dir, 'self-manifest.zip'),
      toList({
        ...baseMap,
        'manifest.json': JSON.stringify({ version: 1, files: { ...baseManifest.files, 'manifest.json': '0'.repeat(64) } }),
      }),
    );
    expect(() => verifyBackupArchive(selfManifestZip)).toThrow(/must not list itself/);

    const missingAssetMap = { ...baseMap };
    delete missingAssetMap[`assets/${ids.sourceB}.jpg`];
    const missingManifestFiles = { ...baseManifest.files };
    delete missingManifestFiles[`assets/${ids.sourceB}.jpg`];
    const missingAssetZip = buildCustomZip(
      join(dir, 'missing-asset.zip'),
      toList({ ...missingAssetMap, 'manifest.json': JSON.stringify({ version: 1, files: missingManifestFiles }) }),
    );
    expect(() => verifyBackupArchive(missingAssetZip)).toThrow(/missing from backup ZIP/);

    const noEditorSettings = { ...settings } as Record<string, unknown>;
    delete noEditorSettings.slideshowEditor;
    const noEditorBytes = Buffer.from(JSON.stringify(noEditorSettings));
    const noEditorZip = buildCustomZip(
      join(dir, 'no-editor.zip'),
      toList({
        ...baseMap,
        'settings.json': noEditorBytes,
        'manifest.json': JSON.stringify({
          version: 1,
          files: { ...baseManifest.files, 'settings.json': sha256Hex(noEditorBytes) },
        }),
      }),
    );
    expect(() => verifyBackupArchive(noEditorZip)).toThrow(/schema validation/);

    const extraKeyBytes = Buffer.from(JSON.stringify({ ...settings, extraUnknownField: true }));
    const extraKeyZip = buildCustomZip(
      join(dir, 'extra-key.zip'),
      toList({
        ...baseMap,
        'settings.json': extraKeyBytes,
        'manifest.json': JSON.stringify({
          version: 1,
          files: { ...baseManifest.files, 'settings.json': sha256Hex(extraKeyBytes) },
        }),
      }),
    );
    expect(() => verifyBackupArchive(extraKeyZip)).toThrow(/schema validation/);

    const symlinkZip = buildCustomZip(join(dir, 'symlink.zip'), [
      ...toList(baseMap),
      { name: `assets/${makeUuid(998)}.jpg`, data: Buffer.from('/etc/passwd'), isSymlink: true },
    ]);
    expect(() => verifyBackupArchive(symlinkZip)).toThrow(/Symlink entry/);

    const duplicateZip = buildCustomZip(join(dir, 'duplicate.zip'), [
      ...toList(baseMap),
      { name: 'settings.json', data: baseMap['settings.json'] },
    ]);
    expect(() => verifyBackupArchive(duplicateZip)).toThrow(/Duplicate ZIP entry/);

    const traversalZip = buildCustomZip(join(dir, 'traversal.zip'), [
      { name: '../evil.txt', data: Buffer.from('boom') },
    ]);
    expect(() => verifyBackupArchive(traversalZip)).toThrow(/Disallowed archive entry path/);

    // Lying ZIP bomb: claims uncompressed size 100 bytes in CD, actually inflates to >1 MiB.
    const bombPayload = Buffer.alloc(1_200_000, 0x41);
    const bombZip = buildCustomZip(join(dir, 'bomb.zip'), [
      { name: 'settings.json', data: baseMap['settings.json'], method: 8 },
      { name: 'manifest.json', data: baseMap['manifest.json'], method: 8 },
      { name: `assets/${ids.sourceA}.jpg`, data: bombPayload, method: 8, overrideUncompressedSize: 100 },
      { name: `assets/${ids.sourceB}.jpg`, data: baseMap[`assets/${ids.sourceB}.jpg`], method: 0 },
      { name: `assets/${ids.slideA}.jpg`, data: baseMap[`assets/${ids.slideA}.jpg`], method: 0 },
      { name: `assets/${ids.slideB}.jpg`, data: baseMap[`assets/${ids.slideB}.jpg`], method: 0 },
    ]);
    expect(() => verifyBackupArchive(bombZip)).toThrow(/exceeds limit/);
  });

  it('compares original backup against re-exported backup and detects byte, revision, and note diffs', () => {
    const dir = makeTempDir();
    const ids = { sourceA: makeUuid(90), sourceB: makeUuid(91), slideA: makeUuid(92), slideB: makeUuid(93) };
    const settings = makeRichSettings(ids);
    const assets = new Map<string, Uint8Array>([
      [ids.sourceA, makeValidJpeg(90)],
      [ids.sourceB, makeValidJpeg(91)],
      [ids.slideA, makeValidJpeg(92)],
      [ids.slideB, makeValidJpeg(93)],
    ]);

    const originalZip = join(dir, 'original.zip');
    writeBackupArchive(originalZip, settings, assets);

    const recompressedAssets = new Map(assets);
    recompressedAssets.set(ids.sourceA, makeValidJpeg(900));
    const recompressedZip = join(dir, 'recompressed.zip');
    writeBackupArchive(recompressedZip, settings, recompressedAssets);
    const diffAsset = compareBackupArchives(originalZip, recompressedZip);
    expect(diffAsset.identical).toBe(false);
    expect(diffAsset.differences.some((line) => line.includes(`assets/${ids.sourceA}.jpg`))).toBe(true);

    const bumpedZip = join(dir, 'bumped.zip');
    writeBackupArchive(bumpedZip, { ...settings, revision: settings.revision + 1 }, assets);
    expect(compareBackupArchives(originalZip, bumpedZip).identical).toBe(false);
    const allowedBump = compareBackupArchives(originalZip, bumpedZip, { allowRevisionBump: true });
    expect(allowedBump.identical).toBe(true);
    expect(allowedBump.warnings.some((warning) => warning.includes('Revision increased'))).toBe(true);

    const alteredNoteZip = join(dir, 'altered-note.zip');
    writeBackupArchive(
      alteredNoteZip,
      {
        ...settings,
        display: {
          ...settings.display,
          screensaver: {
            ...settings.display.screensaver,
            note: { text: 'Updated note', expiresAt: null },
          },
        },
      },
      assets,
    );
    const diffNote = compareBackupArchives(originalZip, alteredNoteZip);
    expect(diffNote.identical).toBe(false);
    expect(diffNote.differences.some((line) => line.includes('settings.display'))).toBe(true);
  });
});

describe('Node 26 CLI end-to-end (pairing via stdin, non-interactive session, D1, verify, compare, secret non-leakage)', () => {
  const cliPath = resolve('scripts/migrate.ts');
  const execFileAsync = promisify(execFile);

  it('runs pairing export via confidential stdin without leaking QR URL, tokens, or notes', async () => {
    const dir = makeTempDir();
    const ids = { sourceA: makeUuid(100), sourceB: makeUuid(101), slideA: makeUuid(102), slideB: makeUuid(103) };
    const settings = makeRichSettings(ids);
    const assets = new Map<string, Uint8Array>([
      [ids.sourceA, makeValidJpeg(100)],
      [ids.sourceB, makeValidJpeg(101)],
      [ids.slideA, makeValidJpeg(102)],
      [ids.slideB, makeValidJpeg(103)],
    ]);
    const pairId = randomBytes(16).toString('base64url');
    const pairSecret = randomBytes(32).toString('base64url');
    const mock = await startMockWorker({
      settings,
      assets,
      pairing: { id: pairId, secret: pairSecret, comparisonCode: '739204', approveAfterPolls: 1 },
    });

    try {
      const pairOut = join(dir, 'cli-pair.zip');
      const setupUrl = `${mock.origin}/ramka/setup#pair=${pairId}.${pairSecret}`;
      const result = await runCliWithStdin(
        cliPath,
        ['export', '--mode', 'http', '--auth', 'pair', '--allow-insecure-localhost', '--out', pairOut, '--json'],
        `${setupUrl}\n`,
      );
      expect(result.code).toBe(0);
      expect(result.stderr).toContain('Pairing code: 739204');
      expect(result.stdout).not.toContain(pairId);
      expect(result.stdout).not.toContain(pairSecret);
      expect(result.stdout).not.toContain(mock.getIssuedSessionToken());
      expect(result.stdout).not.toContain(mock.getIssuedCsrfToken());
      expect(result.stdout).not.toContain('Private note must never leak');
      expect(result.stderr).not.toContain(pairId);
      expect(result.stderr).not.toContain(pairSecret);
      expect(result.stderr).not.toContain(mock.getIssuedSessionToken());
      expect(result.stderr).not.toContain(mock.getIssuedCsrfToken());
      expect(JSON.parse(result.stdout)).toMatchObject({
        ok: true,
        stats: { source: 'http-pair', revision: 7, assetCount: 4 },
      });
      expect(mock.getDoneCalls()).toBe(1);
      expect(statSync(pairOut).mode & 0o777).toBe(0o600);
    } finally {
      await mock.close();
    }
  });

  it('runs non-interactive session, D1, verify, compare and rejects raw-secret flags and incomplete device auth', async () => {
    const dir = makeTempDir();
    const ids = { sourceA: makeUuid(110), sourceB: makeUuid(111), slideA: makeUuid(112), slideB: makeUuid(113) };
    const settings = makeRichSettings(ids);
    const assets = new Map<string, Uint8Array>([
      [ids.sourceA, makeValidJpeg(110)],
      [ids.sourceB, makeValidJpeg(111)],
      [ids.slideA, makeValidJpeg(112)],
      [ids.slideB, makeValidJpeg(113)],
    ]);
    const sessionToken = randomBytes(32).toString('base64url');
    const encryptionKey = randomBytes(32).toString('base64url');
    const cookieFile = join(dir, 'session.secret');
    writeFileSync(cookieFile, `${sessionToken}\n`, { mode: 0o600 });
    const { sqlDumpPath } = await seedD1Files(dir, settings, assets, encryptionKey);

    const mock = await startMockWorker({ sessionToken, settings, assets });

    try {
      const httpOut = join(dir, 'cli-http.zip');
      const d1Out = join(dir, 'cli-d1.zip');

      const { stdout: httpStdout } = await execFileAsync(
        process.execPath,
        [
          cliPath,
          'export',
          '--mode',
          'http',
          '--origin',
          mock.origin,
          '--session-cookie-file',
          cookieFile,
          '--allow-insecure-localhost',
          '--out',
          httpOut,
        ],
        { encoding: 'utf8' },
      );
      expect(httpStdout).toContain('Backup written and verified');
      expect(httpStdout).not.toContain(sessionToken);
      expect(httpStdout).not.toContain('Private note must never leak');
      expect(mock.requests.every((r) => r.method === 'GET')).toBe(true);

      const { stdout: d1Stdout } = await execFileAsync(
        process.execPath,
        [cliPath, 'export', '--mode', 'd1', '--input', sqlDumpPath, '--out', d1Out, '--json'],
        { encoding: 'utf8', env: { ...process.env, RAMKA_ENCRYPTION_KEY: encryptionKey } },
      );
      expect(d1Stdout).not.toContain(encryptionKey);
      expect(JSON.parse(d1Stdout)).toMatchObject({ ok: true, stats: { revision: 7, assetCount: 4 } });

      const { stdout: verifyStdout } = await execFileAsync(process.execPath, [cliPath, 'verify', httpOut, '--json'], { encoding: 'utf8' });
      expect(JSON.parse(verifyStdout)).toMatchObject({ ok: true, revision: 7, assetCount: 4 });

      const { stdout: compareStdout } = await execFileAsync(process.execPath, [cliPath, 'compare', httpOut, d1Out], { encoding: 'utf8' });
      expect(compareStdout).toContain('MATCH:');

      for (const [flag, secretVal] of [
        ['--session-cookie', sessionToken],
        ['--pair-url', `${mock.origin}/ramka/setup#pair=aaaaaaaaaaaaaaaaaaaaaa.bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb`],
      ] as const) {
        let stderrText = '';
        try {
          await execFileAsync(
            process.execPath,
            [cliPath, 'export', '--mode', 'http', '--origin', mock.origin, flag, secretVal, '--out', join(dir, 'nope.zip')],
            { encoding: 'utf8' },
          );
          expect.unreachable(`Expected ${flag} to fail`);
        } catch (error) {
          stderrText = String((error as { stderr?: string }).stderr ?? '');
        }
        expect(stderrText).toContain('forbidden_secret_flag');
        expect(stderrText).not.toContain(secretVal);
      }

      let deviceStderr = '';
      try {
        await execFileAsync(
          process.execPath,
          [cliPath, 'export', '--mode', 'http', '--auth', 'device', '--origin', mock.origin, '--out', join(dir, 'no-device.zip')],
          { encoding: 'utf8' },
        );
        expect.unreachable('Expected --auth device to fail');
      } catch (error) {
        deviceStderr = String((error as { stderr?: string }).stderr ?? '');
      }
      expect(deviceStderr).toContain('incomplete_migration_unsupported');

      const badSecret = 'BAD_SECRET_VALUE_MUST_NOT_APPEAR_IN_LOGS';
      let invalidStderr = '';
      try {
        await execFileAsync(
          process.execPath,
          [cliPath, 'export', '--mode', 'http', '--origin', mock.origin, '--allow-insecure-localhost', '--out', join(dir, 'nope2.zip')],
          { encoding: 'utf8', env: { ...process.env, RAMKA_SESSION_COOKIE: badSecret } },
        );
        expect.unreachable('Expected invalid secret format to fail');
      } catch (error) {
        invalidStderr = String((error as { stderr?: string }).stderr ?? '');
      }
      expect(invalidStderr).toContain('invalid_secret_format');
      expect(invalidStderr).not.toContain(badSecret);
    } finally {
      await mock.close();
    }
  });
});
