import photoLimits from '../../config/photo-limits.json' with { type: 'json' };
import { z } from 'zod';
import { CloudError, database, decrypt, encrypt, type CloudEnv } from './core';
export const playbackAssetIdsSql = "SELECT json_extract(preferences_json,'$.display.screensaver.background.assetId') FROM ramka_settings WHERE id='frame' AND json_extract(preferences_json,'$.display.screensaver.background.kind')='image' UNION SELECT value FROM ramka_settings,json_each(COALESCE(json_extract(preferences_json,'$.display.screensaver.background.assetIds'),'[]')) WHERE ramka_settings.id='frame'";
export const retainedAssetIdsSql = playbackAssetIdsSql + " UNION SELECT value FROM ramka_settings,json_each(COALESCE(json_extract(preferences_json,'$.slideshowEditor.sourceAssetIds'),'[]')) WHERE ramka_settings.id='frame' UNION SELECT json_extract(value,'$.assetId') FROM ramka_settings,json_each(COALESCE(json_extract(preferences_json,'$.slideshowEditor.slides'),'[]')) WHERE ramka_settings.id='frame'";
export function retainedAssetIds(preferences: { display: import('../../src/features/cloud/schema').DisplayPreferences; slideshowEditor?: import('../../src/features/cloud/schema').SlideshowEditor | null }): string[] {
  return [...new Set([...backgroundAssetIds(preferences.display.screensaver.background), ...(preferences.slideshowEditor?.sourceAssetIds ?? []), ...(preferences.slideshowEditor?.slides.map(slide => slide.assetId) ?? [])])];
}

export function backgroundAssetIds(background: import('../../src/features/cloud/schema').FrameSettings['display']['screensaver']['background']): string[] {
  return background.kind === 'image' ? [background.assetId] : background.kind === 'slideshow' ? background.assetIds : [];
}
// Encrypted base64 is stored in D1: 1 MiB JPEG becomes <1.9 MB, below its 2 MB row limit.
export const MAX_BACKGROUND_BYTES = photoLimits.maxAssetBytes;
const MAX = MAX_BACKGROUND_BYTES;
export function jpegDimensions(bytes: Uint8Array): { width: number; height: number } {
  if (bytes[0] !== 255 || bytes[1] !== 216 || bytes[bytes.length - 2] !== 255 || bytes[bytes.length - 1] !== 217) throw new CloudError('invalid_image', 422);
  let offset = 2;
  while (offset + 4 < bytes.length) {
    if (bytes[offset++] !== 255) throw new CloudError('invalid_image', 422);
    while (bytes[offset] === 255) offset++;
    const marker = bytes[offset++];
    if (marker === 218 || marker === 217) break;
    const length = bytes[offset] * 256 + bytes[offset + 1];
    if (length < 2 || offset + length > bytes.length) break;
    if ([192, 193, 194].includes(marker)) {
      if (length < 8) break;
      const height = bytes[offset + 3] * 256 + bytes[offset + 4], width = bytes[offset + 5] * 256 + bytes[offset + 6];
      if (width < 1 || height < 1 || width > photoLimits.maxImageEdge || height > photoLimits.maxImageEdge || width * height > photoLimits.maxImagePixels) throw new CloudError('image_dimensions', 422);
      return { width, height };
    }
    offset += length;
  }
  throw new CloudError('invalid_image', 422);
}
export async function uploadBackground(request: Request, env: CloudEnv) {
  if (request.headers.get('Content-Type') !== 'image/jpeg') throw new CloudError('jpeg_required', 415);
  if (Number(request.headers.get('Content-Length') ?? '0') > MAX) throw new CloudError('body_too_large', 413);
  const reader = request.body?.getReader();
  if (!reader) throw new CloudError('invalid_image', 422);
  const chunks: Uint8Array[] = []; let size = 0;
  try { while (true) { const part = await reader.read(); if (part.done) break; size += part.value.length; if (size > MAX) throw new CloudError('body_too_large', 413); chunks.push(part.value); } } catch (error) { await reader.cancel(); throw error; }
  const bytes = new Uint8Array(size); let offset = 0; for (const chunk of chunks) { bytes.set(chunk, offset); offset += chunk.length; }
  jpegDimensions(bytes);
  let binary = ''; for (let i = 0; i < bytes.length; i += 8192) binary += String.fromCharCode(...bytes.subarray(i, i + 8192));
  await database(env).prepare(`DELETE FROM ramka_assets WHERE created_at<? AND id NOT IN (${retainedAssetIdsSql})`).bind(Date.now() - photoLimits.stagedAssetTtlMs).run();
  const count = await database(env).prepare(`SELECT COUNT(*) AS n FROM ramka_assets WHERE id NOT IN (${retainedAssetIdsSql})`).first<number>('n');
  if ((count ?? 0) >= photoLimits.maxStagedAssets) throw new CloudError('image_upload_limit', 422);
  const id = crypto.randomUUID();
  const inserted = await database(env).prepare(`INSERT INTO ramka_assets(id,cipher,created_at) SELECT ?,?,? WHERE (SELECT COUNT(*) FROM ramka_assets)<${photoLimits.maxTotalAssets} AND (SELECT COUNT(*) FROM ramka_assets WHERE id NOT IN (${retainedAssetIdsSql}))<${photoLimits.maxStagedAssets}`).bind(id, await encrypt(env, `asset:${id}`, { data: btoa(binary) }), Date.now()).run();
  if (inserted.meta.changes !== 1) throw new CloudError('image_upload_limit', 422);
  return { assetId: id };
}
export async function background(env: CloudEnv, id: string, preview = false) {
  if (!preview) {
    const selected = await database(env).prepare(`SELECT id FROM ramka_assets WHERE id=? AND id IN (${playbackAssetIdsSql})`).bind(id).first();
    if (!selected) throw new CloudError('not_found', 404);
  }
  const cipher = await database(env).prepare('SELECT cipher FROM ramka_assets WHERE id=?').bind(id).first<string>('cipher');
  if (!cipher) throw new CloudError('not_found', 404);
  const data = await decrypt(env, `asset:${id}`, cipher, z.object({ data: z.string().max(1398104) }));
  return new Response(Uint8Array.from(atob(data.data), (char) => char.charCodeAt(0)), { headers: { 'Content-Type': 'image/jpeg', 'Cache-Control': 'private, no-store', 'X-Content-Type-Options': 'nosniff' } });
}

export async function removeStagedBackground(env: CloudEnv, id: string) {
  await database(env).prepare(`DELETE FROM ramka_assets WHERE id=? AND id NOT IN (${retainedAssetIdsSql})`).bind(id).run();
  return { ok: true };
}
