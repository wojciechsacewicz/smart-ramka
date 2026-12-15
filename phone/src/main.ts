import './styles.css';
import { albumFrom, albumPatch, appendSlide, framing, removeSlide } from './album';
import { ApiClient, type SessionPollResponse } from './api';
import { CropModal } from './crop-modal';
import { detectLanguage, dictionaries, shortcutDefaults, type Language, type Strings } from './i18n';
import { decodeImage, defaultCropFor, sourceJpeg, renderSlideBlob, type CropState, type DecodedImage } from './photos';
import {
  formatBytes,
  minsToTime,
  parseMembers,
  parsePairFragment,
  timeToMins,
  type CapacityInfo,
  type FrameNote,
  type FrameSettings,
  type SettingsPatch,
  type SlideshowEditor,
  type WeatherLocation,
} from './schema';

const PAGE_SIZE = 24;
const SHORTCUT_IDS = ['lunch', 'laundry', 'dishes', 'heart'] as const;

interface DraftState {
  language: Language;
  members: string;
  shortcuts: string[];
  text: string;
  duration: string;
  clearNote: boolean;
  photos: string;
  interval: string;
  clockPreset: 'corner' | 'center';
  date: boolean;
  winterMode: 'auto' | 'on' | 'off';
  selectedLocation: WeatherLocation | null;
  sleep: boolean;
  start: string;
  end: string;
}

function el<T extends HTMLElement = HTMLElement>(id: string): T {
  const node = document.getElementById(id);
  if (!node) throw new Error(`Missing element #${id}`);
  return node as T;
}

