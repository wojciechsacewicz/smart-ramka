import { describe, expect, it } from 'vitest';
import { jpegDimensions } from '../../worker/cloud/background';
import { Script } from 'node:vm';
import { setupPage } from '../../worker/cloud/setup-page';
describe('phone and background boundaries', () => {
  it('rejects oversized JPEG dimensions and malformed images', () => {
    const jpeg = Uint8Array.from([255,216,255,192,0,11,8,3,32,5,0,1,1,17,0,255,217]);
    expect(jpegDimensions(jpeg)).toEqual({ width: 1280, height: 800 });
    jpeg[7] = 7; jpeg[8] = 128; // Portrait 1280×1920 keeps enough pixels for full-width cover.
    expect(jpegDimensions(jpeg)).toEqual({ width: 1280, height: 1920 });
    jpeg[9] = 11; expect(() => jpegDimensions(jpeg)).toThrow('image_dimensions'); // 2816px wide.
    expect(() => jpegDimensions(new Uint8Array([1,2,3]))).toThrow('invalid_image');
  });
  it('ships parseable selfcontained progressive configuration JavaScript', async () => {
    const html = await setupPage().text();
    const script = html.match(/<script nonce="[^"]+">([\s\S]*?)<\/script>/)?.[1];
    expect(script).toBeTruthy(); expect(() => new Script(script!)).not.toThrow();
    const intervalOptions = html.match(/<select id="photo-interval">([\s\S]*?)<\/select>/)?.[1];
    expect([...intervalOptions!.matchAll(/<option value="(\d+)"/g)].map(match => Number(match[1]))).toEqual([1800, 3600, 10800, 21600, 43200, 86400]);
    expect(html).toContain('Ustawienia ramki');
    expect(html).toContain('sessionStorage'); expect(html).toContain('expectedRevision');
  });
});
