import photoLimits from '../../../config/photo-limits.json' with { type: 'json' };
import { z } from 'zod';

export const connectionStatusSchema = z.enum(['connected', 'unconfigured', 'stale', 'error']);
export const weatherLocationSchema = z.object({
  label: z.string().trim().min(1).max(80),
  latitude: z.number().min(-90).max(90),
  longitude: z.number().min(-180).max(180),
  timezone: z.string().min(1).max(80).refine((value) => {
    try { new Intl.DateTimeFormat('en', { timeZone: value }); return true; } catch { return false; }
  }),
});
export const defaultWeatherLocation = { label: 'Warsaw', latitude: 52.2297, longitude: 21.0122, timezone: 'Europe/Warsaw' };
const instant = z.iso.datetime({ offset: true });
const date = z.iso.date();
export const weatherDataSchema = z.object({
  current: z.object({ at: instant, temperature: z.number(), feelsLike: z.number(), code: z.number().int(), windKmh: z.number(), isDay: z.boolean() }),
  hourly: z.array(z.object({ at: instant, temperature: z.number(), precipitationProbability: z.number().min(0).max(100), code: z.number().int(), isDay: z.boolean().optional() })).max(200),
  daily: z.array(z.object({ date, high: z.number(), low: z.number(), code: z.number().int(), sunrise: instant.nullable(), sunset: instant.nullable(), precipitationProbability: z.number().min(0).max(100) })).max(7),
});
export const weatherSnapshotSchema = z.object({
  schemaVersion: z.literal(1), status: connectionStatusSchema, updatedAt: instant.nullable(),
  location: weatherLocationSchema, attribution: z.literal('Open-Meteo'),
  data: weatherDataSchema.nullable(), errorCode: z.string().nullable(),
});
export const slideshowEditorSchema = z.object({
  renderVersion: z.literal(2).optional(),
  sourceAssetIds: z.array(z.string().uuid()).max(photoLimits.maxSourcePhotos).refine(ids => new Set(ids).size === ids.length),
  slides: z.array(z.object({
    sources: z.array(z.number().int().nonnegative()).min(1).max(photoLimits.maxPhotosPerSlide).refine(indices => new Set(indices).size === indices.length),
    assetId: z.string().uuid(), fit: z.enum(['contain', 'cover']), background: z.enum(['blur', 'black']),
  }).strict()).max(photoLimits.maxSlides),
}).strict().superRefine((value, context) => {
  if (new Set(value.slides.map(slide => slide.assetId)).size !== value.slides.length)
    context.addIssue({ code: 'custom', message: 'Duplicate rendered slide' });
  if (value.slides.some(slide => slide.sources.some(index => index >= value.sourceAssetIds.length)))
    context.addIssue({ code: 'custom', message: 'Missing source photo' });
});
export type SlideshowEditor = z.infer<typeof slideshowEditorSchema>;
export const screensaverClockSchema = z.object({
  x: z.number().finite().min(0).max(100),
  y: z.number().finite().min(0).max(100),
  scale: z.number().finite().min(0.7).max(1.6),
  color: z.enum(['light', 'dark']),
  showDate: z.boolean(),
}).strict();
export type ScreensaverClock = z.infer<typeof screensaverClockSchema>;
export const defaultScreensaverClock: ScreensaverClock = { x: 50, y: 50, scale: 1, color: 'light', showDate: true };
export const frameNoteSchema = z.object({
  text: z.string().trim().max(160).optional(),
  drawing: z.string().max(120_000).optional(),
  expiresAt: instant.nullable(),
}).strict().refine(v => Boolean(v.text?.length || v.drawing?.startsWith('data:image/png;base64,')), { message: 'Empty note' });
export type FrameNote = z.infer<typeof frameNoteSchema>;
export const displayPreferencesSchema = z.object({
  sleep: z.object({ enabled: z.boolean(), startMinute: z.number().int().min(0).max(1439), endMinute: z.number().int().min(0).max(1439), timezone: weatherLocationSchema.shape.timezone }).refine((value) => !value.enabled || value.startMinute !== value.endMinute),
  screensaver: z.object({ enabled: z.boolean(), idleMinutes: z.union([z.literal(1), z.literal(2), z.literal(3), z.literal(4), z.literal(5)]), background: z.discriminatedUnion('kind', [z.object({ kind: z.literal('palette'), palette: z.enum(['neutral', 'warm', 'dark']) }), z.object({ kind: z.literal('image'), assetId: z.string().uuid() }), z.object({ kind: z.literal('slideshow'), assetIds: z.array(z.string().uuid()).min(1).max(photoLimits.maxSlides).refine(ids => new Set(ids).size === ids.length), intervalSeconds: z.number().int().min(5).max(86400), fit: z.enum(['contain', 'cover']), transition: z.object({ kind: z.enum(['fade', 'slide', 'none']), durationMs: z.number().int().min(100).max(3000) }).strict().optional() })]), clock: screensaverClockSchema.optional(), winterTheme: z.enum(['auto', 'on', 'off']).optional(), note: frameNoteSchema.nullable().optional() }),
});
const memberName = z.string().trim().min(1).max(40).refine(name => !['__proto__', 'constructor', 'prototype'].includes(name));
export const membersSchema = z.array(memberName).max(16).refine(names => new Set(names).size === names.length);
export const householdSchema = z.object({
  language: z.enum(['pl', 'en']),
  shortcuts: z.array(z.string().trim().min(1).max(40)).length(4).optional(),
}).strict();
export type Household = z.infer<typeof householdSchema>;
export const defaultDisplayPreferences: z.infer<typeof displayPreferencesSchema> = { sleep: { enabled: true, startMinute: 1320, endMinute: 420, timezone: 'Europe/Warsaw' }, screensaver: { enabled: true, idleMinutes: 1, background: { kind: 'palette', palette: 'dark' }, clock: { x: 18, y: 82, scale: 1, color: 'light', showDate: true } } };
export const settingsStatusSchema = z.object({
  schemaVersion: z.literal(2), revision: z.number().int().nonnegative(),
  weatherLocation: weatherLocationSchema,
  members: membersSchema.optional(),
  household: householdSchema.optional(),
  display: displayPreferencesSchema,
  slideshowEditor: slideshowEditorSchema.nullable().optional(),
  nativeDisplay: z.object({ appliedRevision: z.number().int().nullable(), acknowledgedAt: instant.nullable(), errorCode: z.string().nullable() }),
  sessionExpiresAt: instant.nullable(),
});
export const settingsPatchSchema = z.object({ members: membersSchema.optional(), household: householdSchema.optional(), expectedRevision: z.number().int().nonnegative(), weatherLocation: weatherLocationSchema.optional(), display: displayPreferencesSchema.optional(), slideshowEditor: slideshowEditorSchema.nullable().optional() }).strict();
export type DisplayPreferences = z.infer<typeof displayPreferencesSchema>;
export type FrameSettings = z.infer<typeof settingsStatusSchema>;
export const pairingMetadataSchema = z.object({
  id: z.string(), status: z.enum(['pending', 'claimed', 'approved', 'revoked', 'expired']),
  comparisonCode: z.string().nullable(), expiresAt: instant,
});
export const pairingCreatedSchema = pairingMetadataSchema.extend({ setupUrl: z.string().url(), qrRows: z.array(z.string().regex(/^[01]+$/)).min(21) });
export type WeatherLocation = z.infer<typeof weatherLocationSchema>;
export type WeatherSnapshot = z.infer<typeof weatherSnapshotSchema>;
