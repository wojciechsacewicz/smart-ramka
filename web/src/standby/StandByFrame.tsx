import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { defaultDisplayPreferences, type FrameNote } from '../../../shared/schema';
import { temperature, weatherLabel } from '../features/weather/weather';
import { WeatherIcon } from '../features/weather/WeatherIcon';
import { solarTheme } from '../features/theme/solar';
import { NoteComposer } from './NoteComposer';
import { PerfHud } from './PerfHud';
import { PhotoStage, extractPhotoStageConfig } from './PhotoStage';
import { SlotClock } from './SlotClock';
import { WeatherOverlay } from './WeatherOverlay';
import { WinterOverlay } from './WinterOverlay';
import { buildDemoWeatherSnapshot, detectIceRisk, isMorningWindow, isWinterThemeActive, rainSummary, temperatureTone } from './weather-intel';
import './standby.css';

export function StandByFrame() {
  const [now, setNow] = useState(() => new Date());
  const [overlayOpen, setOverlayOpen] = useState(false);
  const [noteComposerOpen, setNoteComposerOpen] = useState(false);
  const [noteConfirmDiscard, setNoteConfirmDiscard] = useState(false);
  const [noteConfirmKey, setNoteConfirmKey] = useState(0);
  const [departingNote, setDepartingNote] = useState<FrameNote | null>(null);
  const [demoNote, setDemoNote] = useState<FrameNote | null>(null);
  const noteConfirmTimer = useRef<number>(0);
  const noteDismissTimer = useRef<number>(0);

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

  const display = defaultDisplayPreferences;
  const search = typeof window !== 'undefined' ? window.location.search : '';
  const query = new URLSearchParams(search);
  const english = query.get('lang') === 'en';
  useEffect(() => { document.documentElement.lang = english ? 'en' : 'pl'; }, [english]);

  const photoConfig = useMemo(
    () => extractPhotoStageConfig(display.screensaver.background),
    [display.screensaver.background],
  );

  const themeParam = query.get('theme');
  const theme: 'day' | 'night' = themeParam === 'day' || themeParam === 'night' ? themeParam : solarTheme(now);

  const weather = useMemo(() => buildDemoWeatherSnapshot(now), [now]);

  const winterActive = isWinterThemeActive(
    display.screensaver.winterTheme,
    now,
    weather.location.timezone,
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

  const morning = isMorningWindow(now, 10, weather.location.timezone, search);
  const currentWeather = weather.data?.current ?? null;
  const iceRisk = weather.data ? detectIceRisk(weather.data, english) : null;
  const rainLine = weather.data ? rainSummary(weather.data, weather.location.timezone, english) : null;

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
    setDemoNote(nextNote);
    return true;
  }, []);

  const savedNote = useMemo(() => {
    if (!demoNote) return null;
    if (demoNote.expiresAt && Date.parse(demoNote.expiresAt) <= now.getTime()) return null;
    return demoNote;
  }, [demoNote, now]);

  const activeNote = savedNote ?? departingNote;
  const noteDismissing = !!departingNote;

  const openWeatherOverlay = useCallback(() => {
    if (weather.data) setOverlayOpen(true);
  }, [weather]);

  const closeWeatherOverlay = useCallback(() => {
    setOverlayOpen(false);
  }, []);

  const openNoteComposer = useCallback(() => {
    setNoteComposerOpen(true);
  }, []);

  const closeNoteComposer = useCallback(() => {
    setNoteComposerOpen(false);
  }, []);

  const handlePinnedNoteTap = useCallback((event: React.MouseEvent) => {
    event.stopPropagation();
    if (noteConfirmDiscard || noteDismissing) return;
    setNoteConfirmKey(k => k + 1);
    setNoteConfirmDiscard(true);
    window.clearTimeout(noteConfirmTimer.current);
    noteConfirmTimer.current = window.setTimeout(() => {
      setNoteConfirmDiscard(false);
    }, 3000);
  }, [noteConfirmDiscard, noteDismissing]);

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
  const perfHudEnabled = query.get('perf') === '1';

  return (
    <main
      className={`sb-root sb-root--${clockPreset}`}
      data-theme={theme}
      data-winter={winterActive}
      data-overlay-open={anyModalOpen}
      onClick={anyModalOpen ? undefined : openWeatherOverlay}
      aria-label="Smart Ramka"
    >
      <PhotoStage config={photoConfig} />
      {winterActive && <WinterOverlay />}
      {perfHudEnabled && <PerfHud />}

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
              <span className="sb-morning-city">{weather.location.label}</span>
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
        english={english}
        open={noteComposerOpen}
        onSave={persistNote}
        saving={false}
        onClose={closeNoteComposer}
      />
    </main>
  );
}
