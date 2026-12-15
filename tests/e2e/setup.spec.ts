import { expect, test, type Page } from '@playwright/test';
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import {
  defaultDisplayPreferences,
  defaultWeatherLocation,
  type DisplayPreferences,
  type FrameNote,
  type SettingsPatch,
} from '../../phone/src/schema';

const phoneDist = resolve(import.meta.dirname, '../../phone/dist');
if (!existsSync(join(phoneDist, 'index.html'))) {
  execFileSync(process.execPath, [resolve(import.meta.dirname, '../../phone/build.ts')], { stdio: 'inherit' });
}

const expires = new Date(Date.now() + 900000).toISOString();
const drawing = 'data:image/png;base64,AAAA';

function mimeFor(path: string): string {
  if (path.endsWith('.js')) return 'application/javascript; charset=utf-8';
  if (path.endsWith('.css')) return 'text/css; charset=utf-8';
  if (path.endsWith('.woff2')) return 'font/woff2';
  return 'application/octet-stream';
}

async function mountPhoneAssets(page: Page, lang: 'pl' | 'en' = 'pl') {
  const rawHtml = readFileSync(join(phoneDist, 'index.html'), 'utf8')
    .replace('<html lang="pl">', `<html lang="${lang}">`);

  await page.route('**/*', async route => {
    const url = new URL(route.request().url());
    if (url.pathname === '/' || url.pathname === '/index.html') {
      await route.fulfill({
        status: 200,
        contentType: 'text/html; charset=utf-8',
        body: rawHtml,
      });
      return;
    }
    if (url.pathname.startsWith('/assets/') || url.pathname.startsWith('/fonts/')) {
      const filePath = join(phoneDist, url.pathname.slice(1));
      if (existsSync(filePath)) {
        await route.fulfill({
          status: 200,
          contentType: mimeFor(filePath),
          body: readFileSync(filePath),
        });
        return;
      }
    }
    await route.fallback();
  });
}

async function phone(page: Page, note: FrameNote | null, lang: 'pl' | 'en' = 'pl') {
  await mountPhoneAssets(page, lang);
  await page.route('**/api/pair/session', route => route.fulfill({ json: { status: 'approved' } }));
  await page.addInitScript(
    exp => sessionStorage.setItem('ramka-phone-session', JSON.stringify({ csrf: 'test-csrf', expires: Date.parse(exp) })),
    expires,
  );
  let display: DisplayPreferences = {
    ...defaultDisplayPreferences,
    screensaver: { ...defaultDisplayPreferences.screensaver, note },
  };
  let revision = 1;
  await page.route('**/api/settings', async route => {
    if (route.request().method() === 'PATCH') {
      const patch = route.request().postDataJSON() as SettingsPatch;
      expect(patch.expectedRevision).toBe(revision++);
      if (patch.display) display = patch.display;
    }
    await route.fulfill({
      json: {
        display,
        revision,
        weatherLocation: defaultWeatherLocation,
        sessionExpiresAt: expires,
        capacity: { freeBytes: 480 * 1024 * 1024, usedBytes: 12 * 1024 * 1024, assetCount: 0 },
      },
    });
  });
  await page.goto('/');
  await expect(page.locator('#settings')).toBeVisible();
  expect(
    await page.evaluate(async () => {
      const faces = await document.fonts.load(getComputedStyle(document.body).font, 'Zażółć gęślą jaźń');
      return faces.map(face => face.family);
    }),
  ).toContain('Intern');
  return () => display.screensaver.note;
}

for (const note of [
  { drawing, expiresAt: null },
  { text: 'Pranie', expiresAt: expires },
]) {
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
  await page.route('**/api/pair/done', route => route.fulfill({ status: 500, json: { error: 'offline' } }), { times: 1 });
  page.once('dialog', dialog => dialog.accept());
  await page.locator('#done').click();
  await expect(page.locator('#notice')).toContainText('Nie odłączono');
  await page.route('**/api/pair/done', route => route.fulfill({ json: { ok: true } }));
  page.once('dialog', dialog => dialog.accept());
  await page.locator('#done').click();
  await expect(page.locator('#finished')).toHaveText('Telefon odłączony');
});

