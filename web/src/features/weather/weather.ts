import type { WeatherSnapshot } from '../../../../shared/schema';

export type WeatherKind = 'clear' | 'partly-cloudy' | 'cloudy' | 'fog' | 'rain' | 'snow' | 'storm';
export function weatherKind(code: number): WeatherKind {
  if (code === 0) return 'clear';
  if (code === 1 || code === 2) return 'partly-cloudy';
  if (code === 3) return 'cloudy';
  if (code === 45 || code === 48) return 'fog';
  if (code >= 95) return 'storm';
  if ((code >= 71 && code <= 77) || code === 85 || code === 86) return 'snow';
  return 'rain';
}
export function weatherLabel(code: number, isDay = true, english = false) {
  const kind = weatherKind(code);
  if (english) return { clear: 'Clear', 'partly-cloudy': 'Partly cloudy', cloudy: 'Cloudy',
    fog: 'Fog', rain: 'Rain', snow: 'Snow', storm: 'Thunderstorm' }[kind];
  const labels: Record<WeatherKind, string> = {
    clear: isDay ? 'Bezchmurnie' : 'Pogodne niebo', 'partly-cloudy': 'Przejaśnienia', cloudy: 'Pochmurno',
    fog: 'Mgła', rain: 'Deszcz', snow: 'Śnieg', storm: 'Burza',
  };
  return labels[kind];
}
export function temperature(value: number) { return Math.round(value) + '°'; }
const timeFormatters = new Map<string, Intl.DateTimeFormat>();
const dateFormatters = new Map<string, Intl.DateTimeFormat>();
const dayFormatter = new Intl.DateTimeFormat('pl-PL', { timeZone: 'UTC', weekday: 'short', day: 'numeric', month: 'short' });
export function clockTime(instant: string, timeZone = 'Europe/Warsaw') {
  let formatter = timeFormatters.get(timeZone);
  if (!formatter) {
    formatter = new Intl.DateTimeFormat('pl-PL', { timeZone, hour: '2-digit', minute: '2-digit' });
    timeFormatters.set(timeZone, formatter);
  }
  return formatter.format(new Date(instant));
}
export function localDate(instant: string, timeZone = 'Europe/Warsaw') {
  let formatter = dateFormatters.get(timeZone);
  if (!formatter) {
    formatter = new Intl.DateTimeFormat('en-CA', { timeZone, year: 'numeric', month: '2-digit', day: '2-digit' });
    dateFormatters.set(timeZone, formatter);
  }
  const parts = formatter.formatToParts(new Date(instant));
  return ['year', 'month', 'day'].map((type) => parts.find((part) => part.type === type)?.value).join('-');
}
export function dayLabel(date: string, now = new Date(), timeZone = 'Europe/Warsaw') {
  const today = localDate(now.toISOString(), timeZone);
  if (date === today) return 'Dzisiaj';
  const tomorrow = new Date(today + 'T12:00:00Z');
  tomorrow.setUTCDate(tomorrow.getUTCDate() + 1);
  if (date === tomorrow.toISOString().slice(0, 10)) return 'Jutro';
  return dayFormatter.format(new Date(date + 'T12:00:00Z'));
}
export function isDayAt(instant: string, snapshot: WeatherSnapshot) {
  const day = snapshot.data?.daily.find((entry) => entry.date === localDate(instant, snapshot.location.timezone));
  if (!day?.sunrise || !day.sunset) return snapshot.data?.current.isDay ?? true;
  const at = Date.parse(instant);
  return at >= Date.parse(day.sunrise) && at < Date.parse(day.sunset);
}
