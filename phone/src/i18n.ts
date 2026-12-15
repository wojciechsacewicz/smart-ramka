export type Language = 'pl' | 'en';

export const shortcutDefaults: Record<Language, [string, string, string, string]> = {
  pl: [
    'Nie zapomnij wziąć jedzenia do pracy',
    'Pranie do wyjęcia',
    'Zmywarka do rozpakowania',
    'Miłego dnia!',
  ],
  en: [
    'Remember your lunch',
    'Take out the laundry',
    'Empty the dishwasher',
    'Have a great day!',
  ],
};

export interface Strings {
  pageTitle: string;
  connectPhone: string;
  pairDescription: string;
  checkCode: string;
  confirmCodeHint: string;
  waitingConnection: string;
  tryAgain: string;
  cancel: string;
  lanTrustNote: string;
  frameSettings: string;
  setupFrame: string;
  homeAndLanguage: string;
  welcomeCity: string;
  frameLanguage: string;
  cityLabel: string;
  cityPlaceholder: string;
  search: string;
  membersLabel: string;
  quickNotes: string;
  lunch: string;
  laundry: string;
  dishes: string;
  greeting: string;
  restoreDefaults: string;
  pinnedNote: string;
  noteLabel: string;
  notePlaceholder: string;
  noteDurationAria: string;
  keepDuration: string;
  forever: string;
  hours3: string;
  hours6: string;
  hours24: string;
  remove: string;
  photosHeading: string;
  pairPortraitDiptych: string;
  cropBeforeUpload: string;
  changePhotoEvery: string;
  mins30: string;
  hour1: string;
  hours3Interval: string;
  hours6Interval: string;
  hours12Interval: string;
  hours24Interval: string;
  addPhotos: string;
  showMorePhotos: (remaining: number) => string;
  moveEarlier: string;
  cropPhotoBtn: string;
  slideAlt: (index: number) => string;
  clockHeading: string;
  clockLayout: string;
  clockLayoutAria: string;
  clockCorner: string;
  clockCenter: string;
  showDate: string;
  winterLabel: string;
  winterAria: string;
  winterAuto: string;
  winterOn: string;
  winterOff: string;
  sleepHeading: string;
  sleepAuto: string;
  sleepStart: string;
  sleepEnd: string;
  backupHeading: string;
  backupDescription: string;
  backupExportBtn: string;
  backupImportBtn: string;
  backupCancelBtn: string;
  backupWaitingExport: string;
  backupWaitingRestore: string;
  backupDownloading: string;
  backupUploading: string;
  backupExportDone: string;
  backupRestoreDone: string;
  backupDenied: string;
  backupExpired: string;
  backupConfirmUnsaved: string;
  saveChanges: string;
  saving: string;
  disconnectPhone: string;
  connected: string;
  checkingConnection: string;
  confirmOnFrame: string;
  pairingCancelled: string;
  phoneDisconnected: string;
  discardConfirm: string;
  couldNotCancel: string;
  couldNotDisconnect: string;
  couldNotSave: string;
  changesSaved: string;
  chooseCityError: string;
  noMatchingCity: string;
  invalidMembers: string;
  fillQuickNotes: string;
  useRemoveNote: string;
  noteWillBeRemoved: string;
  drawingPrefix: string;
  untilPrefix: string;
  sessionExpiresIn: (minutes: number) => string;
  sessionExpiredError: string;
  conflictError: string;
  settingsBusyError: string;
  settingsTooLargeError: string;
  storageFullError: string;
  frameUnavailableError: string;
  invalidBackupError: string;
  backupBusyError: string;
  connectionError: (code: string | number) => string;
  photoReadError: string;
  photoUploadFailed: (code: string | number) => string;
  preparingPhoto: (index: number, total: number) => string;
  uploadingSlide: (index: number, total: number) => string;
  addedSlides: (count: number) => string;
  cropTitle: string;
  cropHint: string;
  cropFitCover: string;
  cropFitBlur: string;
  cropFitBlack: string;
  cropZoom: string;
  cropReset: string;
  cropApply: string;
  capacitySummary: (count: number, freeLabel: string | null) => string;
  locale: string;
}

