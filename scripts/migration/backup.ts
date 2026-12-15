import { sha256Hex } from './crypto.ts';
import {
  MIGRATION_LIMITS,
  MigrationError,
  backupManifestSchema,
  backupSettingsSchema,
  canonicalizeJson,
  retainedAssetIds,
  validateJpegBytes,
  validateSlideshowConsistency,
  type BackupManifest,
  type BackupSettings,
} from './schema.ts';
import { BackupZipWriter, openBackupZip } from './zip.ts';

export interface AssetReader {
  has(id: string): boolean;
  keys(): Iterable<string>;
  read(id: string): Uint8Array;
  totalBytes?: number;
}

export type AssetSource = Map<string, Uint8Array> | AssetReader;

export interface VerifyReport {
  ok: true;
  path: string;
  permissionsOctal: string;
  archiveSizeBytes: number;
  totalUncompressedBytes: number;
  revision: number;
  locationLabel: string;
  householdLanguage: 'pl' | 'en' | null;
  memberCount: number;
  backgroundKind: 'palette' | 'image' | 'slideshow';
  hasNote: boolean;
  noteHasText: boolean;
  noteHasDrawing: boolean;
  slideshowEditorPresent: boolean;
  playbackAssetCount: number;
  editorSourceCount: number;
  editorSlideCount: number;
  assetCount: number;
  manifestFilesCount: number;
  settingsSha256: string;
  warnings: string[];
}

export interface CompareReport {
  identical: boolean;
  differences: string[];
  warnings: string[];
  original: VerifyReport;
  reexported: VerifyReport;
}

function toAssetReader(source: AssetSource): AssetReader {
  if (source instanceof Map) {
    let totalBytes = 0;
    for (const value of source.values()) totalBytes += value.byteLength;
    return {
      has: (id) => source.has(id),
      keys: () => source.keys(),
      read: (id) => source.get(id)!,
      totalBytes,
    };
  }
  return source;
}

export function writeBackupArchive(
  outPath: string,
  settings: BackupSettings,
  assets: AssetSource,
  options: { force?: boolean; reserveBytes?: number } = {},
): { report: VerifyReport; manifest: BackupManifest } {
  const parsedSettings = backupSettingsSchema.parse(settings);
  validateSlideshowConsistency(parsedSettings);

  const reader = toAssetReader(assets);
  const expectedAssetIds = retainedAssetIds(parsedSettings);
  const expectedSet = new Set(expectedAssetIds);

  for (const id of expectedAssetIds) {
    if (!reader.has(id)) {
      throw new MigrationError('asset_missing', `Missing required asset ${id} before building backup ZIP.`);
    }
  }
  for (const id of reader.keys()) {
    if (!expectedSet.has(id)) {
      throw new MigrationError('unexpected_asset', `Unexpected unreferenced asset ${id} passed to backup builder.`);
    }
  }

  const encoder = new TextEncoder();
  const settingsJson = `${JSON.stringify(canonicalizeJson(parsedSettings), null, 2)}\n`;
  const settingsBytes = encoder.encode(settingsJson);
  if (settingsBytes.byteLength > MIGRATION_LIMITS.maxSettingsBytes) {
    throw new MigrationError(
      'settings_too_large',
      `settings.json (${settingsBytes.byteLength} bytes) exceeds limit (${MIGRATION_LIMITS.maxSettingsBytes} bytes).`,
    );
  }

  const estimatedBytes =
    settingsBytes.byteLength +
    (reader.totalBytes ?? 0) +
    expectedAssetIds.length * 256 +
    4096;

  const writer = new BackupZipWriter(outPath, {
    force: options.force,
    estimatedBytes,
    reserveBytes: options.reserveBytes,
  });

  let manifest: BackupManifest;
  try {
    const rawHashes: Record<string, string> = {};
    writer.addEntry('settings.json', settingsBytes, true);
    rawHashes['settings.json'] = sha256Hex(settingsBytes);

    for (const id of expectedAssetIds) {
      const bytes = reader.read(id);
      validateJpegBytes(bytes, id);
      const entryPath = `assets/${id}.jpg`;
      writer.addEntry(entryPath, bytes, false);
      rawHashes[entryPath] = sha256Hex(bytes);
    }

    const sortedFiles: Record<string, string> = {};
    for (const key of Object.keys(rawHashes).sort()) {
      sortedFiles[key] = rawHashes[key];
    }

    manifest = backupManifestSchema.parse({
      version: 1,
      files: sortedFiles,
    });
    const manifestBytes = encoder.encode(`${JSON.stringify(manifest, null, 2)}\n`);
    if (manifestBytes.byteLength > MIGRATION_LIMITS.maxManifestBytes) {
      throw new MigrationError(
        'manifest_too_large',
        `manifest.json (${manifestBytes.byteLength} bytes) exceeds limit (${MIGRATION_LIMITS.maxManifestBytes} bytes).`,
      );
    }
    writer.addEntry('manifest.json', manifestBytes, true);
    writer.commit();
  } catch (error) {
    writer.abort();
    throw error;
  }

  const report = verifyBackupArchive(outPath);
  return { report, manifest };
}

