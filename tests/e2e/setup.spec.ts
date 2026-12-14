import { expect, test, type Page } from '@playwright/test';
import { setupPage } from '../../worker/cloud/setup-page';
import { defaultDisplayPreferences, settingsPatchSchema, type FrameNote } from '../../src/features/cloud/schema';

const expires = new Date(Date.now() + 900000).toISOString();
const drawing = 'data:image/png;base64,AAAA';

async function phone(page: Page, note: FrameNote) {
  const response = setupPage();
  const body = await response.text();
  await page.route('**/ramka/setup', route => route.fulfill({ body, headers: Object.fromEntries(response.headers) }));
  await page.route('**/pair/session', route => route.fulfill({ json: { status: 'approved' } }));
  await page.addInitScript(expires => sessionStorage.setItem('ramka-phone-session', JSON.stringify({
    csrf: 'test', expires: Date.parse(expires),
  })), expires);
  let display = { ...defaultDisplayPreferences, screensaver: { ...defaultDisplayPreferences.screensaver, note } };
  let revision = 1;
  await page.route('**/api/settings', async route => {
    if (route.request().method() === 'PATCH') {
      const patch = settingsPatchSchema.parse(route.request().postDataJSON());
      expect(patch.expectedRevision).toBe(revision++);
      display = patch.display! as typeof display;
    }
    await route.fulfill({ json: { display, revision, weatherLocation: { label: 'Warsaw' }, sessionExpiresAt: expires } });
  });
  await page.goto('/ramka/setup');
  await expect(page.locator('#settings')).toBeVisible();
  expect(await page.evaluate(async () => {
    const faces = await document.fonts.load(getComputedStyle(document.body).font, 'Zażółć gęślą jaźń');
    return faces.map(face => face.family);
  })).toContain('Intern');
  return () => display.screensaver.note;
}

for (const note of [{ drawing, expiresAt: null }, { text: 'Pranie', expiresAt: expires }]) {
  test('preserves ' + (note.drawing ? 'permanent drawing' : 'timed text') + ' until explicit removal', async ({ page }) => {
    const saved = await phone(page, note);
    await expect(page.locator('#note-text')).toHaveValue(note.text ?? '');
    await page.locator('#clock-date').click();
    await page.locator('#save-all').click();
    await expect(page.locator('#notice')).toHaveText('Zapisano zmiany.');
    expect(saved()).toEqual(note);
    await page.locator('#note-clear').click();
    await page.locator('#save-all').click();
    await expect(page.locator('#save-all')).toBeDisabled();
    expect(saved()).toBeNull();
  });
}

test('retains failed edits, confirms discard and reports failed disconnect', async ({ page }) => {
  await phone(page, { drawing, expiresAt: expires });
  await page.route('**/api/settings', route => route.fulfill({ status: 409, json: { error: 'settings_conflict' } }));
  await page.locator('#note-text').fill('Wracam o 19');
  await page.locator('#save-all').click();
  await expect(page.locator('#notice')).toContainText('Nie zapisano');
  page.once('dialog', dialog => dialog.dismiss());
  await page.locator('#done').click();
  await expect(page.locator('#note-text')).toHaveValue('Wracam o 19');
  await page.route('**/pair/done', route => route.fulfill({ status: 500, json: { error: 'offline' } }), { times: 1 });
  page.once('dialog', dialog => dialog.accept());
  await page.locator('#done').click();
  await expect(page.locator('#notice')).toContainText('Nie odłączono');
  await page.route('**/pair/done', route => route.fulfill({ json: { ok: true } }));
  page.once('dialog', dialog => dialog.accept());
  await page.locator('#done').click();
  await expect(page.locator('#finished')).toHaveText('Telefon odłączony');
});

test('cancelling a pending phone never claims a save', async ({ page }) => {
  const response = setupPage();
  const body = await response.text();
  await page.route('**/ramka/setup*', route => route.fulfill({ body, headers: Object.fromEntries(response.headers) }));
  await page.route('**/pair/claim', route => route.fulfill({ json: { status: 'pending', comparisonCode: '000123', csrfToken: 'test', expiresAt: expires } }));
  await page.route('**/pair/done', route => route.fulfill({ json: { ok: true } }));
  await page.goto('/ramka/setup#pair=' + 'a'.repeat(22) + '.' + 'b'.repeat(43));
  await expect(page.locator('#code')).toHaveText('000123');
  await page.locator('#cancel-pair').click();
  await expect(page.locator('#finished')).toHaveText('Parowanie anulowane');
});

test('editing duration preserves a drawing and replacing it with text is explicit', async ({ page }) => {
  const saved = await phone(page, { drawing, expiresAt: expires });
  await page.locator('#note-hours').selectOption('0');
  await page.locator('#save-all').click();
  await expect(page.locator('#notice')).toHaveText('Zapisano zmiany.');
  expect(saved()).toEqual({ drawing, expiresAt: null });
  await page.locator('#note-text').fill('Miłego dnia!');
  await page.locator('#save-all').click();
  await expect(page.locator('#save-all')).toBeDisabled();
  expect(saved()).toEqual({ text: 'Miłego dnia!', expiresAt: null });
});

test('sets up an English household and keeps custom quick notes on reload', async ({ page }) => {
  const response = setupPage(false, true);
  const body = await response.text();
  const london = { label: 'London', timezone: 'Europe/London', latitude: 51.5, longitude: -0.12 };
  let saved: ReturnType<typeof settingsPatchSchema.parse> | undefined;
  await page.route('**/ramka/setup', route => route.fulfill({ body, headers: Object.fromEntries(response.headers) }));
  await page.route('**/pair/session', route => route.fulfill({ json: { status: 'approved' } }));
  await page.route('**/settings/locations?**', route => route.fulfill({ json: { locations: [london] } }));
  await page.route('**/api/settings', async route => {
    if (route.request().method() === 'PATCH') saved = settingsPatchSchema.parse(route.request().postDataJSON());
    await route.fulfill({ json: { display: defaultDisplayPreferences, revision: saved ? 1 : 0, weatherLocation: { label: 'Warsaw' }, ...saved } });
  });
  await page.addInitScript(() => sessionStorage.setItem('ramka-phone-session', JSON.stringify({ csrf: 'test', expires: Date.now() + 600000 })));
  await page.goto('/ramka/setup');
  await expect(page.getByText('Set up your frame')).toBeVisible();
  await page.locator('#save-all').click();
  await expect(page.locator('#notice')).toContainText('Choose a city');
  expect(saved).toBeUndefined();
  await page.locator('#city').fill('London');
  await page.locator('#city-search').click();
  await page.getByRole('button', { name: 'London' }).click();
  await page.locator('#members').fill('Alex, Sam');
  await page.getByText('Quick notes').click();
  await page.locator('#heart').fill('Hi there!');
  await page.locator('#save-all').click();
  await expect(page.locator('#notice')).toHaveText('Changes saved.');
  expect(saved).toMatchObject({ weatherLocation: london, household: { language: 'en', shortcuts: ['Remember your lunch', 'Take out the laundry', 'Empty the dishwasher', 'Hi there!'] },
    members: ['Alex', 'Sam'] });
  await page.reload();
  await expect(page.getByText('Frame settings')).toBeVisible();
  await expect(page.locator('#welcome')).toBeHidden();
  await expect(page.locator('#heart')).toHaveValue('Hi there!');
});
