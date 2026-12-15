import { execFileSync } from 'node:child_process';
import { ApiClient } from '../src/api';
import { albumFrom, albumPatch, removeSlide } from '../src/album';
import { defaultDisplayPreferences, defaultWeatherLocation } from '../src/schema';
import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it, vi } from 'vitest';
import { detectLanguage, dictionaries, shortcutDefaults } from '../src/i18n';
import { clampCrop, computeContainRect, computeCoverRect, defaultCropFor, SLIDE_HEIGHT, SLIDE_WIDTH } from '../src/photos';
import { formatBytes, minsToTime, parseMembers, parsePairFragment, timeToMins } from '../src/schema';

describe('phone panel logic and build invariants', () => {
  it('parses pairing fragments strictly without accepting malformed tokens', () => {
    const valid = `#pair=${'a'.repeat(22)}.${'B'.repeat(43)}`;
    expect(parsePairFragment(valid)).toEqual({ id: 'a'.repeat(22), secret: 'B'.repeat(43) });
    expect(parsePairFragment('')).toBeNull();
    expect(parsePairFragment('#pair=short.token')).toBeNull();
    expect(parsePairFragment(`#pair=${'a'.repeat(22)}.${'b'.repeat(42)}!`)).toBeNull();
  });

  it('detects bilingual UI preference from query, document lang, and navigator', () => {
    expect(detectLanguage('?lang=en', 'pl', 'pl-PL')).toBe('en');
    expect(detectLanguage('?lang=pl', 'en', 'en-US')).toBe('pl');
    expect(detectLanguage('', 'en', 'pl-PL')).toBe('en');
    expect(detectLanguage('', '', 'en-GB')).toBe('en');
    expect(detectLanguage('', '', 'pl-PL')).toBe('pl');
    expect(shortcutDefaults.pl).toHaveLength(4);
    expect(shortcutDefaults.en).toHaveLength(4);
    expect(dictionaries.pl.frameSettings).toBe('Ustawienia ramki');
    expect(dictionaries.en.frameSettings).toBe('Frame settings');
  });

  it('validates members, time helpers, and disk capacity formatting', () => {
    expect(parseMembers('Ala, Ola')).toEqual(['Ala', 'Ola']);
    expect(parseMembers('Ala, Ala')).toBeNull();
    expect(parseMembers('__proto__')).toBeNull();
    expect(parseMembers(Array.from({ length: 17 }, (_, i) => `P${i}`).join(','))).toBeNull();
    expect(minsToTime(1320)).toBe('22:00');
    expect(minsToTime(420)).toBe('07:00');
    expect(timeToMins('07:30', 0)).toBe(450);
    expect(timeToMins('bad', 420)).toBe(420);
    expect(formatBytes(512)).toBe('512 B');
    expect(formatBytes(2048)).toBe('2 KB');
    expect(formatBytes(120 * 1024 * 1024)).toBe('120 MB');
    expect(formatBytes(2.5 * 1024 * 1024 * 1024)).toBe('2.5 GB');
    expect(formatBytes(undefined)).toBeNull();
  });

  it('computes bounded 1280x800 cover and contain crop rectangles', () => {
    expect(defaultCropFor(2000, 1200).fit).toBe('cover');
    expect(defaultCropFor(1000, 1800).fit).toBe('blur');
    expect(clampCrop({ fit: 'cover', zoom: 9, panX: -5, panY: 5 })).toEqual({
      fit: 'cover',
      zoom: 3,
      panX: -1,
      panY: 1,
    });

    const cover = computeCoverRect(4000, 3000, SLIDE_WIDTH, SLIDE_HEIGHT, 2, 1, -1);
    expect(cover.rw).toBeCloseTo(2000, 1);
    expect(cover.rh).toBeCloseTo(1250, 1);
    expect(cover.sx).toBeCloseTo(2000, 1);
    expect(cover.sy).toBeCloseTo(0, 1);

    const contain = computeContainRect(800, 1600, SLIDE_WIDTH, SLIDE_HEIGHT, 1, 0, 0);
    expect(contain.width).toBeCloseTo(400, 1);
    expect(contain.height).toBeCloseTo(800, 1);
    expect(contain.dx).toBeCloseTo(440, 1);
    expect(contain.dy).toBeCloseTo(0, 1);
  });

  it('emits CSP-clean phone/dist artifacts with Intern font', () => {
    execFileSync(process.execPath, [join(import.meta.dirname, '..', 'build.ts')]);
    const distDir = join(import.meta.dirname, '..', 'dist');
    const htmlPath = join(distDir, 'index.html');
    expect(existsSync(htmlPath)).toBe(true);
    expect(existsSync(join(distDir, 'fonts', 'intern.woff2'))).toBe(true);
    const html = readFileSync(htmlPath, 'utf8');
    expect(html).not.toMatch(/<script(?![^>]*\bsrc=)[^>]*>[\s\S]+?<\/script>/i);
    expect(html).not.toMatch(/<style[^>]*>/i);
    const intervalOptions = html.match(/<select id="photo-interval">([\s\S]*?)<\/select>/)?.[1] || '';
    expect([...intervalOptions.matchAll(/<option value="(\d+)"/g)].map(m => Number(m[1]))).toEqual([
      1800, 3600, 10800, 21600, 43200, 86400,
    ]);
  });
});