interface ParsedArchive {
  settings: BackupSettings;
  manifest: BackupManifest;
  assetHashes: Map<string, string>;
  report: VerifyReport;
}

function inspectBackupArchive(
  zipPath: string,
  options: { maxTotalBytes?: number } = {},
): ParsedArchive {
  const archive = openBackupZip(zipPath, options);
  try {
    if (!archive.entries.has('manifest.json')) {
      throw new MigrationError('manifest_missing', 'Backup ZIP is missing manifest.json.');
    }
    if (!archive.entries.has('settings.json')) {
      throw new MigrationError('settings_missing', 'Backup ZIP is missing settings.json.');
    }

    const manifestBytes = archive.readEntry('manifest.json');
    let parsedManifestRaw: unknown;
    try {
      parsedManifestRaw = JSON.parse(new TextDecoder().decode(manifestBytes));
    } catch {
      throw new MigrationError('manifest_invalid', 'manifest.json is not valid JSON.');
    }
    const manifestResult = backupManifestSchema.safeParse(parsedManifestRaw);
    if (!manifestResult.success) {
      throw new MigrationError(
        'manifest_invalid',
        `manifest.json failed validation: ${manifestResult.error.issues[0]?.message ?? 'invalid schema'}.`,
      );
    }
    const manifest = manifestResult.data;

    if (Object.prototype.hasOwnProperty.call(manifest.files, 'manifest.json')) {
      throw new MigrationError('manifest_invalid', 'manifest.json must not list itself inside manifest.files.');
    }

    const nonManifestEntries = [...archive.entries.keys()].filter((name) => name !== 'manifest.json').sort();
    const manifestPaths = Object.keys(manifest.files).sort();

    for (const name of nonManifestEntries) {
      if (!Object.prototype.hasOwnProperty.call(manifest.files, name)) {
        throw new MigrationError('manifest_incomplete', `Archive entry ${name} is missing from manifest.json.`);
      }
    }
    for (const name of manifestPaths) {
      if (!archive.entries.has(name)) {
        throw new MigrationError('archive_entry_missing', `Manifest entry ${name} is missing from backup ZIP.`);
      }
    }

    const settingsBytes = archive.readEntry('settings.json');
    const actualSettingsHash = sha256Hex(settingsBytes);
    if (actualSettingsHash !== manifest.files['settings.json']) {
      throw new MigrationError(
        'hash_mismatch',
        `SHA-256 mismatch for settings.json: expected ${manifest.files['settings.json']}, got ${actualSettingsHash}.`,
      );
    }

    let parsedSettingsRaw: unknown;
    try {
      parsedSettingsRaw = JSON.parse(new TextDecoder().decode(settingsBytes));
    } catch {
      throw new MigrationError('settings_invalid', 'settings.json is not valid JSON.');
    }
    const settingsResult = backupSettingsSchema.safeParse(parsedSettingsRaw);
    if (!settingsResult.success) {
      throw new MigrationError(
        'settings_invalid',
        `settings.json failed schema validation: ${settingsResult.error.issues[0]?.message ?? 'invalid schema'}.`,
      );
    }
    const settings = settingsResult.data;
    validateSlideshowConsistency(settings);

    const expectedAssetIds = retainedAssetIds(settings);
    const expectedAssetPaths = new Set(expectedAssetIds.map((id) => `assets/${id}.jpg`));
    const actualAssetPaths = nonManifestEntries.filter((name) => name.startsWith('assets/'));

    for (const id of expectedAssetIds) {
      const entryPath = `assets/${id}.jpg`;
      if (!archive.entries.has(entryPath)) {
        throw new MigrationError(
          'asset_missing',
          `settings.json references asset ${id}, but ${entryPath} is missing from backup ZIP.`,
        );
      }
    }
    for (const entryPath of actualAssetPaths) {
      if (!expectedAssetPaths.has(entryPath)) {
        throw new MigrationError(
          'orphan_asset',
          `Backup ZIP contains unreferenced asset ${entryPath} not present in settings.json.`,
        );
      }
    }

    // Stream and validate one asset at a time so large re-exports use O(1) image memory.
    const assetHashes = new Map<string, string>();
    for (const id of expectedAssetIds) {
      const entryPath = `assets/${id}.jpg`;
      const bytes = archive.readEntry(entryPath);
      const actualHash = sha256Hex(bytes);
      const expectedHash = manifest.files[entryPath];
      if (actualHash !== expectedHash) {
        throw new MigrationError(
          'hash_mismatch',
          `SHA-256 mismatch for ${entryPath}: expected ${expectedHash}, got ${actualHash}.`,
        );
      }
      validateJpegBytes(bytes, id);
      assetHashes.set(entryPath, expectedHash);
    }

    const warnings: string[] = [];
    const permissionsOctal = `0${archive.mode.toString(8).padStart(3, '0')}`;
    if ((archive.mode & 0o077) !== 0) {
      warnings.push(`Backup file permissions are ${permissionsOctal}; recommend chmod 600 to protect private photos and notes.`);
    }

    const bg = settings.display.screensaver.background;
    const playbackAssetCount = bg.kind === 'image' ? 1 : bg.kind === 'slideshow' ? bg.assetIds.length : 0;
    const note = settings.display.screensaver.note;

    const report: VerifyReport = {
      ok: true,
      path: zipPath,
      permissionsOctal,
      archiveSizeBytes: archive.fileSize,
      totalUncompressedBytes: archive.totalUncompressedBytes,
      revision: settings.revision,
      locationLabel: settings.weatherLocation.label,
      householdLanguage: settings.household?.language ?? null,
      memberCount: settings.members?.length ?? 0,
      backgroundKind: bg.kind,
      hasNote: Boolean(note),
      noteHasText: Boolean(note?.text?.length),
      noteHasDrawing: Boolean(note?.drawing?.length),
      slideshowEditorPresent: Boolean(settings.slideshowEditor),
      playbackAssetCount,
      editorSourceCount: settings.slideshowEditor?.sourceAssetIds.length ?? 0,
      editorSlideCount: settings.slideshowEditor?.slides.length ?? 0,
      assetCount: expectedAssetIds.length,
      manifestFilesCount: manifestPaths.length,
      settingsSha256: manifest.files['settings.json'],
      warnings,
    };

    return { settings, manifest, assetHashes, report };
  } finally {
    archive.close();
  }
}

