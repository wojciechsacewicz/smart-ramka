import { z } from 'zod';
import { weatherDataSchema, type WeatherLocation } from '../../src/features/cloud/schema';
import { boundedFetch, CloudError } from './core';

const numbers = z.array(z.number()).max(200);
const upstreamSchema = z.object({
  current: z.object({ time: z.number(), temperature_2m: z.number(), apparent_temperature: z.number(), weather_code: z.number().int(), wind_speed_10m: z.number(), is_day: z.number().int().min(0).max(1) }),
  hourly: z.object({ time: numbers, temperature_2m: numbers, precipitation_probability: numbers, weather_code: numbers, is_day: z.array(z.union([z.literal(0), z.literal(1)])).max(200).optional() }),
  daily: z.object({ time: numbers, temperature_2m_max: numbers, temperature_2m_min: numbers, weather_code: numbers, sunrise: z.array(z.number().nullable()), sunset: z.array(z.number().nullable()), precipitation_probability_max: numbers }),
});
export async function fetchWeather(location: WeatherLocation) {
  const url = new URL('https://api.open-meteo.com/v1/forecast');
  const params = {
    latitude: String(location.latitude), longitude: String(location.longitude), timezone: location.timezone,
    current: 'temperature_2m,apparent_temperature,weather_code,wind_speed_10m,is_day',
    hourly: 'temperature_2m,precipitation_probability,weather_code,is_day',
    daily: 'temperature_2m_max,temperature_2m_min,weather_code,sunrise,sunset,precipitation_probability_max',
    forecast_days: '7', timeformat: 'unixtime', wind_speed_unit: 'kmh', temperature_unit: 'celsius',
  };
  for (const [key, value] of Object.entries(params)) url.searchParams.set(key, value);
  try {
    const data = upstreamSchema.parse(JSON.parse(await boundedFetch(url, 262_144)));
    const iso = (seconds: number) => new Date(seconds * 1000).toISOString();
    const dates = new Intl.DateTimeFormat('en-CA', { timeZone: location.timezone, year: 'numeric', month: '2-digit', day: '2-digit' });
    const localDate = (seconds: number) => {
      const parts = dates.formatToParts(new Date(seconds * 1000));
      const part = (name: string) => parts.find((entry) => entry.type === name)?.value;
      return `${part('year')}-${part('month')}-${part('day')}`;
    };
    return weatherDataSchema.parse({
      current: { at: iso(data.current.time), temperature: data.current.temperature_2m, feelsLike: data.current.apparent_temperature, code: data.current.weather_code, windKmh: data.current.wind_speed_10m, isDay: data.current.is_day === 1 },
      hourly: data.hourly.time.flatMap((time, index) => time < data.current.time ? [] : [{ at: iso(time), temperature: data.hourly.temperature_2m[index], precipitationProbability: data.hourly.precipitation_probability[index], code: data.hourly.weather_code[index], isDay: data.hourly.is_day?.[index] === undefined ? undefined : data.hourly.is_day[index] === 1 }]),
      daily: data.daily.time.slice(0, 7).map((time, index) => ({ date: localDate(time), high: data.daily.temperature_2m_max[index], low: data.daily.temperature_2m_min[index], code: data.daily.weather_code[index], sunrise: data.daily.sunrise[index] ? iso(data.daily.sunrise[index]) : null, sunset: data.daily.sunset[index] ? iso(data.daily.sunset[index]) : null, precipitationProbability: data.daily.precipitation_probability_max[index] })),
    });
  } catch (error) {
    if (error instanceof CloudError) throw error;
    throw new CloudError('invalid_weather_response', 502);
  }
}