function boot(): void {
  const uiLang: Language = detectLanguage(
    window.location.search,
    document.documentElement.lang,
    navigator.language,
  );
  const strings = (): Strings => dictionaries[uiLang];
  const api = new ApiClient(strings);
  const cropModal = new CropModal();

  let pairTimer: number | null = null;
  let backupTimer: number | null = null;
  let settingsData: FrameSettings | null = null;
  let capacityData: CapacityInfo | null = null;
  let album: SlideshowEditor = { slides: [], sourceAssetIds: [] };
  let visiblePhotoLimit = PAGE_SIZE;
  let clockPreset: 'corner' | 'center' = 'corner';
  let winterMode: 'auto' | 'on' | 'off' = 'auto';
  let selectedLocation: WeatherLocation | null = null;
  let baseline: DraftState | null = null;
  let clearNote = false;
  let closing = false;
  let uploading = false;
  let backupBusy = false;

  const settingsSection = el<HTMLElement>('settings');
  const pairSection = el<HTMLElement>('pair');
  const finishedSection = el<HTMLElement>('finished');
  const homeDetails = el<HTMLDetailsElement>('home');
  const welcomeP = el<HTMLElement>('welcome');
  const languageSelect = el<HTMLSelectElement>('language');
  const cityInput = el<HTMLInputElement>('city');
  const citySearchBtn = el<HTMLButtonElement>('city-search');
  const locationsBox = el<HTMLElement>('locations');
  const currentLocationEl = el<HTMLElement>('current-location');
  const zoneEl = el<HTMLElement>('zone');
  const membersInput = el<HTMLInputElement>('members');
  const defaultsBtn = el<HTMLButtonElement>('defaults');
  const noteInfo = el<HTMLElement>('note-info');
  const noteText = el<HTMLInputElement>('note-text');
  const noteHours = el<HTMLSelectElement>('note-hours');
  const noteClearBtn = el<HTMLButtonElement>('note-clear');
  const photoDiptych = el<HTMLInputElement>('photo-diptych');
  const photoCropToggle = el<HTMLInputElement>('photo-crop-toggle');
  const photoInterval = el<HTMLSelectElement>('photo-interval');
  const photoInput = el<HTMLInputElement>('photo-input');
  const photoAddBtn = el<HTMLButtonElement>('photo-add');
  const photoCapacity = el<HTMLElement>('photo-capacity');
  const photoProgress = el<HTMLElement>('photo-progress');
  const photoGrid = el<HTMLElement>('photo-grid');
  const photoMoreBtn = el<HTMLButtonElement>('photo-more');
  const clockCornerBtn = el<HTMLButtonElement>('clock-corner');
  const clockCenterBtn = el<HTMLButtonElement>('clock-center');
  const clockDateInput = el<HTMLInputElement>('clock-date');
  const winterAutoBtn = el<HTMLButtonElement>('winter-auto');
  const winterOnBtn = el<HTMLButtonElement>('winter-on');
  const winterOffBtn = el<HTMLButtonElement>('winter-off');
  const sleepEnabledInput = el<HTMLInputElement>('sleep-enabled');
  const sleepStartInput = el<HTMLInputElement>('sleep-start');
  const sleepEndInput = el<HTMLInputElement>('sleep-end');
  const backupExportBtn = el<HTMLButtonElement>('backup-export');
  const backupImportBtn = el<HTMLButtonElement>('backup-import');
  const backupFileInput = el<HTMLInputElement>('backup-file');
  const backupStatusEl = el<HTMLElement>('backup-status');
  const backupCancelBtn = el<HTMLButtonElement>('backup-cancel');
  const noticeEl = el<HTMLElement>('notice');
  const saveAllBtn = el<HTMLButtonElement>('save-all');
  const doneBtn = el<HTMLButtonElement>('done');
  const sessionTimeEl = el<HTMLElement>('session-time');
  const stepEl = el<HTMLElement>('step');
  const resultEl = el<HTMLElement>('result');
  const comparisonEl = el<HTMLElement>('comparison');
  const codeEl = el<HTMLElement>('code');
  const pairDescriptionEl = el<HTMLElement>('pair-description');
  const pairStatusEl = el<HTMLElement>('pair-status');
  const retryPairBtn = el<HTMLButtonElement>('retry-pair');
  const cancelPairBtn = el<HTMLButtonElement>('cancel-pair');

  function applyStaticStrings(): void {
    const s = strings();
    document.documentElement.lang = uiLang;
    document.title = s.pageTitle;
    el('pair-title').textContent = s.connectPhone;
    pairDescriptionEl.textContent = s.pairDescription;
    el('comparison-title').textContent = s.checkCode;
    el('comparison-hint').textContent = s.confirmCodeHint;
    pairStatusEl.textContent = s.waitingConnection;
    retryPairBtn.textContent = s.tryAgain;
    cancelPairBtn.textContent = s.cancel;
    el('lan-note').textContent = s.lanTrustNote;

    el('settings-title').textContent = s.frameSettings;
    el('home-summary').textContent = s.homeAndLanguage;
    welcomeP.textContent = s.welcomeCity;
    el('label-language').textContent = s.frameLanguage;
    el('label-city').textContent = s.cityLabel;
    cityInput.placeholder = s.cityPlaceholder;
    citySearchBtn.textContent = s.search;
    el('label-members').textContent = s.membersLabel;
    el('shortcuts-summary').textContent = s.quickNotes;
    el('label-lunch').textContent = s.lunch;
    el('label-laundry').textContent = s.laundry;
    el('label-dishes').textContent = s.dishes;
    el('label-heart').textContent = s.greeting;
    defaultsBtn.textContent = s.restoreDefaults;

    el('note-heading').textContent = s.pinnedNote;
    el('label-note-text').textContent = s.noteLabel;
    noteText.placeholder = s.notePlaceholder;
    noteHours.setAttribute('aria-label', s.noteDurationAria);
    noteHours.options[0].textContent = s.keepDuration;
    noteHours.options[1].textContent = s.forever;
    noteHours.options[2].textContent = s.hours3;
    noteHours.options[3].textContent = s.hours6;
    noteHours.options[4].textContent = s.hours24;
    noteClearBtn.textContent = s.remove;

    el('photos-heading').textContent = s.photosHeading;
    el('label-photo-diptych').textContent = s.pairPortraitDiptych;
    el('label-photo-crop').textContent = s.cropBeforeUpload;
    el('label-photo-interval').textContent = s.changePhotoEvery;
    photoInterval.options[0].textContent = s.mins30;
    photoInterval.options[1].textContent = s.hour1;
    photoInterval.options[2].textContent = s.hours3Interval;
    photoInterval.options[3].textContent = s.hours6Interval;
    photoInterval.options[4].textContent = s.hours12Interval;
    photoInterval.options[5].textContent = s.hours24Interval;
    photoAddBtn.textContent = s.addPhotos;

    el('clock-heading').textContent = s.clockHeading;
    el('label-clock-layout').textContent = s.clockLayout;
    el('clock-group').setAttribute('aria-label', s.clockLayoutAria);
    clockCornerBtn.textContent = s.clockCorner;
    clockCenterBtn.textContent = s.clockCenter;
    el('label-clock-date').textContent = s.showDate;
    el('label-winter').textContent = s.winterLabel;
    el('winter-group').setAttribute('aria-label', s.winterAria);
    winterAutoBtn.textContent = s.winterAuto;
    winterOnBtn.textContent = s.winterOn;
    winterOffBtn.textContent = s.winterOff;

    el('sleep-heading').textContent = s.sleepHeading;
    el('label-sleep-enabled').textContent = s.sleepAuto;
    el('label-sleep-start').textContent = s.sleepStart;
    el('label-sleep-end').textContent = s.sleepEnd;

    el('backup-heading').textContent = s.backupHeading;
    el('backup-description').textContent = s.backupDescription;
    backupExportBtn.textContent = s.backupExportBtn;
    backupImportBtn.textContent = s.backupImportBtn;
    backupCancelBtn.textContent = s.backupCancelBtn;

    saveAllBtn.textContent = s.saveChanges;
    doneBtn.textContent = s.disconnectPhone;
    cropModal.applyStrings(s);
  }

  function showShortcuts(values: readonly string[]): void {
    SHORTCUT_IDS.forEach((id, i) => {
      el<HTMLInputElement>(id).value = values[i] || '';
    });
  }

  function defaultNotes(): [string, string, string, string] {
    return shortcutDefaults[(languageSelect.value as Language) || 'pl'];
  }

  defaultsBtn.onclick = () => {
    showShortcuts(defaultNotes());
    changed();
  };

  languageSelect.onchange = () => {
    const previous = shortcutDefaults[languageSelect.value === 'pl' ? 'en' : 'pl'];
    if (SHORTCUT_IDS.every((id, i) => el<HTMLInputElement>(id).value === previous[i])) {
      showShortcuts(defaultNotes());
    }
    changed();
  };

  function draft(): DraftState {
    return {
      language: (languageSelect.value === 'en' ? 'en' : 'pl'),
      members: membersInput.value.trim(),
      shortcuts: SHORTCUT_IDS.map(id => el<HTMLInputElement>(id).value.trim()),
      text: noteText.value.trim(),
      duration: noteHours.value,
      clearNote,
      photos: JSON.stringify(album.slides.map(slide => slide.assetId)),
      interval: photoInterval.value,
      clockPreset,
      date: clockDateInput.checked,
      winterMode,
      selectedLocation,
      sleep: sleepEnabledInput.checked,
      start: sleepStartInput.value,
      end: sleepEndInput.value,
    };
  }

  function dirty(): boolean {
    return Boolean(baseline) && JSON.stringify(draft()) !== JSON.stringify(baseline);
  }

  function changed(): void {
    noticeEl.hidden = true;
    saveAllBtn.disabled = uploading || backupBusy || (!dirty() && welcomeP.hidden);
  }

  window.addEventListener('beforeunload', event => {
    if (dirty() || uploading || backupBusy) {
      event.preventDefault();
      event.returnValue = '';
    }
  });
  settingsSection.addEventListener('input', changed);

  function notice(text: string, isError = false): void {
    noticeEl.hidden = false;
    noticeEl.textContent = text;
    noticeEl.className = 'status' + (isError ? ' error' : '');
    noticeEl.scrollIntoView({ block: 'nearest' });
  }

  function setBackupStatus(text: string | null, isError = false): void {
    if (!text) {
      backupStatusEl.hidden = true;
      backupStatusEl.textContent = '';
      return;
    }
    backupStatusEl.hidden = false;
    backupStatusEl.textContent = text;
    backupStatusEl.className = 'status' + (isError ? ' error' : '');
  }

  function setBackupBusy(busy: boolean, canCancel: boolean): void {
    backupBusy = busy;
    backupExportBtn.disabled = busy || uploading;
    backupImportBtn.disabled = busy || uploading;
    backupCancelBtn.hidden = !canCancel;
    changed();
  }

  function renderClockPreset(): void {
    clockCornerBtn.dataset.active = String(clockPreset === 'corner');
    clockCenterBtn.dataset.active = String(clockPreset === 'center');
  }

  function renderWinterMode(): void {
    winterAutoBtn.dataset.active = String(winterMode === 'auto');
    winterOnBtn.dataset.active = String(winterMode === 'on');
    winterOffBtn.dataset.active = String(winterMode === 'off');
  }

  function renderCapacity(): void {
    const freeBytes = capacityData?.availableBytes ?? capacityData?.freeBytes;
    const freeLabel = formatBytes(freeBytes);
    photoCapacity.textContent = strings().capacitySummary(album.slides.length, freeLabel);
  }

  async function refreshCapacity(): Promise<void> {
    try {
      capacityData = await api.getCapacity();
      renderCapacity();
    } catch {
      renderCapacity();
    }
  }

  function renderPhotos(): void {
    const s = strings();
    photoGrid.innerHTML = '';
    const slice = album.slides.slice(0, visiblePhotoLimit);
    slice.forEach(({ assetId: id }, idx) => {
      const tile = document.createElement('div');
      tile.className = 'photo-tile';

      const img = document.createElement('img');
      img.src = `/api/settings/background/${encodeURIComponent(id)}`;
      img.loading = 'lazy';
      img.decoding = 'async';
      img.alt = s.slideAlt(idx + 1);

      const actions = document.createElement('div');
      actions.className = 'photo-actions';

      const cropBtn = document.createElement('button');
      cropBtn.type = 'button';
      cropBtn.textContent = s.cropPhotoBtn;
      cropBtn.onclick = () => void cropExistingSlide(idx);

      const delBtn = document.createElement('button');
      delBtn.type = 'button';
      delBtn.textContent = s.remove;
      delBtn.onclick = () => {
        if (uploading) return;
        removeSlide(album, idx);
        renderPhotos();
        changed();
      };

      if (idx > 0) {
        const earlier = document.createElement('button');
        earlier.type = 'button';
        earlier.textContent = '←';
        earlier.setAttribute('aria-label', s.moveEarlier);
        earlier.onclick = () => {
          if (uploading) return;
          const slides = album.slides;
          [slides[idx - 1], slides[idx]] = [slides[idx], slides[idx - 1]];
          renderPhotos();
          changed();
        };
        tile.append(earlier);
        earlier.className = 'move-earlier';
      }
      actions.append(cropBtn, delBtn);
      tile.append(img, actions);
      photoGrid.appendChild(tile);
    });

    const remaining = album.slides.length - slice.length;
    if (remaining > 0) {
      photoMoreBtn.hidden = false;
      photoMoreBtn.textContent = s.showMorePhotos(remaining);
    } else {
      photoMoreBtn.hidden = true;
    }
    renderCapacity();
  }

  photoMoreBtn.onclick = () => {
    visiblePhotoLimit += PAGE_SIZE;
    renderPhotos();
  };

  async function cropExistingSlide(index: number): Promise<void> {
    if (uploading || backupBusy) return;
    const slide = album.slides[index];
    if (!slide) return;
    const id = slide.sources.length === 1 ? album.sourceAssetIds[slide.sources[0]] : slide.assetId;
    const s = strings();
    uploading = true;
    photoAddBtn.disabled = true;
    doneBtn.disabled = true;
    changed();
    let decoded: DecodedImage | null = null;
    try {
      const blob = await api.fetchSlideBlob(id);
      decoded = await decodeImage(blob, s.photoReadError);
      const crop = await cropModal.open(decoded);
      if (crop) {
        photoProgress.hidden = false;
        photoProgress.textContent = s.uploadingSlide(1, 1);
        const rendered = await renderSlideBlob([decoded], crop);
        const newId = await api.uploadSlide(rendered);
        album.slides[index] = { ...slide, assetId: newId, ...framing(crop.fit) };
        renderPhotos();
        photoProgress.textContent = s.addedSlides(1);
      }
    } catch (err) {
      photoProgress.hidden = false;
      photoProgress.textContent = err instanceof Error ? err.message : s.photoReadError;
    } finally {
      if (decoded) decoded.close();
      uploading = false;
      photoAddBtn.disabled = false;
      doneBtn.disabled = false;
      changed();
    }
  }

  function renderSettings(data: FrameSettings): void {
    const s = strings();
    settingsData = data;
    if (data.capacity) capacityData = data.capacity;

    const first = data.revision === 0 && !data.household;
    homeDetails.open = first;
    welcomeP.hidden = !first;
    el('settings-title').textContent = first ? s.setupFrame : s.frameSettings;
    languageSelect.value = data.household?.language || (first ? uiLang : 'pl');
    membersInput.value = (data.members || []).join(', ');
    showShortcuts(data.household?.shortcuts || defaultNotes());
    zoneEl.textContent = first ? '' : (data.weatherLocation.timezone || '');
    selectedLocation = data.weatherLocation;
    currentLocationEl.textContent = first ? '…' : data.weatherLocation.label;

    const sleep = data.display.sleep;
    sleepEnabledInput.checked = Boolean(sleep.enabled);
    sleepStartInput.value = minsToTime(sleep.startMinute);
    sleepEndInput.value = minsToTime(sleep.endMinute);

    const bg = data.display.screensaver.background;
    album = albumFrom(data);
    if (bg.kind === 'slideshow') {
      const opt = Array.from(photoInterval.options).find(o => Number(o.value) === bg.intervalSeconds);
      if (!opt) photoInterval.add(new Option(`${bg.intervalSeconds} s`, String(bg.intervalSeconds)));
      photoInterval.value = String(bg.intervalSeconds);
    }
    visiblePhotoLimit = Math.max(PAGE_SIZE, Math.min(visiblePhotoLimit, Math.max(PAGE_SIZE, album.slides.length)));

    const clk = data.display.screensaver.clock;
    clockPreset = clk && Math.abs(clk.x - 50) < 10 && Math.abs(clk.y - 50) < 10 && clk.scale >= 1.2
      ? 'center'
      : 'corner';
    clockDateInput.checked = clk ? clk.showDate : true;
    winterMode = data.display.screensaver.winterTheme || 'auto';

    const note = data.display.screensaver.note || null;
    clearNote = false;
    noteText.value = note?.text || '';
    noteHours.options[0].disabled = !note;
    noteHours.value = note ? 'keep' : '6';
    noteClearBtn.disabled = !note;
    noteInfo.hidden = !note;
    noteInfo.textContent = note
      ? (note.drawing ? s.drawingPrefix : '')
        + (note.expiresAt ? s.untilPrefix + new Date(note.expiresAt).toLocaleString(s.locale) : s.forever)
      : '';

    baseline = draft();
    changed();
    renderClockPreset();
    renderWinterMode();
    renderPhotos();

    if (data.sessionExpiresAt) {
      const minsLeft = Math.max(1, Math.round((Date.parse(data.sessionExpiresAt) - Date.now()) / 60000));
      sessionTimeEl.textContent = s.sessionExpiresIn(minsLeft);
    }
  }

  photoAddBtn.onclick = () => photoInput.click();
  photoInput.onchange = async event => {
    const target = event.target as HTMLInputElement;
    const files = Array.from(target.files || []);
    target.value = '';
    if (!files.length) return;
    const s = strings();

    photoProgress.hidden = false;
    uploading = true;
    doneBtn.disabled = true;
    photoAddBtn.disabled = true;
    backupExportBtn.disabled = true;
    backupImportBtn.disabled = true;
    changed();

    const useDiptych = photoDiptych.checked;
    const interactiveCrop = photoCropToggle.checked;
    type Photo = DecodedImage & { file: File };
    let pendingPortrait: Photo | null = null;
    let uploadedCount = 0;

    async function add(photos: Photo[], crop?: CropState) {
      photoProgress.textContent = s.uploadingSlide(uploadedCount + 1, files.length);
      const sources = [];
      for (const photo of photos) sources.push(await api.uploadSlide(await sourceJpeg(photo.file, photo)));
      const id = await api.uploadSlide(await renderSlideBlob(photos, crop));
      const first = photos[0];
      const fit = photos.length > 1 ? 'cover' : (crop ?? defaultCropFor(first.width, first.height)).fit;
      appendSlide(album, id, sources, fit);
      uploadedCount++;
      renderPhotos();
    }

    try {
      for (let i = 0; i < files.length; i++) {
        photoProgress.textContent = s.preparingPhoto(i + 1, files.length);
        const file = files[i];
        const decoded = { ...await decodeImage(file, s.photoReadError), file };
        try {
          if (interactiveCrop) {
            const crop = await cropModal.open(decoded);
            if (crop) await add([decoded], crop);
          } else if (useDiptych && decoded.height > decoded.width * 1.05) {
            if (pendingPortrait) {
              await add([pendingPortrait, decoded]);
              pendingPortrait.close();
              pendingPortrait = null;
            } else {
              pendingPortrait = decoded;
            }
          } else {
            await add([decoded]);
          }
        } finally {
          if (pendingPortrait !== decoded) decoded.close();
        }
      }
      if (pendingPortrait) {
        await add([pendingPortrait]);
        pendingPortrait.close();
        pendingPortrait = null;
      }

      if (uploadedCount > 0) {
        photoProgress.textContent = s.addedSlides(uploadedCount);
        void refreshCapacity();
      } else {
        photoProgress.hidden = true;
      }
    } catch (err) {
      if (pendingPortrait) {
        pendingPortrait.close();
        pendingPortrait = null;
      }
      photoProgress.textContent = err instanceof Error ? err.message : s.photoReadError;
    } finally {
      uploading = false;
      doneBtn.disabled = false;
      photoAddBtn.disabled = false;
      backupExportBtn.disabled = backupBusy;
      backupImportBtn.disabled = backupBusy;
      changed();
    }
  };

  clockCornerBtn.onclick = () => {
    clockPreset = 'corner';
    renderClockPreset();
    changed();
  };
  clockCenterBtn.onclick = () => {
    clockPreset = 'center';
    renderClockPreset();
    changed();
  };
  winterAutoBtn.onclick = () => {
    winterMode = 'auto';
    renderWinterMode();
    changed();
  };
  winterOnBtn.onclick = () => {
    winterMode = 'on';
    renderWinterMode();
    changed();
  };
  winterOffBtn.onclick = () => {
    winterMode = 'off';
    renderWinterMode();
    changed();
  };

  noteClearBtn.onclick = () => {
    clearNote = true;
    noteText.value = '';
    noteInfo.hidden = false;
    noteInfo.textContent = strings().noteWillBeRemoved;
    noteHours.value = '6';
    changed();
  };

  noteText.oninput = () => {
    if (clearNote) noteInfo.hidden = true;
    clearNote = false;
  };

  function editedNote(next: DraftState): FrameNote | null {
    if (!settingsData || !baseline) return null;
    if (next.clearNote) return null;
    const original = settingsData.display.screensaver.note || null;
    const changedText = next.text !== baseline.text;
    if (!changedText && next.duration === baseline.duration) return original;
    if (changedText && !next.text) throw new Error(strings().useRemoveNote);
    if (!changedText && !original) return null;
    const expiresAt = next.duration === 'keep'
      ? (original?.expiresAt ?? null)
      : next.duration === '0'
        ? null
        : new Date(Date.now() + Number(next.duration) * 3600000).toISOString();
    return changedText ? { text: next.text, expiresAt } : { ...original, expiresAt };
  }

  citySearchBtn.onclick = async () => {
    const q = cityInput.value.trim();
    if (q.length < 2) return;
    citySearchBtn.disabled = true;
    try {
      const data = await api.searchLocations(languageSelect.value, q);
      locationsBox.innerHTML = '';
      if (!data.locations?.length) {
        locationsBox.textContent = strings().noMatchingCity;
      }
      (data.locations || []).forEach(loc => {
        const b = document.createElement('button');
        b.type = 'button';
        b.className = 'loc-btn';
        b.textContent = loc.label;
        b.onclick = () => {
          selectedLocation = loc;
          zoneEl.textContent = loc.timezone;
          changed();
          currentLocationEl.textContent = loc.label;
          locationsBox.innerHTML = '';
          cityInput.value = '';
        };
        locationsBox.appendChild(b);
      });
    } catch (err) {
      notice(err instanceof Error ? err.message : strings().connectionError('search'), true);
    } finally {
      citySearchBtn.disabled = false;
    }
  };

  saveAllBtn.onclick = async () => {
    if (!settingsData || !baseline) return;
    const s = strings();
    if (!sleepStartInput.reportValidity() || !sleepEndInput.reportValidity()) return;
    if (!welcomeP.hidden && selectedLocation === baseline.selectedLocation) {
      homeDetails.open = true;
      cityInput.focus();
      notice(s.chooseCityError, true);
      return;
    }
    const next = draft();
    settingsSection.inert = true;
    saveAllBtn.textContent = s.saving;
    try {
      const { sleep, screensaver } = settingsData.display;
      const updated = {
        ...screensaver,
        note: editedNote(next),
        winterTheme: winterMode,
      };
      if (clockPreset !== baseline.clockPreset || next.date !== baseline.date) {
        const preset = clockPreset === 'center'
          ? { x: 50, y: 50, scale: 1.4 }
          : { x: 18, y: 82, scale: 1 };
        const baseClock = clockPreset === baseline.clockPreset && screensaver.clock
          ? screensaver.clock
          : { color: screensaver.clock?.color ?? 'light', ...preset };
        updated.clock = {
          ...baseClock,
          showDate: next.date,
        };
      }

      const payload: SettingsPatch & { display: FrameSettings['display'] } = {
        expectedRevision: settingsData.revision,
        display: {
          sleep: {
            ...sleep,
            enabled: next.sleep,
            startMinute: timeToMins(next.start, sleep.startMinute),
            endMinute: timeToMins(next.end, sleep.endMinute),
          },
          screensaver: updated,
        },
      };

      const moved = selectedLocation !== baseline.selectedLocation;
      if (moved && selectedLocation) payload.weatherLocation = selectedLocation;

      if (next.members !== baseline.members) {
        const parsedMembers = parseMembers(next.members);
        if (!parsedMembers) throw new Error(s.invalidMembers);
        payload.members = parsedMembers;
      }

      if (
        !settingsData.revision
        || moved
        || next.language !== baseline.language
        || JSON.stringify(next.shortcuts) !== JSON.stringify(baseline.shortcuts)
      ) {
        if (next.shortcuts.some(value => !value)) throw new Error(s.fillQuickNotes);
        payload.household = { language: next.language };
        if (JSON.stringify(next.shortcuts) !== JSON.stringify(defaultNotes())) {
          payload.household.shortcuts = next.shortcuts as [string, string, string, string];
        }
      }

      if (next.interval !== baseline.interval && screensaver.background.kind === 'slideshow') {
        updated.background = { ...screensaver.background, intervalSeconds: Number(next.interval) };
      }
      const patch = next.photos !== baseline.photos
        ? albumPatch(payload, album, Number(next.interval))
        : payload;
      renderSettings(await api.patchSettings(patch));
      photoProgress.hidden = true;
      notice(s.changesSaved);
    } catch (err) {
      notice(s.couldNotSave + (err instanceof Error ? err.message : ''), true);
    } finally {
      settingsSection.inert = false;
      saveAllBtn.textContent = s.saveChanges;
    }
  };

  function clearBackupPoll(): void {
    if (backupTimer !== null) {
      window.clearTimeout(backupTimer);
      backupTimer = null;
    }
  }

  function triggerBackupDownload(): void {
    const link = document.createElement('a');
    link.href = '/api/backup/export';
    link.download = 'smart-ramka-backup.zip';
    link.style.display = 'none';
    document.body.appendChild(link);
    link.click();
    link.remove();
  }

  function pollBackupUntilApproved(actionId: string, onApproved: () => Promise<void>): void {
    const s = strings();
    backupTimer = window.setTimeout(async () => {
      try {
        const st = await api.pollBackupStatus(actionId);
        if (!backupBusy) return;
        if (st.status === 'pending') {
          pollBackupUntilApproved(actionId, onApproved);
          return;
        }
        if (st.status === 'approved') {
          backupCancelBtn.hidden = true;
          await onApproved();
          return;
        }
        setBackupBusy(false, false);
        setBackupStatus(st.status === 'denied' ? s.backupDenied : s.backupExpired, true);
      } catch (err) {
        setBackupBusy(false, false);
        setBackupStatus(err instanceof Error ? err.message : s.connectionError('backup'), true);
      }
    }, 1000);
  }

  backupExportBtn.onclick = async () => {
    if (backupBusy || uploading) return;
    const s = strings();
    setBackupBusy(true, true);
    setBackupStatus(s.backupWaitingExport, false);
    try {
      const req = await api.requestBackupExport();
      pollBackupUntilApproved(req.actionId, async () => {
        setBackupStatus(s.backupDownloading, false);
        triggerBackupDownload();
        setBackupBusy(false, false);
        setBackupStatus(s.backupExportDone, false);
      });
    } catch (err) {
      setBackupBusy(false, false);
      setBackupStatus(err instanceof Error ? err.message : s.connectionError('backup'), true);
    }
  };

  backupImportBtn.onclick = () => {
    if (backupBusy || uploading) return;
    backupFileInput.click();
  };

  backupFileInput.onchange = async event => {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    input.value = '';
    if (!file) return;
    const s = strings();
    if (dirty() && !window.confirm(s.backupConfirmUnsaved)) return;

    setBackupBusy(true, true);
    setBackupStatus(s.backupWaitingRestore, false);
    try {
      const req = await api.requestBackupRestore(file.name, file.size);
      pollBackupUntilApproved(req.actionId, async () => {
        setBackupStatus(s.backupUploading, false);
        try {
          await api.uploadBackupRestore(file);
          const refreshed = await api.getSettings();
          renderSettings(refreshed);
          setBackupBusy(false, false);
          setBackupStatus(s.backupRestoreDone, false);
        } catch (uploadErr) {
          setBackupBusy(false, false);
          setBackupStatus(uploadErr instanceof Error ? uploadErr.message : s.invalidBackupError, true);
        }
      });
    } catch (err) {
      setBackupBusy(false, false);
      setBackupStatus(err instanceof Error ? err.message : s.connectionError('backup'), true);
    }
  };

  backupCancelBtn.onclick = async () => {
    clearBackupPoll();
    try {
      await api.cancelBackup();
    } catch {
      // ignore cancel errors
    }
    setBackupBusy(false, false);
    setBackupStatus(null);
  };

  async function finishSession(): Promise<void> {
    const s = strings();
    if (dirty() && !window.confirm(s.discardConfirm)) return;
    const cancel = !pairSection.hidden;
    closing = true;
    if (pairTimer !== null) {
      window.clearTimeout(pairTimer);
      pairTimer = null;
    }
    clearBackupPoll();
    settingsSection.inert = true;
    cancelPairBtn.disabled = true;
    retryPairBtn.hidden = true;
    try {
      await api.disconnect();
      baseline = null;
      settingsSection.hidden = true;
      pairSection.hidden = true;
      finishedSection.hidden = false;
      stepEl.textContent = '';
      resultEl.textContent = cancel ? s.pairingCancelled : s.phoneDisconnected;
    } catch (err) {
      closing = false;
      settingsSection.inert = false;
      cancelPairBtn.disabled = false;
      const message = err instanceof Error ? err.message : '';
      if (cancel) pairError(s.couldNotCancel + message);
      else notice(s.couldNotDisconnect + message, true);
    }
  }

  doneBtn.onclick = () => void finishSession();
  cancelPairBtn.onclick = () => void finishSession();

  function pairError(message: string): void {
    retryPairBtn.hidden = !api.hasSession();
    cancelPairBtn.hidden = !api.hasSession();
    pairStatusEl.textContent = message;
    pairStatusEl.className = 'status error';
  }

  retryPairBtn.onclick = () => void checkSession();

  async function checkSession(initial?: SessionPollResponse): Promise<void> {
    const s = strings();
    retryPairBtn.hidden = true;
    pairStatusEl.className = 'status';
    pairStatusEl.textContent = s.checkingConnection;
    try {
      const session = initial || (await api.pollSession());
      if (closing) return;
      if (session.status === 'approved') {
        const data = await api.getSettings();
        if (closing) return;
        renderSettings(data);
        pairSection.hidden = true;
        settingsSection.hidden = false;
        stepEl.textContent = s.connected;
        return;
      }
      comparisonEl.hidden = false;
      codeEl.textContent = session.comparisonCode || '';
      pairDescriptionEl.textContent = '';
      pairStatusEl.textContent = s.confirmOnFrame;
      pairTimer = window.setTimeout(() => void checkSession(), 1500);
    } catch (err) {
      if (!closing) pairError(err instanceof Error ? err.message : s.connectionError('pair'));
    }
  }

  async function start(): Promise<void> {
    applyStaticStrings();
    const fragment = window.location.hash;
    window.history.replaceState(null, '', window.location.pathname + window.location.search);
    const parsed = parsePairFragment(fragment);
    try {
      let session: SessionPollResponse | undefined;
      if (parsed) {
        session = await api.claimPair(parsed.id, parsed.secret);
      } else {
        const saved = api.loadSavedSession();
        if (!saved) return;
      }
      cancelPairBtn.hidden = false;
      await checkSession(session);
    } catch (err) {
      pairError(err instanceof Error ? err.message : strings().connectionError('pair'));
    }
  }

  window.addEventListener('hashchange', () => window.location.reload());
  void start();
}

boot();