test('cancelling a pending phone strips the QR fragment and never claims a save', async ({ page }) => {
  await mountPhoneAssets(page, 'pl');
  await page.route('**/api/pair/claim', route =>
    route.fulfill({ json: { status: 'pending', comparisonCode: '000123', csrfToken: 'test-csrf', expiresAt: expires } }),
  );
  await page.route('**/api/pair/done', route => route.fulfill({ json: { ok: true } }));
  await page.goto('/#pair=' + 'a'.repeat(22) + '.' + 'b'.repeat(43));
  await expect(page.locator('#code')).toHaveText('000123');
  expect(page.url()).not.toContain('#pair=');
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
  await mountPhoneAssets(page, 'en');
  const london = { label: 'London', timezone: 'Europe/London', latitude: 51.5, longitude: -0.12 };
  let saved: SettingsPatch | undefined;
  await page.route('**/api/pair/session', route => route.fulfill({ json: { status: 'approved' } }));
  await page.route('**/api/settings/locations?**', route => route.fulfill({ json: { locations: [london] } }));
  await page.route('**/api/settings', async route => {
    if (route.request().method() === 'PATCH') saved = route.request().postDataJSON() as SettingsPatch;
    await route.fulfill({
      json: {
        display: defaultDisplayPreferences,
        revision: saved ? 1 : 0,
        weatherLocation: defaultWeatherLocation,
        ...saved,
      },
    });
  });
  await page.addInitScript(() =>
    sessionStorage.setItem('ramka-phone-session', JSON.stringify({ csrf: 'test-csrf', expires: Date.now() + 600000 })),
  );
  await page.goto('/');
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
  expect(saved).toMatchObject({
    weatherLocation: london,
    household: {
      language: 'en',
      shortcuts: ['Remember your lunch', 'Take out the laundry', 'Empty the dishwasher', 'Hi there!'],
    },
    members: ['Alex', 'Sam'],
  });
  await page.reload();
  await expect(page.getByText('Frame settings')).toBeVisible();
  await expect(page.locator('#welcome')).toBeHidden();
  await expect(page.locator('#heart')).toHaveValue('Hi there!');
});

