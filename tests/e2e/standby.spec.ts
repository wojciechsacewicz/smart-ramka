import { expect, test, type Locator } from '@playwright/test';

async function drawStroke(canvas: Locator) {
  await canvas.scrollIntoViewIfNeeded();
  const box = await canvas.boundingBox();
  if (!box) throw new Error('Sticky canvas has no bounding box');
  const startX = box.x + box.width * 0.25;
  const startY = box.y + box.height * 0.35;
  const endX = box.x + box.width * 0.75;
  const endY = box.y + box.height * 0.65;
  await canvas.page().mouse.move(startX, startY);
  await canvas.page().mouse.down();
  await canvas.page().mouse.move(endX, endY, { steps: 6 });
  await canvas.page().mouse.up();
}

test('local winter preview makes no backend API requests and keeps notes only until reload', async ({ page }) => {
  const apiRequests: string[] = [];
  page.on('request', req => {
    if (req.url().includes('/api/')) apiRequests.push(req.url());
  });

  await page.goto('/ramka/?winter=1');
  await expect(page.locator('main.sb-root')).toHaveAttribute('data-winter', 'true');
  await page.locator('main.sb-root').click();
  await page.getByRole('button', { name: 'Zostaw karteczkę' }).click();
  await page.getByRole('button', { name: 'Pranie do wyjęcia' }).click();
  const note = page.locator('.sb-pinned-note');
  await expect(note).toContainText('Pranie do wyjęcia');

  await page.reload();
  await expect(page.locator('main.sb-root')).toBeVisible();
  await expect(note).toHaveCount(0);
  expect(apiRequests).toEqual([]);
});

test('renders StandBy morning mode with slot clock, ice alert, weather overlay, and note dismissal', async ({ page }) => {
  await page.goto('/ramka/?morning=1');

  await expect(page.locator('.sb-slot-time')).toBeVisible();
  await expect(page.locator('.sb-digit-reel')).toHaveCount(4);
  await expect(page.locator('.sb-morning-card')).toBeVisible();
  await expect(page.locator('.sb-ice-alert')).toContainText('gołoledź');

  await page.locator('main.sb-root').click();
  const overlay = page.locator('[aria-label="Szczegółowa prognoza pogody"]');
  await expect(overlay).toHaveAttribute('data-open', 'true');
  await expect(page.locator('.sb-hour-cell')).toHaveCount(8);
  await expect(page.locator('.sb-day-cell')).toHaveCount(4);

  await page.getByRole('button', { name: 'Zostaw karteczkę' }).click();
  await expect(overlay).toHaveAttribute('data-open', 'false');
  await page.getByRole('button', { name: 'Nie zapomnij wziąć jedzenia do pracy' }).click();

  const note = page.locator('.sb-pinned-note');
  await expect(note).toBeVisible();
  await expect(note).toContainText('Nie zapomnij wziąć jedzenia do pracy');

  await note.click();
  await expect(note).toHaveAttribute('data-confirm', 'true');
  await page.getByRole('button', { name: 'Anuluj usuwanie' }).click();
  await expect(note).toHaveAttribute('data-confirm', 'false');
  await expect(note).toBeVisible();

  await note.click();
  await page.getByRole('button', { name: 'Usuń karteczkę' }).click();
  await expect(note).toHaveCount(0);
});

test('hides morning card after 10:00 and supports theme and center clock query presets', async ({ page }) => {
  await page.goto('/ramka/?morning=0&theme=night&clock=center');

  await expect(page.locator('.sb-morning-card')).toHaveCount(0);
  await expect(page.locator('.sb-compact-weather')).toBeVisible();
  await expect(page.locator('main.sb-root')).toHaveAttribute('data-theme', 'night');
  await expect(page.locator('main.sb-root')).toHaveClass(/sb-root--center/);
  await expect(page.locator('.sb-clock')).toHaveClass(/sb-clock--center/);
});

test('supports custom permanent text notes and handwritten drawings in the local composer', async ({ page }) => {
  await page.goto('/ramka/?morning=1');
  await page.locator('main.sb-root').click();
  await page.getByRole('button', { name: 'Zostaw karteczkę' }).click();

  await page.getByRole('button', { name: 'Na zawsze' }).click();
  const draft = page.getByPlaceholder('Własna karteczka…');
  await draft.fill('Do zobaczenia!');
  await draft.press('Enter');

  const note = page.locator('.sb-pinned-note');
  await expect(note).toContainText('Do zobaczenia!');
  await note.click();
  await page.getByRole('button', { name: 'Usuń karteczkę' }).click();
  await expect(note).toHaveCount(0);

  await page.locator('main.sb-root').click();
  await page.getByRole('button', { name: 'Zostaw karteczkę' }).click();
  const canvas = page.locator('.sb-sticky-canvas');
  const pinDrawing = page.locator('.sb-sticky-actions button.sb-mini-tool--primary');
  const undo = page.getByRole('button', { name: 'Cofnij' });
  await expect(pinDrawing).toBeDisabled();
  await expect(undo).toBeDisabled();

  await drawStroke(canvas);
  await expect(pinDrawing).toBeEnabled();
  await undo.click();
  await expect(pinDrawing).toBeDisabled();

  await drawStroke(canvas);
  await pinDrawing.click();
  await expect(page.locator('.sb-pinned-note--drawing')).toBeVisible();
  await expect(page.locator('.sb-pinned-note-img')).toHaveAttribute('src', /^data:image\/png;base64,/);
});

test('English preview renders localized forecast and note controls', async ({ page }) => {
  await page.goto('/ramka/?winter=1&lang=en');
  await expect(page.locator('html')).toHaveAttribute('lang', 'en');
  await page.locator('main.sb-root').click();
  await expect(page.locator('[aria-label="Weather details"]')).toHaveAttribute('data-open', 'true');
  await page.getByRole('button', { name: 'Leave a note' }).click();
  await page.getByRole('button', { name: 'Take out the laundry' }).click();

  const note = page.locator('.sb-pinned-note');
  await expect(note).toContainText('Take out the laundry');
  await note.click();
  await page.getByRole('button', { name: 'Remove note' }).click();
  await expect(note).toHaveCount(0);
});
