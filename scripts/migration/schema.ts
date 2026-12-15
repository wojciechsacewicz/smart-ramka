import { z } from 'zod';
import { validDrawing } from './drawing.ts';

export const MIGRATION_LIMITS = {
  maxPhotosPerSlide: 3,
  maxAssetBytes: 1_048_576,
  maxImageEdge: 2560,
  maxImagePixels: 3_200_000,
  maxSettingsBytes: 2 * 1024 * 1024,
  maxManifestBytes: 8 * 1024 * 1024,
  maxBase64AssetChars: 1_398_104,
  diskReserveBytes: 64 * 1024 * 1024,
  defaultMemoryBudgetBytes: 512 * 1024 * 1024,
  maxSqlDumpBytes: 256 * 1024 * 1024,
} as const;

export const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
export const SHA256_HEX_RE = /^[a-f0-9]{64}$/;

export class MigrationError extends Error {
  readonly code: string;

  constructor(code: string, message: string) {
    super(message);
    this.name = 'MigrationError';
    this.code = code;
  }
}

export const weatherLocationSchema = z.object({
  label: z.string().trim().min(1).max(80),
  latitude: z.number().finite().min(-90).max(90),
  longitude: z.number().finite().min(-180).max(180),
  timezone: z.string().min(1).max(80).refine((value) => {
    try {
      new Intl.DateTimeFormat('en', { timeZone: value });
      return true;
    } catch {
      return false;
    }
  }),
}).strict();

export type WeatherLocation = z.infer<typeof weatherLocationSchema>;

export const defaultWeatherLocation: WeatherLocation = {
  label: 'Warsaw',
  latitude: 52.2297,
  longitude: 21.0122,
  timezone: 'Europe/Warsaw',
};

const instant = z.iso.datetime({ offset: true });
const canonicalUuid = z.string().regex(UUID_RE);

export const slideshowEditorSchema = z.object({
  renderVersion: z.literal(2).optional(),
  sourceAssetIds: z.array(canonicalUuid)
    .refine((ids) => new Set(ids).size === ids.length, { message: 'Duplicate sourceAssetIds' }),
  slides: z.array(z.object({
    sources: z.array(z.number().int().nonnegative())
      .min(1)
      .max(MIGRATION_LIMITS.maxPhotosPerSlide)
      .refine((indices) => new Set(indices).size === indices.length, { message: 'Duplicate slide source index' }),
    assetId: canonicalUuid,
    fit: z.enum(['contain', 'cover']),
    background: z.enum(['blur', 'black']),
  }).strict()),
}).strict().superRefine((value, context) => {
  if (new Set(value.slides.map((slide) => slide.assetId)).size !== value.slides.length) {
    context.addIssue({ code: 'custom', message: 'Duplicate rendered slide' });
  }
  if (value.slides.some((slide) => slide.sources.some((index) => index >= value.sourceAssetIds.length))) {
    context.addIssue({ code: 'custom', message: 'Missing source photo' });
  }
});

export type SlideshowEditor = z.infer<typeof slideshowEditorSchema>;

export const screensaverClockSchema = z.object({
  x: z.number().finite().min(0).max(100),
  y: z.number().finite().min(0).max(100),
  scale: z.number().finite().min(0.7).max(1.6),
  color: z.enum(['light', 'dark']),
  showDate: z.boolean(),
}).strict();

export const frameNoteSchema = z.object({
  text: z.string().trim().max(160).optional(),
  drawing: z.string().refine(validDrawing, 'Invalid PNG drawing').optional(),
  expiresAt: instant.nullable(),
}).strict().refine(
  (value) => Boolean(value.text?.length || value.drawing),
  { message: 'Empty note' },
);

export const displayBackgroundSchema = z.discriminatedUnion('kind', [
  z.object({ kind: z.literal('palette'), palette: z.enum(['neutral', 'warm', 'dark']) }).strict(),
  z.object({ kind: z.literal('image'), assetId: canonicalUuid }).strict(),
  z.object({
    kind: z.literal('slideshow'),
    assetIds: z.array(canonicalUuid)
      .min(1)
      .refine((ids) => new Set(ids).size === ids.length, { message: 'Duplicate slideshow assetIds' }),
    intervalSeconds: z.number().int().min(5).max(86_400),
    fit: z.enum(['contain', 'cover']),
    transition: z.object({
      kind: z.enum(['fade', 'slide', 'none']),
      durationMs: z.number().int().min(100).max(3000),
    }).strict().optional(),
  }).strict(),
]);

