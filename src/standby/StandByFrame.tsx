import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { defaultDisplayPreferences, type FrameNote } from '../features/cloud/schema';
import { saveFrameNote, useFrameSettings, useWeather } from '../features/cloud/use-cloud-data';
import { temperature, weatherLabel } from '../features/cloud/weather';
import { WeatherIcon } from '../features/cloud/WeatherIcon';
import { solarTheme } from '../features/theme/solar';
import { NoteComposer } from './NoteComposer';
import { PerfHud } from './PerfHud';
import { PhotoStage, extractPhotoStageConfig } from './PhotoStage';
import { SlotClock } from './SlotClock';
import { WeatherOverlay } from './WeatherOverlay';
import { WinterOverlay } from './WinterOverlay';
import { buildDemoWeatherSnapshot, detectIceRisk, isMorningWindow, isWinterThemeActive, rainSummary, temperatureTone } from './weather-intel';
import './standby.css';

declare const __SMART_RAMKA_BUILD__: string;
const NIGHT_UPDATE_CHECK_MS = 15 * 60 * 1000;

function isInsideSleepWindow(now: Date, startMinute: number, endMinute: number, timeZone = 'Europe/Warsaw'): boolean {
  const parts = new Intl.DateTimeFormat('en-GB', {
    timeZone,
    hour: '2-digit',
    minute: '2-digit',
    hourCycle: 'h23',
  }).formatToParts(now);
  const h = Number(parts.find(p => p.type === 'hour')?.value ?? '0');
  const m = Number(parts.find(p => p.type === 'minute')?.value ?? '0');
  const current = h * 60 + m;
  if (startMinute < endMinute) return current >= startMinute && current < endMinute;
  return current >= startMinute || current < endMinute;
}

