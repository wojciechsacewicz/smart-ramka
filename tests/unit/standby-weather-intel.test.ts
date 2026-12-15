import { describe, expect, it } from 'vitest';
import { extractPhotoStageConfig } from '../../web/src/standby/PhotoStage';
import {
  buildDemoWeatherSnapshot,
  detectIceRisk,
  isMorningWindow,
  isWinterSeason,
  isWinterThemeActive,
  rainSummary,
  temperatureTone,
} from '../../web/src/standby/weather-intel';

describe('standby weather intelligence', () => {
  it('recognizes morning window before 10:00 Warsaw time and honors query overrides', () => {
    const morning = new Date('2026-12-08T07:30:00Z');
    const midday = new Date('2026-12-08T11:30:00Z');

    expect(isMorningWindow(morning, 10, 'Europe/Warsaw')).toBe(true);
    expect(isMorningWindow(midday, 10, 'Europe/Warsaw')).toBe(false);
    expect(isMorningWindow(midday, 10, 'Europe/Warsaw', '?morning=1')).toBe(true);
    expect(isMorningWindow(morning, 10, 'Europe/Warsaw', '?morning=0')).toBe(false);
  });

  it('detects black-ice risk when near zero with upcoming precipitation', () => {
    const demo = buildDemoWeatherSnapshot(new Date('2026-12-08T07:30:00Z'));
    expect(demo.data).not.toBeNull();
    const risk = detectIceRisk(demo.data!);
    expect(risk).not.toBeNull();
    expect(risk?.level).toBe('high');
  });

  it('returns null ice risk on warm dry days', () => {
    const demo = buildDemoWeatherSnapshot(new Date('2026-07-10T07:30:00Z'));
    const warm = {
      ...demo.data!,
      current: { ...demo.data!.current, temperature: 21, feelsLike: 21, code: 0 },
      hourly: demo.data!.hourly.map(slot => ({ ...slot, temperature: 22, precipitationProbability: 5, code: 0 })),
    };
    expect(detectIceRisk(warm)).toBeNull();
    expect(rainSummary(warm)).toContain('Bez opadów');
  });

  it('extracts photo stage config with 3h default and custom slideshow intervals', () => {
    expect(extractPhotoStageConfig({ kind: 'palette', palette: 'dark' })).toEqual({
      assetIds: [],
      intervalMs: 10_800_000,
      fit: 'cover',
    });
    expect(
      extractPhotoStageConfig({
        kind: 'slideshow',
        assetIds: ['11111111-1111-4111-8111-111111111111'],
        intervalSeconds: 10800,
        fit: 'cover',
      }),
    ).toEqual({
      assetIds: ['11111111-1111-4111-8111-111111111111'],
      intervalMs: 10_800_000,
      fit: 'cover',
    });
  });

  it('enables winter theme automatically from Nov 15 through Jan 15 and maps temperature tones', () => {
    expect(isWinterSeason(new Date('2026-11-14T12:00:00Z'))).toBe(false);
    expect(isWinterSeason(new Date('2026-11-15T12:00:00Z'))).toBe(true);
    expect(isWinterSeason(new Date('2026-12-08T12:00:00Z'))).toBe(true);
    expect(isWinterSeason(new Date('2027-01-15T12:00:00Z'))).toBe(true);
    expect(isWinterSeason(new Date('2027-01-16T12:00:00Z'))).toBe(false);
    expect(isWinterThemeActive('off', new Date('2026-12-08T12:00:00Z'))).toBe(false);
    expect(isWinterThemeActive('on', new Date('2026-07-08T12:00:00Z'))).toBe(true);
    expect(temperatureTone(-2)).toBe('freezing');
    expect(temperatureTone(1)).toBe('cold');
    expect(temperatureTone(12)).toBe('mild');
    expect(temperatureTone(21)).toBe('warm');
    expect(temperatureTone(28)).toBe('hot');
  });
});