const pl: Strings = {
  pageTitle: 'Smart Ramka · Ustawienia',
  connectPhone: 'Połącz telefon',
  pairDescription: 'Przytrzymaj dwa palce na ramce przez 1,5 sekundy. Wybierz „Połącz telefon” i zeskanuj kod QR.',
  checkCode: 'Sprawdź kod',
  confirmCodeHint: 'Zatwierdź ten sam kod na ekranie ramki.',
  waitingConnection: 'Czekamy na połączenie…',
  tryAgain: 'Spróbuj ponownie',
  cancel: 'Anuluj',
  lanTrustNote: 'Połączenie lokalne w domowej sieci Wi-Fi (HTTP). Używaj tylko w zaufanej sieci.',
  frameSettings: 'Ustawienia ramki',
  setupFrame: 'Skonfiguruj ramkę',
  homeAndLanguage: 'Dom i język',
  welcomeCity: 'Wybierz miasto z listy. Ramka dopasuje zegar, pogodę i jasność do Twojej lokalizacji.',
  frameLanguage: 'Język ramki',
  cityLabel: 'Miasto:',
  cityPlaceholder: 'Wpisz nazwę miasta',
  search: 'Szukaj',
  membersLabel: 'Domownicy (opcjonalnie, po przecinku)',
  quickNotes: 'Szybkie karteczki',
  lunch: 'Jedzenie',
  laundry: 'Pranie',
  dishes: 'Naczynia',
  greeting: 'Pozdrowienia',
  restoreDefaults: 'Przywróć domyślne teksty',
  pinnedNote: 'Karteczka na ramce',
  noteLabel: 'Wpisz lub podyktuj wiadomość',
  notePlaceholder: 'np. Wracam o 19, zrobię makaron',
  noteDurationAria: 'Czas wyświetlania',
  keepDuration: 'Bez zmian',
  forever: 'Na zawsze',
  hours3: 'Zniknie za 3 h',
  hours6: 'Zniknie za 6 h',
  hours24: 'Zniknie za 24 h',
  remove: 'Zdejmij',
  photosHeading: 'Zdjęcia (1280×800)',
  pairPortraitDiptych: 'Łącz pionowe zdjęcia w dyptyki (2 obok siebie)',
  cropBeforeUpload: 'Kadruj każde zdjęcie przed wysłaniem',
  changePhotoEvery: 'Zmiana zdjęcia co',
  mins30: '30 minut',
  hour1: '1 godzinę',
  hours3Interval: '3 godziny',
  hours6Interval: '6 godzin',
  hours12Interval: '12 godzin',
  hours24Interval: '24 godziny',
  addPhotos: '+ Dodaj zdjęcia',
  showMorePhotos: remaining => `Pokaż więcej (${remaining})`,
  moveEarlier: 'Przesuń wcześniej',
  cropPhotoBtn: 'Kadruj',
  slideAlt: idx => `Slajd ${idx}`,
  clockHeading: 'Zegar i pogoda',
  clockLayout: 'Układ zegara StandBy',
  clockLayoutAria: 'Układ zegara',
  clockCorner: 'Lewy dół',
  clockCenter: 'Duży środek',
  showDate: 'Pokazuj datę pod zegarem',
  winterLabel: 'Klimat zimowy (lampki + śnieg)',
  winterAria: 'Klimat zimowy',
  winterAuto: 'Auto (15.11–15.01)',
  winterOn: 'Wł.',
  winterOff: 'Wył.',
  sleepHeading: 'Sen ekranu',
  sleepAuto: 'Automatycznie gaś ekran w nocy',
  sleepStart: 'Wygaś od',
  sleepEnd: 'Obudź o',
  backupHeading: 'Kopia zapasowa',
  backupDescription: 'Pobierz lub przywróć ustawienia i zdjęcia w pliku ZIP. Każda operacja wymaga potwierdzenia na ekranie ramki.',
  backupExportBtn: 'Pobierz kopię',
  backupImportBtn: 'Przywróć kopię',
  backupCancelBtn: 'Anuluj operację kopii',
  backupWaitingExport: 'Potwierdź pobranie kopii zapasowej na ekranie ramki…',
  backupWaitingRestore: 'Potwierdź przywracanie kopii na ekranie ramki… Zastąpi obecne ustawienia i zdjęcia.',
  backupDownloading: 'Pobieranie kopii zapasowej…',
  backupUploading: 'Wysyłanie i przywracanie kopii…',
  backupExportDone: 'Rozpoczęto pobieranie kopii zapasowej.',
  backupRestoreDone: 'Przywrócono kopię zapasową na ramce.',
  backupDenied: 'Operacja kopii zapasowej została odrzucona na ramce.',
  backupExpired: 'Upłynął czas na potwierdzenie kopii zapasowej.',
  backupConfirmUnsaved: 'Masz niezapisane zmiany. Przywrócenie kopii je nadpisze. Kontynuować?',
  saveChanges: 'Zapisz zmiany na ramce',
  saving: 'Zapisywanie…',
  disconnectPhone: 'Odłącz telefon',
  connected: 'Połączono',
  checkingConnection: 'Sprawdzam połączenie…',
  confirmOnFrame: 'Potwierdź połączenie na ramce.',
  pairingCancelled: 'Parowanie anulowane',
  phoneDisconnected: 'Telefon odłączony',
  discardConfirm: 'Odłączyć telefon i odrzucić niezapisane zmiany?',
  couldNotCancel: 'Nie anulowano. ',
  couldNotDisconnect: 'Nie odłączono. ',
  couldNotSave: 'Nie zapisano. ',
  changesSaved: 'Zapisano zmiany.',
  chooseCityError: 'Wybierz miasto z wyników wyszukiwania.',
  noMatchingCity: 'Nie znaleziono miasta.',
  invalidMembers: 'Podaj do 16 różnych imion po maksymalnie 40 znaków.',
  fillQuickNotes: 'Uzupełnij wszystkie cztery karteczki.',
  useRemoveNote: 'Aby usunąć karteczkę, wybierz „Zdejmij”.',
  noteWillBeRemoved: 'Karteczka zniknie po zapisaniu.',
  drawingPrefix: 'Rysunek. Nowy tekst zastąpi rysunek. ',
  untilPrefix: 'Do ',
  sessionExpiresIn: mins => `Sesja telefonu aktywna jeszcze ~${mins} min`,
  sessionExpiredError: 'Sesja wygasła. Połącz telefon ponownie.',
  conflictError: 'Ustawienia zmieniły się na ramce. Skopiuj zmiany przed odświeżeniem.',
  settingsBusyError: 'Trwa zapis ustawień. Spróbuj ponownie za chwilę.',
  settingsTooLargeError: 'Ustawienia są za duże. Zmniejsz album i spróbuj ponownie.',
  storageFullError: 'Brak wystarczającej ilości miejsca na ramce.',
  frameUnavailableError: 'Ekran ramki nie jest dostępny do potwierdzenia.',
  invalidBackupError: 'Wybrany plik nie jest poprawną kopią zapasową ZIP.',
  backupBusyError: 'Inna operacja kopii zapasowej jest już w toku.',
  connectionError: code => `Błąd połączenia (${code}).`,
  photoReadError: 'Nie udało się odczytać zdjęcia.',
  photoUploadFailed: code => `Błąd wysyłania zdjęcia (${code})`,
  preparingPhoto: (i, total) => `Przygotowanie ${i} / ${total}…`,
  uploadingSlide: (i, total) => `Wysyłanie slajdu ${i} / ${total} (1280×800)…`,
  addedSlides: count => `Dodano ${count} slajd(ów). Kliknij „Zapisz zmiany na ramce”.`,
  cropTitle: 'Kadruj zdjęcie (1280×800)',
  cropHint: 'Przeciągnij, aby przesunąć kadr. Użyj suwaka, aby powiększyć.',
  cropFitCover: 'Wypełnij',
  cropFitBlur: 'Rozmyte tło',
  cropFitBlack: 'Czarne tło',
  cropZoom: 'Powiększenie',
  cropReset: 'Resetuj',
  cropApply: 'Zastosuj',
  capacitySummary: (count, freeLabel) => freeLabel ? `${count} zdjęć · ${freeLabel} wolne` : `${count} zdjęć`,
  locale: 'pl-PL',
};