describe('album edits', () => {
  it('keeps dormant, shared and unused originals while removing only an exclusive source', () => {
    const settings = {
      revision: 8,
      weatherLocation: defaultWeatherLocation,
      display: defaultDisplayPreferences,
      slideshowEditor: {
        sourceAssetIds: ['exclusive', 'shared', 'unused'],
        slides: [
          { assetId: 'pair', sources: [1, 0], fit: 'cover' as const, background: 'black' as const },
          { assetId: 'single', sources: [1], fit: 'contain' as const, background: 'blur' as const },
        ],
      },
    };
    const album = albumFrom(settings);
    removeSlide(album, 0);
    expect(album.sourceAssetIds).toEqual(['shared', 'unused']);
    expect(album.slides).toEqual([{ ...settings.slideshowEditor.slides[1], sources: [0] }]);
    expect(settings.slideshowEditor.slides[1].sources).toEqual([1]);
    removeSlide(album, 0);
    const patch = albumPatch({ expectedRevision: 8, display: settings.display }, album, 60);
    expect(patch.display?.screensaver.background).toEqual(settings.display.screensaver.background);
    expect(patch.slideshowEditor).toEqual({ sourceAssetIds: ['unused'], slides: [] });
  });
});

describe('WiFi transfers', () => {
  it('preserves large restore sizes and reports a change in disk space after approval', async () => {
    const api = new ApiClient(() => dictionaries.en);
    const size = 3 * 2 ** 30 + 37;
    const fetchMock = vi.fn<typeof fetch>()
      .mockResolvedValueOnce(Response.json({ actionId: 'approved' }, { status: 202 }))
      .mockResolvedValueOnce(Response.json({ error: 'storage_full' }, { status: 507 }))
      .mockResolvedValueOnce(Response.json({ error: 'body_too_large' }, { status: 413 }));
    vi.stubGlobal('fetch', fetchMock);
    try {
      await expect(api.requestBackupRestore('empty.zip', 0)).rejects.toThrow(dictionaries.en.invalidBackupError);
      await api.requestBackupRestore('album.zip', size);
      expect(JSON.parse(String(fetchMock.mock.calls[0][1]?.body))).toEqual({ filename: 'album.zip', size });
      const file = new File(['PK'], 'album.zip');
      await expect(api.uploadBackupRestore(file)).rejects.toThrow(dictionaries.en.storageFullError);
      expect(fetchMock.mock.calls[1][1]?.body).toBe(file);
      await expect(api.patchSettings({ expectedRevision: 1 })).rejects.toThrow(dictionaries.en.settingsTooLargeError);
    } finally {
      vi.unstubAllGlobals();
    }
  });
});
