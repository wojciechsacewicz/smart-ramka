import { defaultWeatherLocation } from '../../../../shared/schema';
import SunCalc from 'suncalc';

export type DisplayTheme = 'day' | 'night';
export const FRAME_LOCATION = {
  name: defaultWeatherLocation.label,
  lat: defaultWeatherLocation.latitude,
  lon: defaultWeatherLocation.longitude,
  timeZone: defaultWeatherLocation.timezone,
} as const;

export function getSolarTimes(at: Date, lat: number = FRAME_LOCATION.lat, lon: number = FRAME_LOCATION.lon) {
  const times = SunCalc.getTimes(at, lat, lon);
  return { sunrise: times.sunrise, sunset: times.sunset };
}

export function nextSunrise(at: Date): Date {
  const { sunrise } = getSolarTimes(at);
  return at < sunrise ? sunrise : getSolarTimes(new Date(at.getTime() + 86_400_000)).sunrise;
}

export function solarTheme(at: Date, lat: number = FRAME_LOCATION.lat, lon: number = FRAME_LOCATION.lon): DisplayTheme {
  const { sunrise, sunset } = getSolarTimes(at, lat, lon);
  if (Number.isNaN(sunrise.getTime()) || Number.isNaN(sunset.getTime())) return 'day';
  return at >= sunrise && at < sunset ? 'day' : 'night';
}

export function formatSolarTime(date: Date): string {
  return new Intl.DateTimeFormat('pl-PL', {
    timeZone: FRAME_LOCATION.timeZone, hour:'2-digit', minute:'2-digit',
  }).format(date);
}