export function verifyBackupArchive(
  zipPath: string,
  options: { maxTotalBytes?: number } = {},
): VerifyReport {
  return inspectBackupArchive(zipPath, options).report;
}

function canonicalString(value: unknown): string {
  return JSON.stringify(canonicalizeJson(value));
}

export function compareBackupArchives(
  originalPath: string,
  reexportedPath: string,
  options: { allowRevisionBump?: boolean; maxTotalBytes?: number } = {},
): CompareReport {
  const original = inspectBackupArchive(originalPath, { maxTotalBytes: options.maxTotalBytes });
  const reexported = inspectBackupArchive(reexportedPath, { maxTotalBytes: options.maxTotalBytes });
  const differences: string[] = [];
  const warnings: string[] = [];

  if (original.settings.revision !== reexported.settings.revision) {
    if (options.allowRevisionBump && reexported.settings.revision > original.settings.revision) {
      warnings.push(
        `Revision increased from ${original.settings.revision} to ${reexported.settings.revision} (allowed via --allow-revision-bump).`,
      );
    } else {
      differences.push(
        `settings.revision differs: original=${original.settings.revision}, reexported=${reexported.settings.revision}`,
      );
    }
  }

  const durableFields: Array<keyof Pick<BackupSettings, 'weatherLocation' | 'display' | 'household' | 'members' | 'slideshowEditor'>> = [
    'weatherLocation',
    'display',
    'household',
    'members',
    'slideshowEditor',
  ];

  for (const field of durableFields) {
    const left = original.settings[field] ?? null;
    const right = reexported.settings[field] ?? null;
    if (canonicalString(left) !== canonicalString(right)) {
      differences.push(`settings.${field} differs between original and re-exported backup.`);
    }
  }

  if (
    original.settings.nativeDisplay !== undefined &&
    reexported.settings.nativeDisplay !== undefined &&
    canonicalString(original.settings.nativeDisplay) !== canonicalString(reexported.settings.nativeDisplay)
  ) {
    warnings.push('settings.nativeDisplay differs (device acknowledgment metadata may differ on local Android).');
  } else if (original.settings.nativeDisplay !== undefined && reexported.settings.nativeDisplay === undefined) {
    warnings.push('settings.nativeDisplay omitted in re-exported backup.');
  } else if (original.settings.nativeDisplay === undefined && reexported.settings.nativeDisplay !== undefined) {
    warnings.push('settings.nativeDisplay populated in re-exported backup.');
  }

  const allAssetPaths = new Set([...original.assetHashes.keys(), ...reexported.assetHashes.keys()]);
  for (const assetPath of [...allAssetPaths].sort()) {
    const leftHash = original.assetHashes.get(assetPath);
    const rightHash = reexported.assetHashes.get(assetPath);
    if (!leftHash) {
      differences.push(`Extra asset in re-exported backup: ${assetPath}`);
    } else if (!rightHash) {
      differences.push(`Missing asset in re-exported backup: ${assetPath}`);
    } else if (leftHash !== rightHash) {
      differences.push(`Asset bytes differ for ${assetPath}: original=${leftHash}, reexported=${rightHash}`);
    }
  }

  return {
    identical: differences.length === 0,
    differences,
    warnings,
    original: original.report,
    reexported: reexported.report,
  };
}
