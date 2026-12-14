import { describe, expect, it } from 'vitest';
import { defaultWeatherLocation, weatherSnapshotSchema } from '../../src/features/cloud/schema';
import { clockTime, dayLabel, isDayAt, temperature, weatherKind, weatherLabel } from '../../src/features/cloud/weather';

describe('weather display', () => {
  it('maps WMO precipitation and cloud codes to readable labels', () => {
    expect(weatherKind(0)).toBe('clear');
    expect(weatherLabel(0, false)).toBe('Pogodne niebo');
    expect(weatherKind(45)).toBe('fog');
    expect(weatherKind(61)).toBe('rain');
    expect(weatherKind(73)).toBe('snow');
    expect(weatherKind(85)).toBe('snow');
    expect(weatherKind(99)).toBe('storm');
    expect(temperature(-2.8)).toBe('-3°');
  });
  it('uses sunrise and sunset for hourly night icons', () => {
    const snapshot = weatherSnapshotSchema.parse({
      schemaVersion: 1, status: 'connected', updatedAt: null, location: defaultWeatherLocation, attribution: 'Open-Meteo', errorCode: null,
      data: { current: { at: '2026-10-15T12:00:00Z', temperature: 14, feelsLike: 12, code: 0, windKmh: 12, isDay: true }, hourly: [],
        daily: [{ date: '2026-10-15', high: 14, low: 7, code: 0, sunrise: '2026-10-15T05:14:00Z', sunset: '2026-10-15T15:46:00Z', precipitationProbability: 0 }] },
    });
    expect(isDayAt('2026-10-15T12:00:00Z', snapshot)).toBe(true);
    expect(isDayAt('2026-10-15T16:00:00Z', snapshot)).toBe(false);
  });
  it('formats weather hours in the configured location timezone', () => {
    expect(clockTime('2026-10-15T12:00:00Z', 'Europe/Warsaw')).toBe('14:00');
    expect(clockTime('2026-10-15T12:00:00Z', 'America/New_York')).toBe('08:00');
  });
});
describe('forecast dates', () => {
  it('keeps tomorrow tied to the location calendar across daylight saving changes', () => {
    expect(dayLabel('2026-09-27', new Date('2026-09-26T11:30:00Z'), 'Pacific/Auckland')).toBe('Jutro');
  });
});