const en: Strings = {
  pageTitle: 'Smart Ramka · Settings',
  connectPhone: 'Connect phone',
  pairDescription: 'Hold two fingers on the frame for 1.5 seconds. Choose “Connect phone” and scan the QR code.',
  checkCode: 'Check the code',
  confirmCodeHint: 'Confirm the same code on the frame.',
  waitingConnection: 'Waiting for connection…',
  tryAgain: 'Try again',
  cancel: 'Cancel',
  lanTrustNote: 'Direct local Wi-Fi connection (HTTP). Use only on your trusted home network.',
  frameSettings: 'Frame settings',
  setupFrame: 'Set up your frame',
  homeAndLanguage: 'Home and language',
  welcomeCity: 'Select your city from the results to set local time, weather and automatic brightness.',
  frameLanguage: 'Frame language',
  cityLabel: 'City:',
  cityPlaceholder: 'Enter a city',
  search: 'Search',
  membersLabel: 'Household members (optional, comma-separated)',
  quickNotes: 'Quick notes',
  lunch: 'Lunch',
  laundry: 'Laundry',
  dishes: 'Dishes',
  greeting: 'Greeting',
  restoreDefaults: 'Restore default messages',
  pinnedNote: 'Pinned note',
  noteLabel: 'Type or dictate a message',
  notePlaceholder: 'e.g. Home at 7, making pasta',
  noteDurationAria: 'Show for',
  keepDuration: 'Keep current duration',
  forever: 'Forever',
  hours3: 'Remove after 3 hours',
  hours6: 'Remove after 6 hours',
  hours24: 'Remove after 24 hours',
  remove: 'Remove',
  photosHeading: 'Photos (1280×800)',
  pairPortraitDiptych: 'Pair portrait photos side by side',
  cropBeforeUpload: 'Crop each photo before uploading',
  changePhotoEvery: 'Change photo every',
  mins30: '30 minutes',
  hour1: '1 hour',
  hours3Interval: '3 hours',
  hours6Interval: '6 hours',
  hours12Interval: '12 hours',
  hours24Interval: '24 hours',
  addPhotos: '+ Add photos',
  showMorePhotos: remaining => `Show more (${remaining})`,
  moveEarlier: 'Move earlier',
  cropPhotoBtn: 'Crop',
  slideAlt: idx => `Slide ${idx}`,
  clockHeading: 'Clock and weather',
  clockLayout: 'StandBy clock layout',
  clockLayoutAria: 'Clock layout',
  clockCorner: 'Bottom left',
  clockCenter: 'Large centre',
  showDate: 'Show date below the clock',
  winterLabel: 'Winter lights and snow',
  winterAria: 'Winter theme',
  winterAuto: 'Auto (15 Nov–15 Jan)',
  winterOn: 'On',
  winterOff: 'Off',
  sleepHeading: 'Sleep schedule',
  sleepAuto: 'Turn off the screen at night',
  sleepStart: 'Sleep at',
  sleepEnd: 'Wake at',
  backupHeading: 'Backup',
  backupDescription: 'Download or restore settings and photos as a ZIP archive. Both actions require physical confirmation on the frame.',
  backupExportBtn: 'Download backup',
  backupImportBtn: 'Restore backup',
  backupCancelBtn: 'Cancel backup action',
  backupWaitingExport: 'Confirm backup download on the frame screen…',
  backupWaitingRestore: 'Confirm backup restore on the frame screen… This replaces current settings and photos.',
  backupDownloading: 'Downloading backup…',
  backupUploading: 'Uploading and restoring backup…',
  backupExportDone: 'Backup download started.',
  backupRestoreDone: 'Backup restored on the frame.',
  backupDenied: 'Backup action was declined on the frame.',
  backupExpired: 'Backup confirmation timed out.',
  backupConfirmUnsaved: 'You have unsaved edits. Restoring a backup will replace them. Continue?',
  saveChanges: 'Save changes',
  saving: 'Saving…',
  disconnectPhone: 'Disconnect phone',
  connected: 'Connected',
  checkingConnection: 'Checking connection…',
  confirmOnFrame: 'Confirm on the frame.',
  pairingCancelled: 'Pairing cancelled',
  phoneDisconnected: 'Phone disconnected',
  discardConfirm: 'Disconnect phone and discard unsaved changes?',
  couldNotCancel: 'Could not cancel. ',
  couldNotDisconnect: 'Could not disconnect. ',
  couldNotSave: 'Could not save. ',
  changesSaved: 'Changes saved.',
  chooseCityError: 'Choose a city from the search results.',
  noMatchingCity: 'No matching city.',
  invalidMembers: 'Enter up to 16 unique names, 40 characters each.',
  fillQuickNotes: 'Fill in all four quick notes.',
  useRemoveNote: 'Tap “Remove” to delete the note.',
  noteWillBeRemoved: 'Saving will remove the note.',
  drawingPrefix: 'Drawing. New text will replace it. ',
  untilPrefix: 'Until ',
  sessionExpiresIn: mins => `Phone session expires in ~${mins} min`,
  sessionExpiredError: 'Session expired. Connect your phone again.',
  conflictError: 'Frame settings changed. Copy your edits before refreshing.',
  settingsBusyError: 'Settings are being saved. Try again shortly.',
  settingsTooLargeError: 'Settings are too large. Reduce the album size and try again.',
  storageFullError: 'Not enough free storage space on the frame.',
  frameUnavailableError: 'Frame screen is unavailable for confirmation.',
  invalidBackupError: 'Selected file is not a valid ZIP backup.',
  backupBusyError: 'Another backup operation is already in progress.',
  connectionError: code => `Connection error (${code}).`,
  photoReadError: 'Could not read photo.',
  photoUploadFailed: code => `Photo upload failed (${code})`,
  preparingPhoto: (i, total) => `Preparing ${i} / ${total}…`,
  uploadingSlide: (i, total) => `Uploading slide ${i} / ${total} (1280×800)…`,
  addedSlides: count => `Added ${count} slide(s). Tap “Save changes”.`,
  cropTitle: 'Crop photo (1280×800)',
  cropHint: 'Drag to pan the frame. Use the slider to zoom.',
  cropFitCover: 'Fill',
  cropFitBlur: 'Blur fill',
  cropFitBlack: 'Black bars',
  cropZoom: 'Zoom',
  cropReset: 'Reset',
  cropApply: 'Apply',
  capacitySummary: (count, freeLabel) => freeLabel ? `${count} photos · ${freeLabel} free` : `${count} photos`,
  locale: 'en-GB',
};

export const dictionaries: Record<Language, Strings> = { pl, en };

export function detectLanguage(search: string, docLang: string | null | undefined, navLang: string | null | undefined): Language {
  const params = new URLSearchParams(search);
  const queryLang = params.get('lang');
  if (queryLang === 'en' || queryLang === 'pl') return queryLang;
  if (docLang === 'en' || docLang === 'pl') return docLang;
  const nav = (navLang || '').toLowerCase();
  if (nav && !nav.startsWith('pl')) return 'en';
  return 'pl';
}
