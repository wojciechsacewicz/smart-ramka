import { fontFace } from '../font';
import { randomToken } from './core';

import { shortcutDefaults } from '../../src/features/cloud/household';

export function setupPage(head = false, english = false): Response {
  const nonce = randomToken(16);
  return new Response(head ? null : (english ? englishHtml : polishHtml).split('__NONCE__').join(nonce), {
    headers: {
      'Content-Type': 'text/html; charset=utf-8',
      'Cache-Control': 'private, no-store',
      'Referrer-Policy': 'no-referrer',
      'X-Content-Type-Options': 'nosniff',
      'Content-Security-Policy': `default-src 'none'; script-src 'nonce-${nonce}'; style-src 'nonce-${nonce}'; font-src 'self'; connect-src 'self'; img-src 'self' blob:; form-action 'none'; base-uri 'none'; frame-ancestors 'none'`,
      'Permissions-Policy': 'camera=(), microphone=(), geolocation=()',
    },
  });
}

function page(english: boolean) {
  const t = (pl: string, en: string) => english ? en : pl;
  return String.raw`<!doctype html>
<html lang="${english ? 'en' : 'pl'}">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="theme-color" content="#090a0d">
<meta name="color-scheme" content="dark">
<title>${t('Smart Ramka · Ustawienia', 'Smart Ramka · Settings')}</title>
<style nonce="__NONCE__">
${fontFace}
:root {
  --font: Intern, system-ui, sans-serif;
  --bg: #090a0d;
  --card: #14161c;
  --card-2: #1c1f27;
  --line: rgba(255,255,255,0.12);
  --ink: #f5f5f7;
  --muted: rgba(245,245,247,0.62);
  --accent: #0a84ff;
  --accent-ink: #ffffff;
  --danger: #ff453a;
  --ok: #30d158;
  --ease-out: cubic-bezier(0.23, 1, 0.32, 1);
}
* { box-sizing: border-box; }
body {
  margin: 0;
  padding: 20px 16px max(32px, env(safe-area-inset-bottom));
  background: var(--bg);
  color: var(--ink);
  font-family: var(--font);
  -webkit-font-smoothing: antialiased;
}
main { max-width: 540px; margin: 0 auto; }
header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 22px;
}
.brand {
  font-size: 13px;
  font-weight: 700;
  letter-spacing: 0.08em;
  text-transform: uppercase;
  color: var(--muted);
}
.step { font-size: 13px; color: var(--muted); }
h1 {
  font-size: 32px;
  font-weight: 700;
  letter-spacing: -0.03em;
  margin: 0 0 12px;
}
h2 {
  font-size: 19px;
  font-weight: 650;
  letter-spacing: -0.02em;
  margin: 0 0 14px;
}
p { color: var(--muted); font-size: 15px; line-height: 1.5; margin: 8px 0 16px; }
.card {
  background: var(--card);
  border: 1px solid var(--line);
  border-radius: 22px;
  padding: 20px;
  margin: 16px 0;
}
.code {
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.16em;
  font-size: 40px;
  font-weight: 700;
  text-align: center;
  margin: 20px 0;
}
.status {
  padding: 13px 16px;
  border-radius: 14px;
  background: rgba(48, 209, 88, 0.14);
  border: 1px solid rgba(48, 209, 88, 0.32);
  color: #a7f3bd;
  font-size: 14px;
  line-height: 1.45;
  margin: 14px 0;
}
.status.error {
  background: rgba(255, 69, 58, 0.16);
  border-color: rgba(255, 69, 58, 0.42);
  color: #ffb4af;
}
label {
  display: block;
  font-size: 13px;
  font-weight: 600;
  color: var(--muted);
  margin: 14px 0 6px;
}
input, select {
  width: 100%;
  min-height: 48px;
  padding: 12px 14px;
  border-radius: 12px;
  border: 1px solid var(--line);
  background: var(--card-2);
  color: var(--ink);
  font: inherit;
  font-size: 16px;
}
button {
  appearance: none;
  border: 0;
  border-radius: 14px;
  min-height: 48px;
  padding: 12px 18px;
  background: var(--accent);
  color: var(--accent-ink);
  font: inherit;
  font-size: 15px;
  font-weight: 600;
  cursor: pointer;
  touch-action: manipulation;
  transition: transform 120ms var(--ease-out), opacity 140ms ease;
}
button:active { transform: scale(0.98); }
button:disabled { opacity: 0.45; cursor: wait; }
.secondary { background: var(--card-2); color: var(--ink); border: 1px solid var(--line); }
.danger { background: rgba(255, 69, 58, 0.16); color: #ff8a82; border: 1px solid rgba(255, 69, 58, 0.32); }
.wide { width: 100%; margin-top: 14px; }
.row { display: flex; gap: 10px; align-items: center; }
.row > * { flex: 1; min-width: 0; }
.row button.fit { flex: 0 0 auto; }
.check {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  min-height: 46px;
  margin: 8px 0;
  font-size: 15px;
  font-weight: 500;
  color: var(--ink);
}
.check input {
  width: 22px;
  height: 22px;
  min-height: 22px;
  margin: 0;
  accent-color: var(--accent);
  flex: 0 0 auto;
}
.segmented {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
  padding: 4px;
  background: var(--card-2);
  border-radius: 14px;
  border: 1px solid var(--line);
}
.segmented button {
  min-height: 40px;
  border-radius: 10px;
  background: transparent;
  color: var(--muted);
  font-size: 14px;
  padding: 8px 10px;
}
.segmented button[data-active="true"] {
  background: var(--ink);
  color: #090a0d;
}
.photo-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  margin-top: 14px;
}
.photo-tile {
  position: relative;
  border-radius: 14px;
  overflow: hidden;
  background: #000;
  border: 1px solid var(--line);
  aspect-ratio: 16 / 10;
}
.photo-tile img {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.photo-tile button {
  position: absolute;
  top: 6px;
  right: 6px;
  min-height: 30px;
  padding: 4px 9px;
  border-radius: 999px;
  background: rgba(9, 10, 13, 0.78);
  color: #fff;
  font-size: 12px;
}
.loc-btn {
  display: block;
  width: 100%;
  text-align: left;
  margin-top: 8px;
  background: var(--card-2);
  color: var(--ink);
  border: 1px solid var(--line);
}
.session { font-size: 12px; color: var(--muted); text-align: center; margin-top: 18px; }
#comparison p { text-align: center; margin-bottom: 0; }
#note-text + .row { margin-top: 10px; }
#photo-progress { margin: 10px 0 0; }
.segmented + .check { margin-top: 14px; }
.winter { grid-template-columns: 1.35fr 1fr 1fr; }
#current-location { color: var(--ink); }
[hidden] { display: none !important; }
summary { cursor:pointer; font-weight:650; padding: 8px 0; }
#home details { margin-top: 16px; }
#home input { margin-bottom: 8px; }
#home[open] { border-color: #568edc; }
</style>
</head>
<body>
<main>
  <header>
    <span class="brand">Smart Ramka</span>
    <span id="step" class="step"></span>
  </header>

  <section id="pair">
    <h1>${t('Połącz telefon', 'Connect phone')}</h1>
    <p id="pair-description">${t('Przytrzymaj dwa palce na ramce przez 1,5 sekundy. Wybierz „Połącz telefon” i zeskanuj kod QR.', 'Hold two fingers on the frame for 1.5 seconds. Choose “Connect phone” and scan the QR code.')}</p>
    <div id="comparison" class="card" hidden>
      <h2>${t('Sprawdź kod', 'Check the code')}</h2>
      <div id="code" class="code"></div>
      <p>${t('Zatwierdź ten sam kod na ekranie ramki.', 'Confirm the same code on the frame.')}</p>
    </div>
    <div id="pair-status" class="status" role="status">${t('Czekamy na połączenie…', 'Waiting for connection…')}</div>
    <button id="retry-pair" class="wide" hidden>${t('Spróbuj ponownie', 'Try again')}</button>
    <button id="cancel-pair" class="secondary wide" hidden>${t('Anuluj', 'Cancel')}</button>
  </section>

  <section id="settings" hidden>
    <h1 id="settings-title">${t('Ustawienia ramki', 'Frame settings')}</h1>
    <details class="card" id="home">
      <summary>${t('Dom i język', 'Home and language')}</summary>
      <p id="welcome" hidden>${t('Wybierz miasto z listy. Ramka dopasuje zegar, pogodę i jasność do Twojej lokalizacji.', 'Select your city from the results to set local time, weather and automatic brightness.')}</p>
      <label for="language">${t('Język ramki', 'Frame language')}</label>
      <select id="language"><option value="pl">Polski</option><option value="en">English</option></select>
      <label for="city">${t('Miasto:', 'City:')} <strong id="current-location">…</strong></label>
      <div class="row">
        <input id="city" placeholder="${t('Wpisz nazwę miasta', 'Enter a city')}" autocomplete="address-level2" maxlength="80">
        <button type="button" id="city-search" class="secondary fit">${t('Szukaj', 'Search')}</button>
      </div>
      <div id="locations"></div>
      <p id="zone"></p>
      <label for="members">${t('Domownicy (opcjonalnie, po przecinku)', 'Household members (optional, comma-separated)')}</label>
      <input id="members" maxlength="670" autocomplete="off">
      <details>
        <summary>${t('Szybkie karteczki', 'Quick notes')}</summary>
        <label for="lunch">${t('Jedzenie', 'Lunch')}</label><input id="lunch" maxlength="40">
        <label for="laundry">${t('Pranie', 'Laundry')}</label><input id="laundry" maxlength="40">
        <label for="dishes">${t('Naczynia', 'Dishes')}</label><input id="dishes" maxlength="40">
        <label for="heart">${t('Pozdrowienia', 'Greeting')}</label><input id="heart" maxlength="40">
        <button type="button" class="secondary wide" id="defaults">${t('Przywróć domyślne teksty', 'Restore default messages')}</button>
      </details>
    </details>


    <!-- 0. Karteczka na ekran -->
    <div class="card">
      <h2>${t('Karteczka na ramce', 'Pinned note')}</h2>
      <p id="note-info" hidden></p>
      <label for="note-text">${t('Wpisz lub podyktuj wiadomość', 'Type or dictate a message')}</label>
      <input id="note-text" placeholder="${t('np. Wracam o 19, zrobię makaron', 'e.g. Home at 7, making pasta')}" maxlength="160">
      <div class="row">
        <select id="note-hours" aria-label="${t('Czas wyświetlania', 'Show for')}">
          <option value="keep">${t('Bez zmian', 'Keep current duration')}</option>
          <option value="0">${t('Na zawsze', 'Forever')}</option>
          <option value="3">${t('Zniknie za 3 h', 'Remove after 3 hours')}</option>
          <option value="6" selected>${t('Zniknie za 6 h', 'Remove after 6 hours')}</option>
          <option value="24">${t('Zniknie za 24 h', 'Remove after 24 hours')}</option>
        </select>
        <button type="button" id="note-clear" class="secondary fit">${t('Zdejmij', 'Remove')}</button>
      </div>
    </div>

    <!-- 1. Zdjęcia -->
    <div class="card">
      <h2>${t('Zdjęcia (1280×800)', 'Photos (1280×800)')}</h2>
      <label class="check">
        <span>${t('Łącz pionowe zdjęcia w dyptyki (2 obok siebie)', 'Pair portrait photos side by side')}</span>
        <input id="photo-diptych" type="checkbox" checked>
      </label>
      <label for="photo-interval">${t('Zmiana zdjęcia co', 'Change photo every')}</label>
      <select id="photo-interval">
        <option value="1800">${t('30 minut', '30 minutes')}</option>
        <option value="3600">${t('1 godzinę', '1 hour')}</option>
        <option value="10800" selected>${t('3 godziny', '3 hours')}</option>
        <option value="21600">${t('6 godzin', '6 hours')}</option>
        <option value="43200">${t('12 godzin', '12 hours')}</option>
        <option value="86400">${t('24 godziny', '24 hours')}</option>
      </select>
      <input id="photo-input" type="file" accept="image/*" multiple hidden>
      <button id="photo-add" type="button" class="wide secondary">${t('+ Dodaj zdjęcia', '+ Add photos')}</button>
      <p id="photo-progress" class="step" hidden></p>
      <div id="photo-grid" class="photo-grid"></div>
    </div>

    <!-- 2. Zegar i Pogoda -->
    <div class="card">
      <h2>${t('Zegar i pogoda', 'Clock and weather')}</h2>
      <label>${t('Układ zegara StandBy', 'StandBy clock layout')}</label>
      <div class="segmented" role="group" aria-label="${t('Układ zegara', 'Clock layout')}">
        <button type="button" id="clock-corner" data-active="true">${t('Lewy dół', 'Bottom left')}</button>
        <button type="button" id="clock-center" data-active="false">${t('Duży środek', 'Large centre')}</button>
      </div>
      <label class="check">
        <span>${t('Pokazuj datę pod zegarem', 'Show date below the clock')}</span>
        <input id="clock-date" type="checkbox" checked>
      </label>
      <label>${t('Klimat zimowy (lampki + śnieg)', 'Winter lights and snow')}</label>
      <div class="segmented winter" role="group" aria-label="${t('Klimat zimowy', 'Winter theme')}">
        <button type="button" id="winter-auto" data-active="true">${t('Auto (15.11–15.01)', 'Auto (15 Nov–15 Jan)')}</button>
        <button type="button" id="winter-on" data-active="false">${t('Wł.', 'On')}</button>
        <button type="button" id="winter-off" data-active="false">${t('Wył.', 'Off')}</button>
      </div>
    </div>

    <!-- 3. Sen ekranu -->
    <div class="card">
      <h2>${t('Sen ekranu', 'Sleep schedule')}</h2>
      <label class="check">
        <span>${t('Automatycznie gaś ekran w nocy', 'Turn off the screen at night')}</span>
        <input id="sleep-enabled" type="checkbox" checked>
      </label>
      <div class="row">
        <div>
          <label for="sleep-start">${t('Wygaś od', 'Sleep at')}</label>
          <input id="sleep-start" type="time" value="22:00" required>
        </div>
        <div>
          <label for="sleep-end">${t('Obudź o', 'Wake at')}</label>
          <input id="sleep-end" type="time" value="07:00" required>
        </div>
      </div>
    </div>

    <div id="notice" class="status" role="status" hidden></div>
    <button id="save-all" type="button" class="wide">${t('Zapisz zmiany na ramce', 'Save changes')}</button>
    <button id="done" type="button" class="wide secondary">${t('Odłącz telefon', 'Disconnect phone')}</button>
    <p id="session-time" class="session"></p>
  </section>

  <section id="finished" hidden>
    <h1 id="result"></h1>
  </section>
</main>

<script nonce="__NONCE__">
(() => {
  "use strict";
  const $ = id => document.getElementById(id);
  const storageKey = "ramka-phone-session";
  let csrf = "", timer = null, expires = 0, settingsData = null;
  let assetIds = [];
  let clockPreset = "corner";
  let winterMode = "auto";
  let selectedLocation = null;

  let baseline, clearNote = false, closing = false, uploading = false;

  const shortcutIds = ["lunch", "laundry", "dishes", "heart"];
  const defaults = ${JSON.stringify(shortcutDefaults)};
  function showShortcuts(values) {
    shortcutIds.forEach((id, i) => { $(id).value = values[i]; });
  }
  function defaultNotes() { return defaults[$("language").value]; }
  $("defaults").onclick = () => { showShortcuts(defaultNotes()); changed(); };
  $("language").onchange = () => {
    const previous = defaults[$("language").value === "pl" ? "en" : "pl"];
    if (shortcutIds.every((id, i) => $(id).value === previous[i])) showShortcuts(defaultNotes());
    changed();
  };

  function draft() {
    return {
      language: $("language").value, members: $("members").value.trim(),
      shortcuts: shortcutIds.map(id => $(id).value.trim()),
      text: $("note-text").value.trim(), duration: $("note-hours").value, clearNote,
      photos: JSON.stringify(assetIds), interval: $("photo-interval").value,
      clockPreset, date: $("clock-date").checked, winterMode, selectedLocation,
      sleep: $("sleep-enabled").checked, start: $("sleep-start").value, end: $("sleep-end").value,
    };
  }

  function dirty() {
    return baseline && JSON.stringify(draft()) !== JSON.stringify(baseline);
  }

  function changed() {
    $("notice").hidden = true;
    $("save-all").disabled = uploading || (!dirty() && $("welcome").hidden);
  }

  window.addEventListener("beforeunload", event => {
    if (dirty() || uploading) { event.preventDefault(); event.returnValue = ""; }
  });
  $("settings").addEventListener("input", changed);

  function forget() { csrf = ""; sessionStorage.removeItem(storageKey); }
  function remember() { sessionStorage.setItem(storageKey, JSON.stringify({ csrf, expires })); }

  function notice(text, isError = false) {
    const el = $("notice");
    el.hidden = false;
    el.textContent = text;
    el.className = "status" + (isError ? " error" : "");
    el.scrollIntoView({ block: "nearest" });
  }

  async function api(path, method = "GET", body) {
    const res = await fetch("/ramka/api/" + path, {
      method,
      credentials: "same-origin",
      cache: "no-store",
      headers: method === "GET" ? {} : { "Content-Type": "application/json", "X-Ramka-CSRF": csrf },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    const data = await res.json();
    if (!res.ok) {
      if (["session_expired", "session_required"].includes(data.error)) {
        forget();
        throw new Error("${t('Sesja wygasła. Połącz telefon ponownie.', 'Session expired. Connect your phone again.')}");
      }
      if (data.error === "settings_conflict") throw new Error("${t('Ustawienia zmieniły się na ramce. Skopiuj zmiany przed odświeżeniem.', 'Frame settings changed. Copy your edits before refreshing.')}");
      throw new Error("${t('Błąd połączenia (', 'Connection error (')}" + (data.error || res.status) + ").");
    }
    return data;
  }

  function minsToTime(mins) {
    const h = String(Math.floor(mins / 60) % 24).padStart(2, "0");
    const m = String(mins % 60).padStart(2, "0");
    return h + ":" + m;
  }
  function timeToMins(val, fallback) {
    const parts = (val || "").split(":").map(Number);
    if (parts.length !== 2 || !Number.isFinite(parts[0]) || !Number.isFinite(parts[1])) return fallback;
    return Math.max(0, Math.min(1439, parts[0] * 60 + parts[1]));
  }

  function renderClockPreset() {
    $("clock-corner").dataset.active = String(clockPreset === "corner");
    $("clock-center").dataset.active = String(clockPreset === "center");
  }

  function renderWinterMode() {
    $("winter-auto").dataset.active = String(winterMode === "auto");
    $("winter-on").dataset.active = String(winterMode === "on");
    $("winter-off").dataset.active = String(winterMode === "off");
  }

  function renderPhotos() {
    const grid = $("photo-grid");
    grid.innerHTML = "";
    assetIds.forEach((id, idx) => {
      const tile = document.createElement("div");
      tile.className = "photo-tile";
      const img = document.createElement("img");
      img.src = "/ramka/api/settings/background/" + id;
      img.loading = "lazy";
      img.alt = "${t('Slajd ', 'Slide ')}" + (idx + 1);
      const del = document.createElement("button");
      del.type = "button";
      del.textContent = "${t('Usuń', 'Remove')}";
      del.onclick = () => { assetIds.splice(idx, 1); renderPhotos(); changed(); };
      tile.append(img, del);
      grid.appendChild(tile);
    });
  }

  function renderSettings(data) {
    settingsData = data;
    const first = data.revision === 0 && !data.household;
    $("home").open = first;
    $("welcome").hidden = !first;
    $("settings-title").textContent = first ? "${t('Skonfiguruj ramkę', 'Set up your frame')}" : "${t('Ustawienia ramki', 'Frame settings')}";
    $("language").value = data.household?.language || (first ? document.documentElement.lang : "pl");
    $("members").value = (data.members || []).join(", ");
    showShortcuts(data.household?.shortcuts || defaultNotes());
    $("zone").textContent = first ? "" : data.weatherLocation.timezone || "";
    selectedLocation = data.weatherLocation;
    $("current-location").textContent = first ? "…" : data.weatherLocation.label;

    const sleep = data.display.sleep;
    $("sleep-enabled").checked = Boolean(sleep.enabled);
    $("sleep-start").value = minsToTime(sleep.startMinute);
    $("sleep-end").value = minsToTime(sleep.endMinute);

    const bg = data.display.screensaver.background;
    if (bg.kind === "slideshow") {
      assetIds = [...bg.assetIds];
      const opt = Array.from($("photo-interval").options).find(o => Number(o.value) === bg.intervalSeconds);
      if (!opt) $("photo-interval").add(new Option(bg.intervalSeconds + " s", String(bg.intervalSeconds)));
      $("photo-interval").value = String(bg.intervalSeconds);
    } else if (bg.kind === "image") {
      assetIds = [bg.assetId];
    } else {
      assetIds = [];
    }

    const clk = data.display.screensaver.clock;
    clockPreset = clk && Math.abs(clk.x - 50) < 10 && Math.abs(clk.y - 50) < 10 && clk.scale >= 1.2 ? "center" : "corner";
    $("clock-date").checked = clk ? clk.showDate : true;
    winterMode = data.display.screensaver.winterTheme || "auto";
    const note = data.display.screensaver.note;
    clearNote = false;
    $("note-text").value = note?.text || "";
    $("note-hours").options[0].disabled = !note;
    $("note-hours").value = note ? "keep" : "6";
    $("note-clear").disabled = !note;
    $("note-info").hidden = !note;
    $("note-info").textContent = note
      ? (note.drawing ? "${t('Rysunek. Nowy tekst zastąpi rysunek. ', 'Drawing. New text will replace it. ')}" : "") +
        (note.expiresAt ? "${t('Do ', 'Until ')}" + new Date(note.expiresAt).toLocaleString("${t('pl-PL', 'en-GB')}") : "${t('Na zawsze', 'Forever')}")
      : "";
    baseline = draft();
    changed();
    renderClockPreset();
    renderWinterMode();
    renderPhotos();

    if (data.sessionExpiresAt) {
      const minsLeft = Math.max(1, Math.round((Date.parse(data.sessionExpiresAt) - Date.now()) / 60000));
      $("session-time").textContent = "${t('Sesja telefonu aktywna jeszcze ~', 'Phone session expires in ~')}" + minsLeft + " min";
    }
  }

  async function decodeFile(file) {
    if (typeof createImageBitmap === "function") {
      return await createImageBitmap(file, { imageOrientation: "from-image" });
    }
    return await new Promise((resolve, reject) => {
      const url = URL.createObjectURL(file);
      const img = new Image();
      img.onload = () => { URL.revokeObjectURL(url); resolve(img); };
      img.onerror = () => { URL.revokeObjectURL(url); reject(new Error("${t('Nie udało się odczytać zdjęcia', 'Could not read photo')}")); };
      img.src = url;
    });
  }

  function drawCover(ctx, src, dx, dy, dw, dh) {
    const sw = src.width, sh = src.height;
    const scale = Math.max(dw / sw, dh / sh);
    const rw = dw / scale, rh = dh / scale;
    const sx = (sw - rw) / 2, sy = (sh - rh) / 2;
    ctx.drawImage(src, sx, sy, rw, rh, dx, dy, dw, dh);
  }

  async function renderSlideBlob(sources) {
    const W = 1280, H = 800;
    const canvas = document.createElement("canvas");
    canvas.width = W; canvas.height = H;
    const ctx = canvas.getContext("2d");
    ctx.fillStyle = "#050608";
    ctx.fillRect(0, 0, W, H);

    if (sources.length === 2) {
      const gap = 8;
      const half = (W - gap) / 2;
      drawCover(ctx, sources[0], 0, 0, half, H);
      drawCover(ctx, sources[1], half + gap, 0, half, H);
    } else {
      const img = sources[0];
      const isPortrait = img.height > img.width * 1.05;
      if (isPortrait) {
        ctx.save();
        ctx.filter = "blur(28px) brightness(0.45)";
        drawCover(ctx, img, -40, -40, W + 80, H + 80);
        ctx.restore();
        const scale = Math.min(W / img.width, H / img.height);
        const dw = img.width * scale, dh = img.height * scale;
        ctx.drawImage(img, (W - dw) / 2, (H - dh) / 2, dw, dh);
      } else {
        drawCover(ctx, img, 0, 0, W, H);
      }
    }

    for (const q of [0.93, 0.88, 0.82]) {
      const blob = await new Promise(r => canvas.toBlob(r, "image/jpeg", q));
      if (blob && blob.size <= 1020 * 1024) return blob;
    }
    return await new Promise(r => canvas.toBlob(r, "image/jpeg", 0.78));
  }

  async function uploadSlide(blob) {
    const res = await fetch("/ramka/api/settings/background", {
      method: "POST",
      credentials: "same-origin",
      headers: { "Content-Type": "image/jpeg", "X-Ramka-CSRF": csrf },
      body: blob,
    });
    const data = await res.json();
    if (!res.ok) throw new Error("${t('Błąd wysyłania zdjęcia (', 'Photo upload failed (')}" + (data.error || res.status) + ")");
    return data.assetId;
  }

  $("photo-add").onclick = () => $("photo-input").click();
  $("photo-input").onchange = async (event) => {
    const files = Array.from(event.target.files || []);
    event.target.value = "";
    if (!files.length) return;
    const progress = $("photo-progress");
    progress.hidden = false;
    uploading = true;
    $("done").disabled = true;
    changed();
    $("photo-add").disabled = true;
    try {
      const useDiptych = $("photo-diptych").checked;
      const decoded = [];
      for (let i = 0; i < files.length; i++) {
        progress.textContent = "${t('Przygotowanie ', 'Preparing ')}" + (i + 1) + " / " + files.length + "…";
        decoded.push(await decodeFile(files[i]));
      }
      const slides = [];
      const pendingPortraits = [];
      for (const img of decoded) {
        if (useDiptych && img.height > img.width * 1.05) {
          pendingPortraits.push(img);
          if (pendingPortraits.length === 2) {
            slides.push([pendingPortraits[0], pendingPortraits[1]]);
            pendingPortraits.length = 0;
          }
        } else {
          slides.push([img]);
        }
      }
      if (pendingPortraits.length) slides.push([pendingPortraits[0]]);

      for (let i = 0; i < slides.length; i++) {
        progress.textContent = "${t('Wysyłanie slajdu ', 'Uploading slide ')}" + (i + 1) + " / " + slides.length + " (1280×800)…";
        const blob = await renderSlideBlob(slides[i]);
        const id = await uploadSlide(blob);
        assetIds.push(id);
        renderPhotos();
      }
      decoded.forEach(img => { if (typeof img.close === "function") img.close(); });
      progress.textContent = "${t('Dodano ', 'Added ')}" + slides.length + "${t(' slajd(ów). Kliknij „Zapisz zmiany na ramce”.', ' slides. Tap “Save changes”.')}";
    } catch (err) {
      progress.textContent = err.message;
    } finally {
      uploading = false;
      $("done").disabled = false;
      changed();
      $("photo-add").disabled = false;
    }
  };

  $("clock-corner").onclick = () => { clockPreset = "corner"; renderClockPreset(); changed(); };
  $("clock-center").onclick = () => { clockPreset = "center"; renderClockPreset(); changed(); };
  $("winter-auto").onclick = () => { winterMode = "auto"; renderWinterMode(); changed(); };
  $("winter-on").onclick = () => { winterMode = "on"; renderWinterMode(); changed(); };
  $("winter-off").onclick = () => { winterMode = "off"; renderWinterMode(); changed(); };
  $("note-clear").onclick = () => {
    clearNote = true;
    $("note-text").value = "";
    $("note-info").hidden = false;
    $("note-info").textContent = "${t('Karteczka zniknie po zapisaniu.', 'Saving will remove the note.')}";
    $("note-hours").value = "6";
    changed();
  };
  $("note-text").oninput = () => {
    if (clearNote) $("note-info").hidden = true;
    clearNote = false;
  };

  function editedNote(next) {
    if (next.clearNote) return null;
    const original = settingsData.display.screensaver.note;
    const changedText = next.text !== baseline.text;
    if (!changedText && next.duration === baseline.duration) return original;
    if (changedText && !next.text) throw new Error("${t('Aby usunąć karteczkę, wybierz „Zdejmij”.', 'Tap “Remove” to delete the note.')}");
    if (!changedText && !original) return null;
    const expiresAt = next.duration === "keep" ? original.expiresAt : next.duration === "0" ? null
      : new Date(Date.now() + Number(next.duration) * 3600000).toISOString();
    return changedText ? { text: next.text, expiresAt } : { ...original, expiresAt };
  }

  $("city-search").onclick = async () => {
    const q = $("city").value.trim();
    if (q.length < 2) return;
    $("city-search").disabled = true;
    try {
      const data = await api("settings/locations?lang=" + $("language").value + "&q=" + encodeURIComponent(q));
      const box = $("locations");
      box.innerHTML = "";
      if (!data.locations?.length) box.textContent = "${t('Nie znaleziono miasta.', 'No matching city.')}";
      (data.locations || []).forEach(loc => {
        const b = document.createElement("button");
        b.type = "button";
        b.className = "loc-btn";
        b.textContent = loc.label;
        b.onclick = () => {
          selectedLocation = loc;
          $("zone").textContent = loc.timezone;
          changed();
          $("current-location").textContent = loc.label;
          box.innerHTML = "";
          $("city").value = "";
        };
        box.appendChild(b);
      });
    } catch (err) {
      notice(err.message, true);
    } finally {
      $("city-search").disabled = false;
    }
  };

  $("save-all").onclick = async () => {
    if (!$("sleep-start").reportValidity() || !$("sleep-end").reportValidity()) return;
    if (!$("welcome").hidden && selectedLocation === baseline.selectedLocation) {
      $("home").open = true;
      $("city").focus();
      notice("${t('Wybierz miasto z wyników wyszukiwania.', 'Choose a city from the search results.')}", true);
      return;
    }
    const next = draft();
    $("settings").inert = true;
    $("save-all").textContent = "${t('Zapisywanie…', 'Saving…')}";
    try {
      const { sleep, screensaver } = settingsData.display;
      const updated = { ...screensaver, note: editedNote(next), winterTheme: winterMode };
      if (clockPreset !== baseline.clockPreset || next.date !== baseline.date) {
        const preset = clockPreset === "center" ? { x: 50, y: 50, scale: 1.4 } : { x: 18, y: 82, scale: 1 };
        updated.clock = { color: "light", ...screensaver.clock, ...(clockPreset === baseline.clockPreset && screensaver.clock ? {} : preset), showDate: next.date };
      }
      const payload = {
        expectedRevision: settingsData.revision,
        display: {
          sleep: { ...sleep, enabled: next.sleep, startMinute: timeToMins(next.start, sleep.startMinute), endMinute: timeToMins(next.end, sleep.endMinute) },
          screensaver: updated,
        },
      };
      const moved = selectedLocation !== baseline.selectedLocation;
      if (moved) payload.weatherLocation = selectedLocation;
      if (next.members !== baseline.members) {
        const members = next.members.split(",").map(s => s.trim()).filter(Boolean);
        if (members.length > 16 || members.some(n => n.length > 40 || ["__proto__", "constructor", "prototype"].includes(n)) || new Set(members).size !== members.length)
          throw new Error("${t('Podaj do 16 różnych imion po maksymalnie 40 znaków.', 'Enter up to 16 unique names, 40 characters each.')}");
        payload.members = members;
      }
      if (!settingsData.revision || moved || next.language !== baseline.language ||
          JSON.stringify(next.shortcuts) !== JSON.stringify(baseline.shortcuts)) {
        if (next.shortcuts.some(value => !value)) throw new Error("${t('Uzupełnij wszystkie cztery karteczki.', 'Fill in all four quick notes.')}");
        payload.household = { language: next.language };
        if (JSON.stringify(next.shortcuts) !== JSON.stringify(defaultNotes())) payload.household.shortcuts = next.shortcuts;
      }
      if (next.photos !== baseline.photos || next.interval !== baseline.interval) {
        const bg = screensaver.background;
        updated.background = assetIds.length
          ? { kind: "slideshow", fit: "cover", transition: { kind: "fade", durationMs: 700 },
              ...(bg.kind === "slideshow" ? bg : {}), assetIds, intervalSeconds: Number(next.interval) }
          : { kind: "palette", palette: "dark" };
        if (next.photos !== baseline.photos) payload.slideshowEditor = null;
      }
      renderSettings(await api("settings", "PATCH", payload));
      $("photo-progress").hidden = true;
      notice("${t('Zapisano zmiany.', 'Changes saved.')}");
    } catch (err) {
      notice("${t('Nie zapisano. ', 'Could not save. ')}" + err.message, true);
    } finally {
      $("settings").inert = false;
      $("save-all").textContent = "${t('Zapisz zmiany na ramce', 'Save changes')}";
    }
  };

  async function finishSession() {
    if (dirty() && !confirm("${t('Odłączyć telefon i odrzucić niezapisane zmiany?', 'Disconnect phone and discard unsaved changes?')}")) return;
    const cancel = !$("pair").hidden;
    closing = true;
    clearTimeout(timer);
    $("settings").inert = true;
    $("cancel-pair").disabled = true;
    $("retry-pair").hidden = true;
    try {
      await api("pair/done", "POST", {});
      forget();
      baseline = null;
      $("settings").hidden = $("pair").hidden = true;
      $("finished").hidden = false;
      $("step").textContent = "";
      $("result").textContent = cancel ? "${t('Parowanie anulowane', 'Pairing cancelled')}" : "${t('Telefon odłączony', 'Phone disconnected')}";
    } catch (err) {
      closing = false;
      $("settings").inert = false;
      $("cancel-pair").disabled = false;
      if (cancel) pairError("${t('Nie anulowano. ', 'Could not cancel. ')}" + err.message);
      else notice("${t('Nie odłączono. ', 'Could not disconnect. ')}" + err.message, true);
    }
  }

  $("done").onclick = finishSession;
  $("cancel-pair").onclick = finishSession;

  function pairError(message) {
    $("retry-pair").hidden = !csrf;
    $("cancel-pair").hidden = !csrf;
    $("pair-status").textContent = message;
    $("pair-status").className = "status error";
  }

  $("retry-pair").onclick = () => checkSession();

  async function checkSession(session) {
    $("retry-pair").hidden = true;
    $("pair-status").className = "status";
    $("pair-status").textContent = "${t('Sprawdzam połączenie…', 'Checking connection…')}";
    try {
      session = session || await api("pair/session");
      if (closing) return;
      if (session.status === "approved") {
        const data = await api("settings");
        if (closing) return;
        renderSettings(data);
        $("pair").hidden = true;
        $("settings").hidden = false;
        $("step").textContent = "${t('Połączono', 'Connected')}";
        return;
      }
      $("comparison").hidden = false;
      $("code").textContent = session.comparisonCode;
      $("pair-description").textContent = "";
      $("pair-status").textContent = "${t('Potwierdź połączenie na ramce.', 'Confirm on the frame.')}";
      timer = setTimeout(() => checkSession(), 2000);
    } catch (err) {
      if (!closing) pairError(err.message);
    }
  }

  async function start() {
    const fragment = location.hash;
    history.replaceState(null, "", location.pathname);
    const match = /^#pair=([A-Za-z0-9_-]{22})\.([A-Za-z0-9_-]{43})$/.exec(fragment);
    try {
      let session;
      if (match) {
        session = await api("pair/claim", "POST", { id: match[1], secret: match[2] });
        csrf = session.csrfToken;
        expires = Date.parse(session.expiresAt);
        remember();
      } else {
        const saved = JSON.parse(sessionStorage.getItem(storageKey) || "null");
        if (!saved || saved.expires <= Date.now()) { forget(); return; }
        csrf = saved.csrf;
        expires = saved.expires;
      }
      $("cancel-pair").hidden = false;
      await checkSession(session);
    } catch (err) {
      pairError(err.message);
    }
  }

  window.addEventListener("hashchange", () => location.reload());
  start();
})();
</script>
</body>
</html>`;
}
const polishHtml = page(false);
const englishHtml = page(true);
