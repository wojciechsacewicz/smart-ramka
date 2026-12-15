import { memo, useEffect } from 'react';
import type { WeatherSnapshot } from '../../../shared/schema';
import { clockTime, isDayAt, localDate, temperature, weatherLabel } from '../features/weather/weather';
import { WeatherIcon } from '../features/weather/WeatherIcon';
import { detectIceRisk, rainSummary, temperatureTone } from './weather-intel';

const AUTO_DISMISS_MS = 10_000;

const shortWeekday = ['pl-PL', 'en-GB'].map(locale => new Intl.DateTimeFormat(locale, {
  timeZone: 'UTC',
  weekday: 'short',
  day: 'numeric',
}));

function compactDayName(date: string, now: Date, timeZone: string, english: boolean): string {
  const today = localDate(now.toISOString(), timeZone);
  if (date === today) return english ? 'Today' : 'Dziś';
  const tmrw = new Date(`${today}T12:00:00Z`);
  tmrw.setUTCDate(tmrw.getUTCDate() + 1);
  if (date === tmrw.toISOString().slice(0, 10)) return english ? 'Tomorrow' : 'Jutro';
  const raw = shortWeekday[Number(english)]!.format(new Date(`${date}T12:00:00Z`)).replace('.', '');
  return raw.charAt(0).toUpperCase() + raw.slice(1);
}

export const WeatherOverlay = memo(function WeatherOverlay({
  open, english,
  weather,
  onLeaveNote,
  onClose,
}: {
  open: boolean;
  english: boolean;
  weather: WeatherSnapshot | null;
  onLeaveNote: () => void;
  onClose: () => void;
}) {
  useEffect(() => {
    if (!open) return;
    const timer = window.setTimeout(onClose, AUTO_DISMISS_MS);
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') onClose();
    };
    window.addEventListener('keydown', onKey);
    return () => {
      window.clearTimeout(timer);
      window.removeEventListener('keydown', onKey);
    };
  }, [open, onClose]);

  const data = weather?.data;
  if (!data) return null;

  const now = new Date();
  const tz = weather.location.timezone;
  const ice = detectIceRisk(data, english);
  const rain = rainSummary(data, tz, english);
  const hourly = data.hourly.slice(0, 8);
  const upcomingDays = data.daily.slice(0, 4);
  const nowTone = temperatureTone(data.current.temperature);

  return (
    <div
      className="sb-overlay-backdrop"
      data-open={open}
      role="dialog"
      aria-modal={open ? 'true' : undefined}
      aria-hidden={!open}
      aria-label={english ? 'Weather details' : 'Szczegółowa prognoza pogody'}
      onClick={onClose}
    >
      <div className="sb-overlay-sheet" onClick={e => e.stopPropagation()}>
        <div className="sb-overlay-progress" aria-hidden="true">
          <div className="sb-overlay-progress-bar" />
        </div>
        <header className="sb-overlay-head">
          <div className="sb-overlay-now">
            <WeatherIcon code={data.current.code} isDay={data.current.isDay} size={82} />
            <div>
              <div className="sb-overlay-temp-row">
                <strong className={`sb-overlay-temp sb-temp-tone--${nowTone}`}>
                  {temperature(data.current.temperature)}
                </strong>
                <span className="sb-overlay-city">{weather.location.label}</span>
              </div>
              <p className="sb-overlay-desc">
                {weatherLabel(data.current.code, data.current.isDay, english)} · {english ? 'feels like' : 'odczuwalna'}{' '}
                {temperature(data.current.feelsLike)} · {english ? 'wind' : 'wiatr'} {Math.round(data.current.windKmh)} km/h
              </p>
            </div>
          </div>
          <div className="sb-overlay-badges">
            {ice && (
              <span className="sb-ice-pill">
                <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" aria-hidden="true">
                  <path d="M12 2v20M2 12h20M4.9 4.9l14.2 14.2M19.1 4.9L4.9 19.1" />
                </svg>
                <span>{ice.label}</span>
              </span>
            )}
            <span className="sb-rain-pill">{rain}</span>
          </div>
        </header>

        <section className="sb-overlay-section" aria-label={english ? 'Hourly forecast' : 'Prognoza godzinowa'}>
          <div className="sb-hourly-grid">
            {hourly.map((slot, index) => (
              <div
                key={slot.at}
                className={`sb-hour-cell${index === 0 ? ' sb-hour-cell--now' : ''}`}
              >
                <span className="sb-hour-time">{index === 0 ? english ? 'Now' : 'Teraz' : clockTime(slot.at, tz)}</span>
                <WeatherIcon code={slot.code} isDay={slot.isDay ?? isDayAt(slot.at, weather)} size={42} />
                <strong className={`sb-hour-temp sb-temp-tone--${temperatureTone(slot.temperature)}`}>
                  {temperature(slot.temperature)}
                </strong>
                <span className="sb-hour-rain">
                  {slot.precipitationProbability >= 15 ? `${Math.round(slot.precipitationProbability)}%` : '—'}
                </span>
              </div>
            ))}
          </div>
        </section>

        <section className="sb-overlay-section" aria-label={english ? 'Coming days' : 'Najbliższe dni'}>
          <div className="sb-daily-grid">
            {upcomingDays.map(day => (
              <div key={day.date} className="sb-day-cell">
                <span className="sb-day-name">{compactDayName(day.date, now, tz, english)}</span>
                <WeatherIcon code={day.code} isDay size={28} />
                <span className="sb-day-range">
                  <strong>{temperature(day.high)}</strong>
                  <span>{temperature(day.low)}</span>
                </span>
                <span className="sb-day-rain">
                  {day.precipitationProbability >= 20 ? `${Math.round(day.precipitationProbability)}%` : ''}
                </span>
              </div>
            ))}
          </div>
        </section>

        <footer className="sb-overlay-footer">
          <button
            type="button"
            className="sb-action-btn sb-action-btn--primary"
            onClick={() => {
              onClose();
              onLeaveNote();
            }}
          >
            {english ? 'Leave a note' : 'Zostaw karteczkę'}
          </button>
        </footer>
      </div>
    </div>
  );
});
