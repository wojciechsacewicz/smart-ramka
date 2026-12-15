import { closeSync, existsSync, openSync, readFileSync, readSync, statSync } from 'node:fs';
import { resolve } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { z } from 'zod';
import { decryptWorkerAsset, importAesKey } from './crypto.ts';
import type { ExtractionResult } from './http-source.ts';
import {
  MIGRATION_LIMITS,
  MigrationError,
  d1PreferencesSchema,
  defaultDisplayPreferences,
  defaultWeatherLocation,
  nativeDisplaySchema,
  normalizeSettingsForBackup,
  retainedAssetIds,
  validateJpegBytes,
  validateSlideshowConsistency,
  weatherLocationSchema,
  type BackupSettings,
} from './schema.ts';

export interface D1ExtractionOptions {
  inputPath: string;
  encryptionKey?: string;
  maxSqlDumpBytes?: number;
  maxMemoryBytes?: number;
  onAsset?: (id: string, bytes: Uint8Array) => void;
}

const SQLITE_MAGIC = Buffer.from('SQLite format 3\0', 'ascii');

const settingsRowSchema = z.object({
  revision: z.number().int().nonnegative(),
  location_json: z.string(),
  preferences_json: z.string().nullable(),
  native_json: z.string().nullable(),
});

type SettingsRow = z.infer<typeof settingsRowSchema>;

function isSqliteFile(filePath: string): boolean {
  const header = Buffer.alloc(16);
  const fd = openSync(filePath, 'r');
  try {
    const bytesRead = readSync(fd, header, 0, 16, 0);
    return bytesRead === 16 && header.equals(SQLITE_MAGIC);
  } finally {
    closeSync(fd);
  }
}

function readSettingsRow(db: DatabaseSync): SettingsRow | null {
  const tableExists = db
    .prepare("SELECT name FROM sqlite_master WHERE type='table' AND name='ramka_settings'")
    .get() as { name?: string } | undefined;
  if (!tableExists?.name) {
    throw new MigrationError('invalid_d1_schema', 'D1 input is missing table ramka_settings.');
  }
  const raw = db
    .prepare("SELECT revision, location_json, preferences_json, native_json FROM ramka_settings WHERE id = 'frame'")
    .get();
  if (!raw) return null;
  const parsed = settingsRowSchema.safeParse(raw);
  if (!parsed.success) {
    throw new MigrationError('invalid_d1_row', `Invalid ramka_settings row: ${parsed.error.issues[0]?.message ?? 'unknown issue'}`);
  }
  return parsed.data;
}

function parseSettingsFromRow(row: SettingsRow | null): { settings: BackupSettings; hasLegacyProfilePreferences: boolean } {
  const revision = row?.revision ?? 0;
  const weatherLocation = row
    ? weatherLocationSchema.parse(JSON.parse(row.location_json))
    : defaultWeatherLocation;
  const rawPrefs = row?.preferences_json ? JSON.parse(row.preferences_json) : { display: defaultDisplayPreferences };
  const prefs = d1PreferencesSchema.parse(rawPrefs);
  const nativeDisplay = row?.native_json
    ? nativeDisplaySchema.parse(JSON.parse(row.native_json))
    : { appliedRevision: null, acknowledgedAt: null, errorCode: null };

  const hasLegacyProfilePreferences = prefs.profilePreferences !== undefined;
  const normalized = normalizeSettingsForBackup({
    schemaVersion: 2,
    revision,
    weatherLocation,
    ...(prefs.members !== undefined ? { members: prefs.members } : {}),
    ...(prefs.household !== undefined ? { household: prefs.household } : {}),
    display: prefs.display,
    slideshowEditor: prefs.slideshowEditor ?? null,
    nativeDisplay,
    sessionExpiresAt: null,
  });
  validateSlideshowConsistency(normalized);
  return { settings: normalized, hasLegacyProfilePreferences };
}