test('uploads and crops a photo, displays disk capacity without a 200-slide cap, and handles backup restore confirmation', async ({ page }) => {
  await mountPhoneAssets(page, 'en');
  await page.route('**/api/pair/session', route => route.fulfill({ json: { status: 'approved' } }));
  await page.addInitScript(
    exp => sessionStorage.setItem('ramka-phone-session', JSON.stringify({ csrf: 'test-csrf', expires: Date.parse(exp) })),
    expires,
  );

  // Build 210 existing slides to verify pagination and absence of any 200-slide cap.
  const manyIds = Array.from({ length: 210 }, (_, i) => `00000000-0000-4000-8000-${String(i).padStart(12, '0')}`);
  let editor: SettingsPatch['slideshowEditor'] = {
    renderVersion: 2,
    sourceAssetIds: manyIds.map(id => id.replace(/^0/, '2')),
    slides: manyIds.map((assetId, i) => ({
      assetId, sources: i === 0 ? [1, 0] : [i], fit: 'contain', background: 'black',
    })),
  };
  let revision = 3;
  let uploadedCount = 0;
  let restoredBytes = 0;
  let restorePolls = 0;

  await page.route('**/api/capacity', route =>
    route.fulfill({ json: { freeBytes: 512 * 1024 * 1024, usedBytes: 80 * 1024 * 1024, assetCount: manyIds.length } }),
  );
  await page.route('**/api/settings/background/*', route =>
    route.fulfill({ status: 200, contentType: 'image/jpeg', body: Buffer.from([0xff, 0xd8, 0xff, 0xd9]) }),
  );
  await page.route('**/api/settings/background', async route => {
    if (route.request().method() === 'POST') {
      expect(route.request().headers()['content-type']).toBe('image/jpeg');
      expect(route.request().headers()['x-ramka-csrf']).toBe('test-csrf');
      uploadedCount++;
      await route.fulfill({ status: 201, json: { assetId: `11111111-1111-4111-8111-${String(uploadedCount).padStart(12, '0')}` } });
      return;
    }
    await route.fallback();
  });
  await page.route('**/api/settings', async route => {
    if (route.request().method() === 'PATCH') {
      const patch = route.request().postDataJSON() as SettingsPatch;
      revision = patch.expectedRevision + 1;
      const bg = patch.display?.screensaver.background;
      if (bg && bg.kind === 'slideshow') {
        expect(bg.assetIds.length).toBe(211);
        expect(patch.slideshowEditor?.slides[1]).toEqual({
          assetId: manyIds[0], sources: [1, 0], fit: 'contain', background: 'black',
        });
        expect(patch.slideshowEditor?.sourceAssetIds.slice(0, 210)).toEqual(editor?.sourceAssetIds);
        editor = patch.slideshowEditor;
        expect(patch.slideshowEditor?.sourceAssetIds[210]).toBe('11111111-1111-4111-8111-000000000001');
        expect(patch.slideshowEditor?.slides[210]).toEqual({
          assetId: bg.assetIds[210], sources: [210], fit: 'contain', background: 'blur',
        });
      }
    }
    await route.fulfill({
      json: {
        revision,
        slideshowEditor: editor,
        weatherLocation: defaultWeatherLocation,
        household: { language: 'en' },
        display: {
          ...defaultDisplayPreferences,
          screensaver: {
            ...defaultDisplayPreferences.screensaver,
            background: { kind: 'slideshow', assetIds: editor?.slides.map(slide => slide.assetId), intervalSeconds: 10800, fit: 'cover' },
          },
        },
        capacity: { freeBytes: 512 * 1024 * 1024, usedBytes: 80 * 1024 * 1024, assetCount: manyIds.length },
        sessionExpiresAt: expires,
      },
    });
  });

  await page.route('**/api/backup/restore/request', route =>
    route.fulfill({ status: 202, json: { actionId: 'act-1', kind: 'restore', status: 'pending', expiresAt: expires } }),
  );
  await page.route('**/api/backup/status?id=act-1', route => {
    restorePolls++;
    return route.fulfill({
      json: { actionId: 'act-1', kind: 'restore', status: restorePolls >= 1 ? 'approved' : 'pending', expiresAt: expires },
    });
  });
  await page.route('**/api/backup/restore', async route => {
    const body = route.request().postDataBuffer();
    restoredBytes = body?.length ?? 0;
    await route.fulfill({ json: { ok: true } });
  });

  await page.goto('/');
  await expect(page.locator('#photo-capacity')).toContainText('210 photos · 512 MB free');
  await expect(page.locator('#photo-grid .photo-tile')).toHaveCount(24);
  await expect(page.locator('#photo-more')).toContainText('Show more (186)');

  // Generate a real tiny PNG in browser and upload with interactive crop enabled.
  await page.locator('#photo-crop-toggle').check();
  const pngBuffer = await page.evaluate(async () => {
    const c = document.createElement('canvas');
    c.width = 160;
    c.height = 120;
    const ctx = c.getContext('2d')!;
    ctx.fillStyle = '#3366aa';
    ctx.fillRect(0, 0, 160, 120);
    const blob = await new Promise<Blob>(r => c.toBlob(b => r(b!), 'image/png'));
    return Array.from(new Uint8Array(await blob.arrayBuffer()));
  });

  await page.locator('#photo-input').setInputFiles({
    name: 'sample.png',
    mimeType: 'image/png',
    buffer: Buffer.from(pngBuffer),
  });

  await expect(page.locator('#crop-modal')).toBeVisible();
  await page.locator('#crop-fit-blur').click();
  await page.locator('#crop-apply').click();
  await expect(page.locator('#crop-modal')).toBeHidden();
  await expect(page.locator('#photo-capacity')).toContainText('211 photos');
  expect(uploadedCount).toBe(2);

  await page.getByRole('button', { name: 'Move earlier' }).first().click();
  await page.route('**/api/settings', route =>
    route.fulfill({ status: 409, json: { error: 'settings_conflict' } }), { times: 1 });
  await page.locator('#save-all').click();
  await expect(page.locator('#notice')).toContainText('Could not save.');
  await expect(page.locator('#photo-capacity')).toContainText('211 photos');
  await page.locator('#save-all').click();
  await expect(page.locator('#notice')).toHaveText('Changes saved.');

  // Backup restore flow with physical confirmation polling.
  const fakeZip = Buffer.from([0x50, 0x4b, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00]);
  await page.locator('#backup-file').setInputFiles({
    name: 'smart-ramka-backup.zip',
    mimeType: 'application/zip',
    buffer: fakeZip,
  });
  await expect(page.locator('#backup-status')).toHaveText('Backup restored on the frame.');
  expect(restoredBytes).toBe(fakeZip.length);
});
