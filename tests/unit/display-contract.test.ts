import photoLimits from '../../config/photo-limits.json' with { type: 'json' };
import { describe, expect, it } from 'vitest';
import { defaultDisplayPreferences, displayPreferencesSchema, settingsPatchSchema } from '../../src/features/cloud/schema';

describe('display settings boundary', () => {
  it('defaults to 22:00 to 07:00 Warsaw sleep schedule', () => {
    expect(displayPreferencesSchema.parse(defaultDisplayPreferences).sleep).toEqual({
      enabled: true,
      startMinute: 1320,
      endMinute: 420,
      timezone: 'Europe/Warsaw',
    });
  });

  it('defaults to canonical black while retaining previously saved palettes', () => {
    expect(defaultDisplayPreferences.screensaver.idleMinutes).toBe(1);
    expect(defaultDisplayPreferences.screensaver.background).toEqual({ kind: 'palette', palette: 'dark' });
    for (const palette of ['neutral', 'warm', 'dark']) {
      expect(
        displayPreferencesSchema.safeParse({
          ...defaultDisplayPreferences,
          screensaver: { ...defaultDisplayPreferences.screensaver, background: { kind: 'palette', palette } },
        }).success,
      ).toBe(true);
    }
  });

  it('rejects an enabled zero-length sleep window but allows disabling it', () => {
    const sleep = { ...defaultDisplayPreferences.sleep, endMinute: defaultDisplayPreferences.sleep.startMinute };
    expect(displayPreferencesSchema.safeParse({ ...defaultDisplayPreferences, sleep }).success).toBe(false);
    expect(displayPreferencesSchema.safeParse({ ...defaultDisplayPreferences, sleep: { ...sleep, enabled: false } }).success).toBe(true);
  });

  it('accepts only bounded opaque images or a built-in palette', () => {
    const withBackground = (background: unknown) => ({
      ...defaultDisplayPreferences,
      screensaver: { ...defaultDisplayPreferences.screensaver, background },
    });
    expect(displayPreferencesSchema.safeParse(withBackground({ kind: 'image', assetId: 'b802a409-3ba0-4b16-af12-e8dbba48c12e' })).success).toBe(true);
    expect(displayPreferencesSchema.safeParse(withBackground({ kind: 'image', assetId: 'https://example.com/background.jpg' })).success).toBe(false);
    expect(displayPreferencesSchema.safeParse(withBackground({ kind: 'palette', palette: 'neutral' })).success).toBe(true);
  });

  it('requires an expected revision before a settings write', () => {
    expect(settingsPatchSchema.safeParse({ display: defaultDisplayPreferences }).success).toBe(false);
    expect(settingsPatchSchema.safeParse({ expectedRevision: 2, display: defaultDisplayPreferences }).success).toBe(true);
    expect(settingsPatchSchema.safeParse({ expectedRevision: 2, secrets: 'private' }).success).toBe(false);
  });

  it('bounds a large unique slideshow within the native bridge size', () => {
    const ids = Array.from({ length: photoLimits.maxSlides }, (_, index) => '00000000-0000-4000-8000-' + String(index).padStart(12, '0'));
    const background = { kind: 'slideshow', assetIds: ids, intervalSeconds: 10800, fit: 'cover' };
    const display = { ...defaultDisplayPreferences, screensaver: { ...defaultDisplayPreferences.screensaver, background } };
    expect(displayPreferencesSchema.parse(display).screensaver.background).toEqual(background);
    expect(new TextEncoder().encode(JSON.stringify(display)).byteLength).toBeLessThan(photoLimits.maxNativeDisplayJsonChars);
    for (const invalid of [
      { ...background, assetIds: [] },
      { ...background, assetIds: [...ids, ids[0]] },
      { ...background, assetIds: [ids[0], ids[0]] },
      { ...background, intervalSeconds: 1 },
      { ...background, fit: 'stretch' },
    ]) {
      expect(displayPreferencesSchema.safeParse({ ...display, screensaver: { ...display.screensaver, background: invalid } }).success).toBe(false);
    }
  });
});