export async function extractFromD1Export(options: D1ExtractionOptions): Promise<ExtractionResult> {
  const resolvedPath = resolve(options.inputPath);
  if (!existsSync(resolvedPath)) {
    throw new MigrationError('d1_input_missing', `D1 export file not found: ${resolvedPath}`);
  }
  const stat = statSync(resolvedPath);
  if (!stat.isFile()) {
    throw new MigrationError('d1_input_invalid', `D1 export path is not a regular file: ${resolvedPath}`);
  }

  const maxSqlDumpBytes = options.maxSqlDumpBytes ?? MIGRATION_LIMITS.maxSqlDumpBytes;
  const maxMemoryBytes = options.maxMemoryBytes ?? MIGRATION_LIMITS.defaultMemoryBudgetBytes;
  const sqliteInput = isSqliteFile(resolvedPath);
  let db: DatabaseSync;
  if (sqliteInput) {
    db = new DatabaseSync(resolvedPath, { readOnly: true });
  } else {
    if (stat.size > maxSqlDumpBytes) {
      throw new MigrationError(
        'd1_dump_too_large',
        `D1 SQL dump (${stat.size} bytes) exceeds in-memory SQL limit (${maxSqlDumpBytes} bytes). Import it into a local .sqlite file first and pass that file to --input.`,
      );
    }
    const sql = readFileSync(resolvedPath, 'utf8');
    db = new DatabaseSync(':memory:');
    try {
      db.exec(sql);
    } catch (error) {
      db.close();
      throw new MigrationError('invalid_d1_sql', `Failed to load D1 SQL dump: ${(error as Error).message}`);
    }
  }

  try {
    const initialRow = readSettingsRow(db);
    const { settings, hasLegacyProfilePreferences } = parseSettingsFromRow(initialRow);
    const warnings: string[] = [];
    if (hasLegacyProfilePreferences) {
      warnings.push(
        'Legacy profilePreferences field existed in D1 preferences_json and was omitted to match schemaVersion 2 settings.json.',
      );
    }

    const assetIds = retainedAssetIds(settings);
    const assets = new Map<string, Uint8Array>();
    let totalAssetBytes = 0;

    const assetsTableExists = db
      .prepare("SELECT name FROM sqlite_master WHERE type='table' AND name='ramka_assets'")
      .get() as { name?: string } | undefined;

    let totalRowsInAssetsTable = 0;
    if (assetsTableExists?.name) {
      const countRow = db.prepare('SELECT COUNT(*) AS n FROM ramka_assets').get() as { n?: number } | undefined;
      totalRowsInAssetsTable = Number(countRow?.n ?? 0);
    } else if (assetIds.length > 0) {
      throw new MigrationError('invalid_d1_schema', 'D1 input references photo assets but table ramka_assets is missing.');
    }

    if (assetIds.length > 0) {
      if (!options.encryptionKey) {
        throw new MigrationError(
          'encryption_key_required',
          `D1 contains ${assetIds.length} encrypted retained photo asset(s). Provide SETTINGS_ENCRYPTION_KEY (via RAMKA_ENCRYPTION_KEY or --encryption-key-file), or export via --mode http --auth pair while the Worker is online.`,
        );
      }
      const aesKey = await importAesKey(options.encryptionKey);
      const selectAsset = db.prepare('SELECT cipher FROM ramka_assets WHERE id = ?');
      for (const id of assetIds) {
        const row = selectAsset.get(id) as { cipher?: unknown } | undefined;
        if (!row || typeof row.cipher !== 'string') {
          throw new MigrationError(
            'asset_missing',
            `Referenced asset ${id} is missing from ramka_assets. Aborting to prevent silent data loss.`,
          );
        }
        const jpegBytes = await decryptWorkerAsset(aesKey, id, row.cipher);
        validateJpegBytes(jpegBytes, id);
        totalAssetBytes += jpegBytes.byteLength;
        if (options.onAsset) {
          options.onAsset(id, jpegBytes);
        } else {
          if (totalAssetBytes > maxMemoryBytes) {
            throw new MigrationError(
              'memory_limit_exceeded',
              `In-memory asset buffer (${totalAssetBytes} bytes) exceeded memory budget (${maxMemoryBytes} bytes). Stream assets to disk with onAsset.`,
            );
          }
          assets.set(id, jpegBytes);
        }
      }
    }

    const ignoredStagedAssets = Math.max(0, totalRowsInAssetsTable - assetIds.length);
    if (ignoredStagedAssets > 0) {
      warnings.push(
        `Ignored ${ignoredStagedAssets} unreferenced staged asset row(s) in ramka_assets not referenced by settings or slideshowEditor.`,
      );
    }

    if (sqliteInput) {
      const finalRow = readSettingsRow(db);
      if (JSON.stringify(finalRow) !== JSON.stringify(initialRow)) {
        throw new MigrationError(
          'revision_changed',
          'ramka_settings changed while reading SQLite database. Create a static copy or export while idle and retry.',
        );
      }
    }

    const bg = settings.display.screensaver.background;
    const playbackAssetCount = bg.kind === 'image' ? 1 : bg.kind === 'slideshow' ? bg.assetIds.length : 0;

    return {
      settings,
      assets,
      warnings,
      stats: {
        source: sqliteInput ? 'd1-sqlite' : 'd1-sql',
        revision: settings.revision,
        assetCount: assetIds.length,
        totalAssetBytes,
        playbackAssetCount,
        editorSourceCount: settings.slideshowEditor?.sourceAssetIds.length ?? 0,
        editorSlideCount: settings.slideshowEditor?.slides.length ?? 0,
        ignoredStagedAssets,
      },
    };
  } finally {
    db.close();
  }
}
