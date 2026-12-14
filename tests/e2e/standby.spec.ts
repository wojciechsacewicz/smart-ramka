import { expect, test } from '@playwright/test';

const ASSET_A = '11111111-1111-4111-8111-111111111111';
const ASSET_B = '22222222-2222-4222-8222-222222222222';

function makeSettings(background: unknown) {
  return {
    schemaVersion: 2,
    revision: 1,
    weatherLocation: { label: 'Warsaw', latitude: 52.2297, longitude: 21.0122, timezone: 'Europe/Warsaw' },
    display: {
      sleep: { enabled: true, startMinute: 1320, endMinute: 420, timezone: 'Europe/Warsaw' },
      screensaver: {
        enabled: true,
        idleMinutes: 1,
        background,
        clock: { x: 18, y: 82, scale: 1, color: 'light', showDate: true },
      },
    },
    slideshowEditor: null,
    nativeDisplay: { appliedRevision: 1, acknowledgedAt: null, errorCode: null },
    sessionExpiresAt: null,
  };
}

test('local winter preview keeps the laundry note only until reload', async ({ page }) => {
  await page.goto('/ramka/?winter=1');
  await page.locator('main.sb-root').click();
  await page.getByRole('button', { name: 'Zostaw karteczkę' }).click();
  await page.getByRole('button', { name: 'Pranie do wyjęcia' }).click();
  const note = page.locator('.sb-pinned-note');
  await expect(note).toContainText('Pranie do wyjęcia');
  await page.reload();
  await expect(page.locator('main.sb-root')).toBeVisible();
  await expect(note).toHaveCount(0);
});

test('renders StandBy morning mode with slot clock, ice alert, and weather overlay on tap', async ({ page }) => {
  await page.goto('/ramka/?morning=1');

  await expect(page.locator('.sb-slot-time')).toBeVisible();
  await expect(page.locator('.sb-digit-reel')).toHaveCount(4);
  await expect(page.locator('.sb-morning-card')).toBeVisible();
  await expect(page.locator('.sb-ice-alert')).toContainText('gołoledź');

  // Tap opens detailed weather overlay (with 10s auto-close + Zostaw karteczkę)
  await page.locator('main.sb-root').click();
  const overlay = page.locator('[aria-label="Szczegółowa prognoza pogody"]');
  await expect(overlay).toHaveAttribute('data-open', 'true');
  await expect(page.locator('.sb-hour-cell')).toHaveCount(8);
  await expect(page.locator('.sb-day-cell')).toHaveCount(4);

  // Leave a 1-tap quick note and dismiss via Cancel / Trash overlay
  await page.getByRole('button', { name: 'Zostaw karteczkę' }).click();
  await expect(overlay).toHaveAttribute('data-open', 'false');
  await page.getByRole('button', { name: 'Nie zapomnij wziąć jedzenia do pracy' }).click();
  const note = page.locator('.sb-pinned-note');
  await expect(note).toBeVisible();
  await expect(note).toContainText('Nie zapomnij wziąć jedzenia do pracy');
  await note.click();
  await expect(note).toHaveAttribute('data-confirm', 'true');
  await page.getByRole('button', { name: 'Usuń karteczkę' }).click();
  await expect(note).toHaveCount(0);
});

test('hides morning card after 10:00 and shows compact weather beside date', async ({ page }) => {
  await page.goto('/ramka/?morning=0');

  await expect(page.locator('.sb-morning-card')).toHaveCount(0);
  await expect(page.locator('.sb-compact-weather')).toBeVisible();
});

test('supports center clock preset via query or settings', async ({ page }) => {
  await page.goto('/ramka/?morning=0&clock=center');
  await expect(page.locator('main.sb-root')).toHaveClass(/sb-root--center/);
  await expect(page.locator('.sb-clock')).toHaveClass(/sb-clock--center/);
});