export function StandByFrame() {
  const navigate = useNavigate();
  const [now, setNow] = useState(() => new Date());
  const [overlayOpen, setOverlayOpen] = useState(false);
  const [noteComposerOpen, setNoteComposerOpen] = useState(false);
  const [noteConfirmDiscard, setNoteConfirmDiscard] = useState(false);
  const [noteConfirmKey, setNoteConfirmKey] = useState(0);
  const [departingNote, setDepartingNote] = useState<FrameNote | null>(null);
  const [demoNote, setDemoNote] = useState<FrameNote | null>(null);
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState('');
  const pairHoldTimer = useRef<number>(0);
  const noteConfirmTimer = useRef<number>(0);
  const noteDismissTimer = useRef<number>(0);

  const { state: weatherState } = useWeather();
  const { state: settingsState } = useFrameSettings();

  // Exact minute boundary clock tick — never drifts, zero unnecessary renders.
  useEffect(() => {
    let timer = 0;
    const schedule = () => {
      const wait = 60_000 - (Date.now() % 60_000) + 20;
      timer = window.setTimeout(() => {
        setNow(new Date());
        schedule();
      }, wait);
    };
    schedule();
    return () => window.clearTimeout(timer);
  }, []);

  const display = settingsState.kind === 'ready' ? settingsState.data.display : defaultDisplayPreferences;
  const settings = settingsState.kind === 'ready' ? settingsState.data : null;
  const language = settings?.household?.language ?? (import.meta.env.DEV ? new URLSearchParams(window.location.search).get('lang') : null);
  const english = language === 'en';
  const location = settings?.household ? settings.weatherLocation : undefined;
  useEffect(() => { document.documentElement.lang = english ? 'en' : 'pl'; }, [english]);
  const settingsRevision = settingsState.kind === 'ready' ? settingsState.data.revision : null;
  const photoConfig = useMemo(
    () => extractPhotoStageConfig(display.screensaver.background),
    [display.screensaver.background],
  );

  const search = typeof window !== 'undefined' ? window.location.search : '';
  const query = new URLSearchParams(search);
  const themeParam = query.get('theme');
  const theme: 'day' | 'night' = themeParam === 'day' || themeParam === 'night' ? themeParam : solarTheme(now, location?.latitude, location?.longitude);

  useEffect(() => {
    if (import.meta.env.DEV) return;
    let active = true;
    const check = async () => {
      if (!active) return;
      const sleep = display.sleep;
      if (sleep.enabled && !isInsideSleepWindow(new Date(), sleep.startMinute, sleep.endMinute, sleep.timezone)) {
        return;
      }
      try {
        const res = await fetch(`/ramka/version.json?ts=${Date.now()}`, { cache: 'no-store' });
        if (!res.ok || !active) return;
        const meta = (await res.json()) as { version?: unknown };
        if (active && typeof meta.version === 'string' && meta.version !== __SMART_RAMKA_BUILD__) {
          window.location.reload();
        }
      } catch {
        // Stay running on current bundle when offline.
      }
    };
    const id = window.setInterval(() => { void check(); }, NIGHT_UPDATE_CHECK_MS);
    return () => {
      active = false;
      window.clearInterval(id);
    };
  }, [display.sleep]);

  const weather = useMemo(() => {
    if (weatherState.kind === 'ready' && weatherState.data.data) return weatherState.data;
    if (import.meta.env.DEV) return buildDemoWeatherSnapshot(now);
    return null;
  }, [weatherState, now]);

  const winterActive = isWinterThemeActive(
    display.screensaver.winterTheme,
    now,
    location?.timezone ?? weather?.location.timezone ?? display.sleep.timezone,
    search,
  );

  const clockPreset: 'corner' | 'center' =
    query.get('clock') === 'center'
      ? 'center'
      : query.get('clock') === 'corner'
        ? 'corner'
        : display.screensaver.clock && Math.abs(display.screensaver.clock.x - 50) < 10 && Math.abs(display.screensaver.clock.y - 50) < 10 && display.screensaver.clock.scale >= 1.2
          ? 'center'
          : 'corner';

  const morning = isMorningWindow(now, 10, location?.timezone ?? weather?.location.timezone ?? display.sleep.timezone, search);
  const currentWeather = weather?.data?.current ?? null;
  const iceRisk = weather?.data ? detectIceRisk(weather.data, english) : null;
  const rainLine = weather?.data ? rainSummary(weather.data, weather.location.timezone, english) : null;

  const tempTone = currentWeather ? temperatureTone(currentWeather.temperature) : 'mild';

  const compactWeatherNode =
    !morning && currentWeather ? (
      <span className="sb-compact-weather">
        <WeatherIcon code={currentWeather.code} isDay={currentWeather.isDay} size={42} />
        <span className={`sb-temp-tone sb-temp-tone--${tempTone}`}>{temperature(currentWeather.temperature)}</span>
        <span className="sb-compact-label">{weatherLabel(currentWeather.code, currentWeather.isDay, english)}</span>
      </span>
    ) : null;

  const persistNote = useCallback(async (nextNote: FrameNote | null) => {
    if (saving) return false;
    setSaveError('');
    if (settingsRevision === null && import.meta.env.DEV && settingsState.kind === 'error') {
      setDemoNote(nextNote);
      return true;
    }
    if (settingsRevision === null) {
      setSaveError(english ? 'Settings unavailable. Try again.' : 'Ustawienia niedostępne. Spróbuj ponownie.');
      return false;
    }
    setSaving(true);
    try {
      await saveFrameNote(settingsRevision, display, nextNote);
      return true;
    } catch {
      setSaveError(english ? 'Could not save note. Try again.' : 'Nie zapisano karteczki. Spróbuj ponownie.');
      return false;
    } finally {
      setSaving(false);
    }
  }, [display, settingsRevision, settingsState.kind, saving, english]);

  const savedNote = useMemo(() => {
    const candidate = settingsRevision === null ? demoNote : display.screensaver.note;
    if (!candidate) return null;
    if (candidate.expiresAt && Date.parse(candidate.expiresAt) <= now.getTime()) return null;
    return candidate;
  }, [display.screensaver.note, demoNote, settingsRevision, now]);

  const activeNote = savedNote ?? departingNote;
  const noteDismissing = !!departingNote;

  const openWeatherOverlay = useCallback(() => {
    if (weather?.data) setOverlayOpen(true);
  }, [weather]);

  const closeWeatherOverlay = useCallback(() => {
    setOverlayOpen(false);
  }, []);

  const openNoteComposer = useCallback(() => {
    setSaveError('');
    setNoteComposerOpen(true);
  }, []);

  const closeNoteComposer = useCallback(() => {
    setSaveError('');
    setNoteComposerOpen(false);
  }, []);

  const handlePinnedNoteTap = useCallback((event: React.MouseEvent) => {
    event.stopPropagation();
    if (saving || noteConfirmDiscard || noteDismissing) return;
    setNoteConfirmKey(k => k + 1);
    setNoteConfirmDiscard(true);
    window.clearTimeout(noteConfirmTimer.current);
    noteConfirmTimer.current = window.setTimeout(() => {
      setNoteConfirmDiscard(false);
    }, 3000);
  }, [saving, noteConfirmDiscard, noteDismissing]);

  const cancelNoteDiscard = useCallback((event: React.MouseEvent) => {
    event.stopPropagation();
    window.clearTimeout(noteConfirmTimer.current);
    setNoteConfirmDiscard(false);
  }, []);

  const confirmNoteDiscard = useCallback((event: React.MouseEvent) => {
    event.stopPropagation();
    window.clearTimeout(noteConfirmTimer.current);
    setNoteConfirmDiscard(false);
    void persistNote(null).then(ok => {
      if (!ok) return;
      setDepartingNote(activeNote);
      window.clearTimeout(noteDismissTimer.current);
      noteDismissTimer.current = window.setTimeout(() => setDepartingNote(null), 220);
    });
  }, [activeNote, persistNote]);

  useEffect(() => () => {
    window.clearTimeout(noteConfirmTimer.current);
    window.clearTimeout(noteDismissTimer.current);
  }, []);

  const anyModalOpen = overlayOpen || noteComposerOpen;
  const perfHudEnabled = import.meta.env.DEV && query.get('perf') === '1';

  const startPairHold = useCallback((event: React.PointerEvent) => {
    event.stopPropagation();
    window.clearTimeout(pairHoldTimer.current);
    pairHoldTimer.current = window.setTimeout(() => {
      navigate('/pair');
    }, 2200);
  }, [navigate]);

  const cancelPairHold = useCallback((event: React.PointerEvent) => {
    event.stopPropagation();
    window.clearTimeout(pairHoldTimer.current);
  }, []);

  return (
    <main
      className={`sb-root sb-root--${clockPreset}`}
      data-theme={theme}
      data-winter={winterActive}
      data-overlay-open={anyModalOpen}
      onClick={anyModalOpen ? undefined : openWeatherOverlay}
      aria-label="Smart Ramka"
    >
      {saveError && <div role="alert" style={{ position: 'absolute', top: 12, zIndex: 100, padding: 12, background: '#442020', color: 'white' }}>{saveError}</div>}
      <PhotoStage config={photoConfig} />
      {winterActive && <WinterOverlay />}
      {perfHudEnabled && <PerfHud />}
      <div
        className="sb-pair-hotspot"
        aria-hidden="true"
        onPointerDown={startPairHold}
        onPointerUp={cancelPairHold}
        onPointerCancel={cancelPairHold}
        onPointerLeave={cancelPairHold}
        onClick={e => e.stopPropagation()}
      />

      <div className="sb-hud">
        <SlotClock
          now={now}
          english={english}
          timeZone={display.sleep.timezone}
          preset={clockPreset}
          showDate={display.screensaver.clock?.showDate ?? true}
          compactMeta={compactWeatherNode}
        />

        {morning && currentWeather && (
          <section className="sb-morning-card" aria-label={english ? 'Morning weather' : 'Poranna pogoda'}>
            <div className="sb-morning-top">
              <div className="sb-morning-temp-wrap">
                <WeatherIcon code={currentWeather.code} isDay={currentWeather.isDay} size={64} />
                <strong className={`sb-morning-temp sb-temp-tone--${tempTone}`}>{temperature(currentWeather.temperature)}</strong>
              </div>
              <span className="sb-morning-city">{weather?.location.label ?? ''}</span>
            </div>
            <p className="sb-morning-sub">
              {english ? 'Feels like' : 'Odczuwalna'} {temperature(currentWeather.feelsLike)} · {rainLine}
            </p>
            {iceRisk && (
              <div className={`sb-ice-alert sb-ice-alert--${iceRisk.level}`} role="status">
                <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" aria-hidden="true">
                  <path d="M12 2v20M2 12h20M4.9 4.9l14.2 14.2M19.1 4.9L4.9 19.1" />
                </svg>
                <span>{iceRisk.label}</span>
              </div>
            )}
          </section>
        )}
      </div>

      {activeNote && !anyModalOpen && (
        <aside
          className={`sb-pinned-note${activeNote.drawing ? ' sb-pinned-note--drawing' : ''}`}
          data-confirm={noteConfirmDiscard}
          data-dismissing={noteDismissing}
          aria-label={english ? 'Household note' : 'Karteczka domowa'}
          onClick={handlePinnedNoteTap}
        >
          {activeNote.drawing ? (
            <img src={activeNote.drawing} alt={english ? 'Handwritten note' : 'Ręczna karteczka'} className="sb-pinned-note-img" />
          ) : (
            <p className="sb-pinned-note-text">{activeNote.text}</p>
          )}
          <div className="sb-note-confirm" data-open={noteConfirmDiscard} aria-hidden={!noteConfirmDiscard}>
            <button
              type="button"
              className="sb-note-circle sb-note-circle--cancel"
              aria-label={english ? 'Cancel removal' : 'Anuluj usuwanie'}
              tabIndex={noteConfirmDiscard ? 0 : -1}
              onClick={cancelNoteDiscard}
            >
              <svg className="sb-note-confirm-ring" viewBox="0 0 64 64" aria-hidden="true">
                <circle className="sb-note-confirm-track" cx="32" cy="32" r="28" />
                {noteConfirmDiscard && (
                  <circle key={noteConfirmKey} className="sb-note-confirm-arc" cx="32" cy="32" r="28" />
                )}
              </svg>
              <svg width="26" height="26" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.1" strokeLinecap="round" aria-hidden="true">
                <path d="M6 6l12 12M18 6 6 18" />
              </svg>
            </button>

            <button
              type="button"
              className="sb-note-circle sb-note-circle--trash"
              aria-label={english ? 'Remove note' : 'Usuń karteczkę'}
              tabIndex={noteConfirmDiscard ? 0 : -1}
              onClick={confirmNoteDiscard}
            >
              <svg width="26" height="26" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.1" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                <path d="M3 6h18" />
                <path d="M8 6V4a1 1 0 0 1 1-1h6a1 1 0 0 1 1 1v2" />
                <path d="M19 6l-1 14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2L5 6" />
                <path d="M10 11v6M14 11v6" />
              </svg>
            </button>
          </div>
        </aside>
      )}

      <WeatherOverlay
        english={english}
        open={overlayOpen}
        weather={weather}
        onLeaveNote={openNoteComposer}
        onClose={closeWeatherOverlay}
      />

      <NoteComposer
        shortcuts={settings?.household?.shortcuts}
        english={english}
        open={noteComposerOpen}
        onSave={persistNote}
        saving={saving}
        onClose={closeNoteComposer}
      />
    </main>
  );
}