export type DisplayBackground = z.infer<typeof displayBackgroundSchema>;

export const displayPreferencesSchema = z.object({
  sleep: z.object({
    enabled: z.boolean(),
    startMinute: z.number().int().min(0).max(1439),
    endMinute: z.number().int().min(0).max(1439),
    timezone: weatherLocationSchema.shape.timezone,
  }).strict().refine((value) => !value.enabled || value.startMinute !== value.endMinute),
  screensaver: z.object({
    enabled: z.boolean(),
    idleMinutes: z.union([z.literal(1), z.literal(2), z.literal(3), z.literal(4), z.literal(5)]),
    background: displayBackgroundSchema,
    clock: screensaverClockSchema.optional(),
    winterTheme: z.enum(['auto', 'on', 'off']).optional(),
    note: frameNoteSchema.nullable().optional(),
  }).strict(),
}).strict();

export type DisplayPreferences = z.infer<typeof displayPreferencesSchema>;

export const defaultDisplayPreferences: DisplayPreferences = {
  sleep: { enabled: true, startMinute: 1320, endMinute: 420, timezone: 'Europe/Warsaw' },
  screensaver: {
    enabled: true,
    idleMinutes: 1,
    background: { kind: 'palette', palette: 'dark' },
    clock: { x: 18, y: 82, scale: 1, color: 'light', showDate: true },
  },
};

const memberName = z.string().trim().min(1).max(40).refine(
  (name) => !['__proto__', 'constructor', 'prototype'].includes(name),
);

export const membersSchema = z.array(memberName)
  .max(16)
  .refine((names) => new Set(names).size === names.length);

export const householdSchema = z.object({
  language: z.enum(['pl', 'en']),
  shortcuts: z.array(z.string().trim().min(1).max(40)).length(4).optional(),
}).strict();

export const nativeDisplaySchema = z.object({
  appliedRevision: z.number().int().nonnegative().nullable(),
  acknowledgedAt: instant.nullable(),
  errorCode: z.string().max(80).nullable(),
}).strict();

export const workerSettingsResponseSchema = z.object({
  schemaVersion: z.literal(2),
  revision: z.number().int().nonnegative(),
  weatherLocation: weatherLocationSchema,
  members: membersSchema.optional(),
  household: householdSchema.optional(),
  display: displayPreferencesSchema,
  slideshowEditor: slideshowEditorSchema.nullable(),
  nativeDisplay: nativeDisplaySchema,
  sessionExpiresAt: instant.nullable(),
}).strict();

export type WorkerSettingsResponse = z.infer<typeof workerSettingsResponseSchema>;

export const backupSettingsSchema = z.object({
  schemaVersion: z.literal(2),
  revision: z.number().int().nonnegative(),
  weatherLocation: weatherLocationSchema,
  members: membersSchema.optional(),
  household: householdSchema.optional(),
  display: displayPreferencesSchema,
  slideshowEditor: slideshowEditorSchema.nullable(),
  nativeDisplay: nativeDisplaySchema.optional(),
  sessionExpiresAt: instant.nullable().optional(),
}).strict();

export type BackupSettings = z.infer<typeof backupSettingsSchema>;

export const d1PreferencesSchema = z.object({
  members: membersSchema.optional(),
  household: householdSchema.optional(),
  display: displayPreferencesSchema,
  profilePreferences: z.unknown().optional(),
  slideshowEditor: slideshowEditorSchema.nullable().optional(),
}).strict();

export const backupManifestSchema = z.object({
  version: z.literal(1),
  files: z.record(z.string(), z.string().regex(SHA256_HEX_RE)),
}).strict();

export type BackupManifest = z.infer<typeof backupManifestSchema>;

export function backgroundAssetIds(background: DisplayBackground): string[] {
  if (background.kind === 'image') return [background.assetId];
  if (background.kind === 'slideshow') return [...background.assetIds];
  return [];
}

export function retainedAssetIds(settings: {
  display: DisplayPreferences;
  slideshowEditor?: SlideshowEditor | null;
}): string[] {
  const unique = new Set<string>([
    ...backgroundAssetIds(settings.display.screensaver.background),
    ...(settings.slideshowEditor?.sourceAssetIds ?? []),
    ...(settings.slideshowEditor?.slides.map((slide) => slide.assetId) ?? []),
  ]);
  return [...unique].sort();
}