test('plays 1280x800 photo slideshow smoothly with bounded DOM images', async ({ page }) => {
  await page.route('**/ramka/api/settings', route =>
    route.fulfill({
      json: makeSettings({
        kind: 'slideshow',
        assetIds: [ASSET_A, ASSET_B],
        intervalSeconds: 5,
        fit: 'cover',
        transition: { kind: 'fade', durationMs: 300 },
      }),
    }),
  );
  await page.route('**/ramka/api/background/**', route => {
    const color = route.request().url().endsWith(ASSET_A) ? '#264653' : '#e76f51';
    return route.fulfill({
      contentType: 'image/svg+xml',
      body: `<svg xmlns="http://www.w3.org/2000/svg" width="1280" height="800"><rect width="1280" height="800" fill="${color}"/></svg>`,
    });
  });

  await page.goto('/ramka/?morning=0');
  await expect(page.locator('.sb-photo-img').first()).toHaveAttribute('src', `/ramka/api/background/${ASSET_A}`);
  await expect(page.locator('.sb-stage')).toHaveClass(/sb-stage--photo/);
});

test('keeps the draft on rejection and shows a permanent note only after retry', async ({ page }) => {
  const settings = makeSettings({ kind: 'palette', palette: 'dark' });
  let attempts = 0;
  await page.route('**/ramka/api/settings', route => {
    if (route.request().method() === 'PATCH') {
      if (++attempts === 1) return route.fulfill({ status: 409, json: { error: 'settings_conflict' } });
      const { display } = route.request().postDataJSON();
      expect(display.screensaver.note).toEqual({ text: 'Do zobaczenia!', expiresAt: null });
      settings.display = display;
      settings.revision++;
    }
    return route.fulfill({ json: settings });
  });
  await page.goto('/ramka/?morning=1');
  await page.locator('main.sb-root').click();
  await page.getByRole('button', { name: 'Zostaw karteczkę' }).click();
  await page.getByRole('button', { name: 'Na zawsze' }).click();
  const draft = page.getByPlaceholder('Własna karteczka…');
  await draft.fill('Do zobaczenia!');
  await draft.press('Enter');
  await expect(page.getByRole('alert')).toContainText('Nie zapisano');
  await expect(draft).toHaveValue('Do zobaczenia!');
  await expect(page.locator('.sb-pinned-note')).toHaveCount(0);
  await draft.press('Enter');
  await expect(page.locator('.sb-pinned-note')).toContainText('Do zobaczenia!');
});

test('web fallback requires an explicit matching-code approval and keeps the approved session', async ({ page }) => {
  const id = 'a'.repeat(22);
  const pairing = { id, status: 'pending', comparisonCode: null, expiresAt: new Date(Date.now() + 300000).toISOString() };
  const path = '/ramka/api/settings/pairings';
  const actions: string[] = [];
  await page.route('**/api/settings/pairings**', route => {
    const url = new URL(route.request().url());
    const action = url.pathname.slice(path.length);
    actions.push(route.request().method() + ' ' + action);
    if (!action) return route.fulfill({ status: 201, json: {
      ...pairing, setupUrl: 'https://example.org/ramka/setup', qrRows: Array(21).fill('10'.repeat(10) + '1'),
    } });
    return route.fulfill({ json: {
      ...pairing, status: action === '/' + id ? 'claimed' : 'approved', comparisonCode: '000321',
    } });
  });
  await page.goto('/ramka/pair');
  await expect(page.getByRole('img', { name: 'Kod QR' })).toBeVisible();
  await expect(page.getByText('000321')).toBeVisible();
  expect(actions).toEqual(['POST ', 'GET /' + id]);
  await page.getByRole('button', { name: 'Kody są zgodne' }).click();
  await expect(page.getByRole('status')).toHaveText('Telefon połączony.');
  await page.getByRole('button', { name: 'Wróć do ramki' }).click();
  await expect(page.locator('main.sb-root')).toBeVisible();
  expect(actions.at(-1)).toBe('POST /' + id + '/approve');
});

test('English preview lets a visitor pin a sample note', async ({ page }) => {
  await page.goto('/ramka/?winter=1&lang=en');
  await page.locator('main.sb-root').click();
  await page.getByRole('button', { name: 'Leave a note' }).click();
  await page.getByRole('button', { name: 'Take out the laundry' }).click();
  await expect(page.locator('.sb-pinned-note')).toContainText('Take out the laundry');
});
