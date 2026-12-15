import { defaultWeatherLocation, type WeatherSnapshot } from '../../../shared/schema';
import { clockTime, weatherLabel } from '../features/weather/weather';

export interface IceRisk {
  level: 'high' | 'possible';
  label: string;
}

const FREEZING_PRECIP_CODES = new Set([56, 57, 66, 67]);
const PRECIP_CODES = new Set([51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 71, 73, 75, 77, 80, 81, 82, 85, 86, 95, 96, 99]);

export function localHour(now: Date, timeZone = 'Europe/Warsaw'): number {
  const parts = new Intl.DateTimeFormat('en-GB', {
    timeZone,
    hour: '2-digit',
    hourCycle: 'h23',
  }).formatToParts(now);
  const hour = Number(parts.find(p => p.type === 'hour')?.value ?? '0');
  return Number.isFinite(hour) ? hour : 0;
}

export function isMorningWindow(now: Date, endHour = 10, timeZone = 'Europe/Warsaw', search = ''): boolean {
  if (search) {
    const query = new URLSearchParams(search);
    if (query.get('morning') === '1') return true;
    if (query.get('morning') === '0') return false;
  }
  const h = localHour(now, timeZone);
  return h >= 5 && h < endHour;
}

export function detectIceRisk(data: NonNullable<WeatherSnapshot['data']>, english = false): IceRisk | null {
  const { current, hourly } = data;
  const nextSix = hourly.slice(0, 6);

  if (
    FREEZING_PRECIP_CODES.has(current.code) ||
    nextSix.some(slot => FREEZING_PRECIP_CODES.has(slot.code))
  ) {
    return { level: 'high', label: english ? 'Freezing precipitation, very slippery' : 'Marznący opad — bardzo ślisko' };
  }

  const nearZeroNow = current.temperature <= 2.5 || current.feelsLike <= 0.5;
  const nearZeroSoon = nextSix.some(slot => slot.temperature <= 1.5);
  const wetSoon =
    PRECIP_CODES.has(current.code) ||
    nextSix.some(slot => slot.precipitationProbability >= 35 || PRECIP_CODES.has(slot.code));

  if ((nearZeroNow || nearZeroSoon) && wetSoon) {
    return { level: 'high', label: english ? 'Possible ice' : 'Uwaga: możliwa gołoledź' };
  }

  if (current.temperature <= 0.5 && (current.code === 45 || current.code === 48)) {
    return { level: 'possible', label: english ? 'Frost and slippery paths' : 'Szron i śliskie chodniki' };
  }

  return null;
}

export function rainSummary(data: NonNullable<WeatherSnapshot['data']>, timeZone = 'Europe/Warsaw', english = false): string {
  const { current, hourly } = data;
  if (PRECIP_CODES.has(current.code)) {
    const label = weatherLabel(current.code, current.isDay, english).toLowerCase();
    return english ? `Now ${label}` : `Teraz ${label}`;
  }
  const next12 = hourly.slice(0, 12);
  const rainSlot = next12.find(slot => slot.precipitationProbability >= 40 || PRECIP_CODES.has(slot.code));
  if (rainSlot) {
    const at = clockTime(rainSlot.at, timeZone);
    return `${english ? 'Rain possible around' : 'Możliwe opady ok.'} ${at} (${Math.round(rainSlot.precipitationProbability)}%)`;
  }
  return english ? 'No rain in the next few hours' : 'Bez opadów w najbliższych godzinach';
}

export function isWinterSeason(now: Date, timeZone = 'Europe/Warsaw'): boolean {
  const parts = new Intl.DateTimeFormat('en-GB', {
    timeZone,
    month: '2-digit',
    day: '2-digit',
  }).formatToParts(now);
  const month = Number(parts.find(p => p.type === 'month')?.value ?? '0');
  const day = Number(parts.find(p => p.type === 'day')?.value ?? '0');
  if (month === 11) return day >= 15;
  if (month === 12) return true;
  if (month === 1) return day <= 15;
  return false;
}

export function isWinterThemeActive(
  mode: 'auto' | 'on' | 'off' | undefined,
  now: Date,
  timeZone = 'Europe/Warsaw',
  search = '',
): boolean {
  if (search) {
    const query = new URLSearchParams(search);
    if (query.get('winter') === '1') return true;
    if (query.get('winter') === '0') return false;
  }
  if (mode === 'on') return true;
  if (mode === 'off') return false;
  return isWinterSeason(now, timeZone);
}

export function temperatureTone(tempC: number): 'freezing' | 'cold' | 'mild' | 'warm' | 'hot' {
  if (tempC <= 0) return 'freezing';
  if (tempC <= 7) return 'cold';
  if (tempC <= 16) return 'mild';
  if (tempC <= 24) return 'warm';
  return 'hot';
}

export function buildDemoWeatherSnapshot(now = new Date()): WeatherSnapshot {
  const hourMs = 3_600_000;
  const roundedStart = Math.floor(now.getTime() / hourMs) * hourMs;
  const hourly = Array.from({ length: 12 }, (_, idx) => {
    const at = new Date(roundedStart + idx * hourMs).toISOString();
    const temps = [1, 1, 2, 3, 4, 4, 3, 2, 1, 1, 0, 0];
    const probs = [20, 25, 35, 55, 65, 45, 25, 15, 10, 15, 20, 20];
    const codes = [3, 3, 3, 61, 61, 51, 3, 2, 2, 3, 3, 3];
    return {
      at,
      temperature: temps[idx] ?? 2,
      precipitationProbability: probs[idx] ?? 20,
      code: codes[idx] ?? 3,
    };
  });
  const dayIso = (offset: number) => {
    const d = new Date(now.getTime() + offset * 86_400_000);
    return d.toISOString().slice(0, 10);
  };
  return {
    schemaVersion: 1,
    status: 'connected',
    updatedAt: now.toISOString(),
    location: defaultWeatherLocation,
    attribution: 'Open-Meteo',
    errorCode: null,
    data: {
      current: {
        at: now.toISOString(),
        temperature: 1.2,
        feelsLike: -2.6,
        code: 3,
        windKmh: 19,
        isDay: true,
      },
      hourly,
      daily: [
        { date: dayIso(0), high: 4, low: 0, code: 61, sunrise: null, sunset: null, precipitationProbability: 65 },
        { date: dayIso(1), high: 5, low: 1, code: 2, sunrise: null, sunset: null, precipitationProbability: 20 },
        { date: dayIso(2), high: 3, low: -1, code: 3, sunrise: null, sunset: null, precipitationProbability: 30 },
        { date: dayIso(3), high: 2, low: -2, code: 71, sunrise: null, sunset: null, precipitationProbability: 55 },
      ],
    },
  };
}
