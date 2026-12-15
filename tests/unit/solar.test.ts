import { describe, expect, it } from 'vitest';
import { getSolarTimes, solarTheme, formatSolarTime, nextSunrise } from '../../web/src/features/theme/solar';

describe('Solar theme in Warsaw', () => {
  it('uses sunrise and sunset, not a fixed hourly interval', () => {
    const day = new Date('2026-10-13T12:00:00+02:00');
    const night = new Date('2026-10-13T22:00:00+02:00');
    expect(solarTheme(day)).toBe('day');
    expect(solarTheme(night)).toBe('night');
  });
  it('switches just around actual calculated boundaries', () => {
    const { sunrise,sunset } = getSolarTimes(new Date('2026-10-13T13:00:00+02:00'));
    expect(sunrise.getTime()).toBeLessThan(sunset.getTime());
    expect(solarTheme(new Date(sunrise.getTime()-60_000))).toBe('night');
    expect(solarTheme(new Date(sunrise.getTime()+60_000))).toBe('day');
    expect(solarTheme(new Date(sunset.getTime()-60_000))).toBe('day');
    expect(solarTheme(new Date(sunset.getTime()+60_000))).toBe('night');
  });
  it('shows the upcoming sunrise before dawn and after sunset', () => {
    const dawn = new Date('2026-10-15T03:00:00Z');
    const evening = new Date('2026-10-15T20:00:00Z');
    expect(nextSunrise(dawn)).toEqual(getSolarTimes(dawn).sunrise);
    expect(nextSunrise(evening)).toEqual(getSolarTimes(new Date('2026-10-16T12:00:00Z')).sunrise);
    expect(nextSunrise(evening).getTime()).toBeGreaterThan(evening.getTime());
  });
  it('formats the time in Warsaw timezone', () => {
    expect(formatSolarTime(new Date('2026-10-13T18:00:00Z'))).toMatch(/20:00/);
  });
});
