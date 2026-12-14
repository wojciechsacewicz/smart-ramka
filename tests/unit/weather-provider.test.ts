import { afterEach, describe, expect, it, vi } from 'vitest';
import { fetchWeather } from '../../worker/cloud/weather';
import { defaultWeatherLocation } from '../../src/features/cloud/schema';

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });
describe('Open-Meteo normalization', () => {
  it('requests a fixed weather origin and returns Celsius current/hourly/daily data with local day boundaries', async () => {
    const seconds = Date.parse('2026-10-15T12:00:00Z') / 1000;
    const fetcher = vi.fn(async (input: string) => {
      const url = new URL(input);
      expect(url.origin).toBe('https://api.open-meteo.com');
      expect(url.searchParams.get('timezone')).toBe('Europe/Warsaw');
      expect(url.searchParams.get('timeformat')).toBe('unixtime');
      return new Response(JSON.stringify({ current: { time: seconds, temperature_2m: 13, apparent_temperature: 11, weather_code: 3, wind_speed_10m: 15, is_day: 1 }, hourly: { time: [seconds - 3600, seconds, seconds + 3600], temperature_2m: [12, 13, 14], precipitation_probability: [0, 10, 20], weather_code: [3, 3, 2] }, daily: { time: [Date.parse('2026-10-14T22:00:00Z') / 1000], temperature_2m_max: [15], temperature_2m_min: [6], weather_code: [3], sunrise: [seconds - 20_000], sunset: [seconds + 20_000], precipitation_probability_max: [20] } }));
    });
    vi.stubGlobal('fetch', fetcher);
    const data = await fetchWeather(defaultWeatherLocation);
    expect(data.current).toMatchObject({ at: '2026-10-15T12:00:00.000Z', temperature: 13, feelsLike: 11, isDay: true });
    expect(data.hourly).toHaveLength(2);
    expect(data.daily[0].date).toBe('2026-10-15');
  });
});
