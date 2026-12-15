import { expect, it } from 'vitest';
import {
  defaultDisplayPreferences,
  defaultScreensaverClock,
  displayPreferencesSchema,
  screensaverClockSchema,
  settingsPatchSchema,
  slideshowEditorSchema,
} from '../../shared/schema.ts';

const ids = Array.from({ length: 350 }, (_, index) => `00000000-0000-4000-8000-${String(index).padStart(12, '0')}`);
const editor = { sourceAssetIds: ids.slice(0, 3), slides: [{ sources: [0, 1, 2], assetId: ids[3], fit: 'contain', background: 'blur' }] };

it('validates editable sources without fixed photo or slide count caps', () => {
  expect(slideshowEditorSchema.parse(editor)).toEqual(editor);
  expect(slideshowEditorSchema.parse({ ...editor, renderVersion: 2 }).renderVersion).toBe(2);
  expect(slideshowEditorSchema.safeParse({ ...editor, renderVersion: 3 }).success).toBe(false);
  expect(slideshowEditorSchema.parse({ sourceAssetIds: [], slides: [] })).toEqual({ sourceAssetIds: [], slides: [] });
  for (const invalid of [
    { ...editor, sourceAssetIds: [ids[0], ids[0]] },
    { ...editor, slides: [{ ...editor.slides[0], sources: [] }] },
    { ...editor, slides: [{ ...editor.slides[0], sources: [0, 1, 2, 3] }], sourceAssetIds: ids.slice(0, 4) },
    { ...editor, slides: [{ ...editor.slides[0], sources: [0, 0] }] },
    { ...editor, slides: [{ ...editor.slides[0], sources: [3] }] },
    { ...editor, slides: [{ ...editor.slides[0], sources: [0.5] }] },
    { ...editor, slides: [editor.slides[0], editor.slides[0]] },
  ]) {
    expect(slideshowEditorSchema.safeParse(invalid).success).toBe(false);
  }
  const large = {
    sourceAssetIds: ids,
    slides: ids.map((assetId, index) => ({
      sources: [index],
      assetId,
      fit: 'contain' as const,
      background: 'blur' as const,
    })),
  };
  expect(slideshowEditorSchema.safeParse(large).success).toBe(true);
  expect(settingsPatchSchema.parse({ expectedRevision: 0, slideshowEditor: null }).slideshowEditor).toBeNull();
  expect(settingsPatchSchema.parse({ expectedRevision: 0 }).slideshowEditor).toBeUndefined();
});

it('accepts the complete interval and transition ranges without inserting defaults', () => {
  const parse = (background: unknown) =>
    displayPreferencesSchema.safeParse({ ...defaultDisplayPreferences, screensaver: { ...defaultDisplayPreferences.screensaver, background } });
  const background = { kind: 'slideshow', assetIds: [ids[0]], intervalSeconds: 5, fit: 'contain' };
  expect(parse(background).success).toBe(true);
  for (const kind of ['fade', 'slide', 'none']) {
    expect(parse({ ...background, intervalSeconds: 86400, transition: { kind, durationMs: 3000 } }).success).toBe(true);
    expect(parse({ ...background, transition: { kind, durationMs: 100 } }).success).toBe(true);
  }
  for (const invalid of [
    { ...background, intervalSeconds: 5.5 },
    { ...background, intervalSeconds: 86401 },
    { ...background, transition: { kind: 'fade', durationMs: 99 } },
    { ...background, transition: { kind: 'fade', durationMs: 3001 } },
    { ...background, transition: { kind: 'spin', durationMs: 800 } },
  ]) {
    expect(parse(invalid).success).toBe(false);
  }
});

it('validates editable clock placement and keeps older display settings compatible', () => {
  expect(screensaverClockSchema.parse(defaultScreensaverClock)).toEqual({ x: 50, y: 50, scale: 1, color: 'light', showDate: true });
  const custom = { x: 24.5, y: 71.2, scale: 1.35, color: 'dark' as const, showDate: false };
  const parsed = displayPreferencesSchema.parse({ ...defaultDisplayPreferences, screensaver: { ...defaultDisplayPreferences.screensaver, clock: custom } });
  expect(parsed.screensaver.clock).toEqual(custom);
  expect(displayPreferencesSchema.safeParse({ ...defaultDisplayPreferences, screensaver: { enabled: true, idleMinutes: 1, background: { kind: 'palette', palette: 'dark' } } }).success).toBe(true);
  expect(settingsPatchSchema.parse({ expectedRevision: 3, display: parsed }).display?.screensaver.clock).toEqual(custom);
  for (const invalid of [
    { ...custom, x: -1 }, { ...custom, x: 101 }, { ...custom, y: -0.1 }, { ...custom, y: 101 },
    { ...custom, scale: 0.69 }, { ...custom, scale: 1.61 },
    { ...custom, color: 'neon' }, { ...custom, showDate: 'yes' },
    { ...custom, extra: 1 },
  ]) {
    expect(screensaverClockSchema.safeParse(invalid).success).toBe(false);
  }
});