export function validateSlideshowConsistency(settings: {
  display: DisplayPreferences;
  slideshowEditor?: SlideshowEditor | null;
}): void {
  const background = settings.display.screensaver.background;
  if (settings.slideshowEditor && background.kind === 'slideshow') {
    const editorSlideIds = settings.slideshowEditor.slides.map((slide) => slide.assetId);
    if (
      editorSlideIds.length !== background.assetIds.length ||
      editorSlideIds.some((id, index) => id !== background.assetIds[index])
    ) {
      throw new MigrationError(
        'slideshow_mismatch',
        'slideshowEditor.slides assetIds do not match display.screensaver.background.assetIds.',
      );
    }
  }
}

export function validateJpegBytes(bytes: Uint8Array, label: string): { width: number; height: number } {
  if (bytes.byteLength < 14 || bytes.byteLength > MIGRATION_LIMITS.maxAssetBytes) {
    throw new MigrationError(
      'invalid_image',
      `Asset ${label} has invalid size (${bytes.byteLength} bytes; max ${MIGRATION_LIMITS.maxAssetBytes}).`,
    );
  }
  if (bytes[0] !== 0xff || bytes[1] !== 0xd8 || bytes[bytes.length - 2] !== 0xff || bytes[bytes.length - 1] !== 0xd9) {
    throw new MigrationError('invalid_image', `Asset ${label} is not a valid JPEG (missing SOI/EOI markers).`);
  }
  let offset = 2;
  while (offset + 4 < bytes.length) {
    if (bytes[offset++] !== 0xff) {
      throw new MigrationError('invalid_image', `Asset ${label} has malformed JPEG marker stream.`);
    }
    while (offset < bytes.length && bytes[offset] === 0xff) offset++;
    if (offset >= bytes.length) break;
    const marker = bytes[offset++];
    if (marker === 0xda || marker === 0xd9) break;
    if (marker === 0x01 || (marker >= 0xd0 && marker <= 0xd7)) continue;
    if (offset + 1 >= bytes.length) break;
    const length = bytes[offset] * 256 + bytes[offset + 1];
    if (length < 2 || offset + length > bytes.length) break;
    if (marker === 0xc0 || marker === 0xc1 || marker === 0xc2) {
      if (length < 8) break;
      const height = bytes[offset + 3] * 256 + bytes[offset + 4];
      const width = bytes[offset + 5] * 256 + bytes[offset + 6];
      if (
        width < 1 ||
        height < 1 ||
        width > MIGRATION_LIMITS.maxImageEdge ||
        height > MIGRATION_LIMITS.maxImageEdge ||
        width * height > MIGRATION_LIMITS.maxImagePixels
      ) {
        throw new MigrationError(
          'image_dimensions',
          `Asset ${label} dimensions ${width}x${height} exceed image limits.`,
        );
      }
      return { width, height };
    }
    offset += length;
  }
  throw new MigrationError('invalid_image', `Asset ${label} is missing JPEG SOF dimensions.`);
}

export function canonicalizeJson(value: unknown): unknown {
  if (Array.isArray(value)) {
    return value.map((item) => canonicalizeJson(item));
  }
  if (value !== null && typeof value === 'object') {
    const out: Record<string, unknown> = {};
    for (const key of Object.keys(value as Record<string, unknown>).sort()) {
      const entry = (value as Record<string, unknown>)[key];
      if (entry !== undefined) {
        out[key] = canonicalizeJson(entry);
      }
    }
    return out;
  }
  return value;
}

export function normalizeSettingsForBackup(input: BackupSettings): BackupSettings {
  const normalized: BackupSettings = {
    schemaVersion: 2,
    revision: input.revision,
    weatherLocation: input.weatherLocation,
    ...(input.members !== undefined ? { members: input.members } : {}),
    ...(input.household !== undefined ? { household: input.household } : {}),
    display: input.display,
    slideshowEditor: input.slideshowEditor,
    ...(input.nativeDisplay !== undefined ? { nativeDisplay: input.nativeDisplay } : {}),
    sessionExpiresAt: null,
  };
  const parsed = backupSettingsSchema.parse(normalized);
  validateSlideshowConsistency(parsed);
  return parsed;
}
