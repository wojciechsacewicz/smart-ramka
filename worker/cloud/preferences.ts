import photoLimits from '../../config/photo-limits.json' with { type: 'json' };
import { z } from 'zod';
import { membersSchema, householdSchema, defaultDisplayPreferences, defaultWeatherLocation, displayPreferencesSchema, settingsPatchSchema, slideshowEditorSchema, weatherLocationSchema } from '../../src/features/cloud/schema';
import { CloudError, database, type CloudEnv } from './core';
import { retainedAssetIdsSql, retainedAssetIds } from './background';
const preferencesSchema = z.object({ members: membersSchema.optional(), household: householdSchema.optional(), display: displayPreferencesSchema, profilePreferences: z.unknown().optional(), slideshowEditor: slideshowEditorSchema.nullable().optional() });
const nativeSchema = z.object({ appliedRevision: z.number().int().nullable(), acknowledgedAt: z.string().nullable(), errorCode: z.string().nullable() });
async function ensure(env: CloudEnv) { await database(env).prepare("INSERT OR IGNORE INTO ramka_settings(id,location_json) VALUES('frame',?)").bind(JSON.stringify(defaultWeatherLocation)).run(); }
export async function frameDisplay(env: CloudEnv, since: string | null, localized = false) {
  const known = since !== null && /^(0|[1-9]\d{0,14})$/.test(since) ? Number(since) : -1;
  const row = await database(env).prepare(
    "SELECT revision, CASE WHEN revision = ? THEN NULL ELSE json_extract(preferences_json, '$.display') END AS display, CASE WHEN revision != ? AND ? THEN json_extract(preferences_json, '$.household') END AS household, CASE WHEN revision != ? AND ? THEN location_json END AS location FROM ramka_settings WHERE id='frame'"
  ).bind(known, known, Number(localized), known, Number(localized)).first<{ revision: number; display: string | null; household: string | null; location: string | null }>();
  const revision = row?.revision ?? 0;
  if (known === revision) return null;
  return { revision,
    ...(localized && revision === 0 && !row?.household ? { needsSetup: true } : {}),
    ...(localized && row?.location ? { weatherLocation: weatherLocationSchema.parse(JSON.parse(row.location)) } : {}),
    ...(row?.household ? { household: householdSchema.parse(JSON.parse(row.household)) } : {}),
    display: row?.display ? displayPreferencesSchema.parse(JSON.parse(row.display)) : defaultDisplayPreferences };
}

export async function preferences(env: CloudEnv) {
  const raw = await database(env).prepare("SELECT * FROM ramka_settings WHERE id='frame'").first();
  const row = z.object({ revision: z.number(), location_json: z.string(), preferences_json: z.string().nullable(), native_json: z.string().nullable() }).nullable().parse(raw);
  return { revision: row?.revision ?? 0, weatherLocation: row ? weatherLocationSchema.parse(JSON.parse(row.location_json)) : defaultWeatherLocation,
    ...preferencesSchema.parse(row?.preferences_json ? JSON.parse(row.preferences_json) : { display: defaultDisplayPreferences }),
    nativeDisplay: row?.native_json ? nativeSchema.parse(JSON.parse(row.native_json)) : { appliedRevision: null, acknowledgedAt: null, errorCode: null } };
}
export async function patchPreferences(env: CloudEnv, input: z.infer<typeof settingsPatchSchema>) {
  await ensure(env);
  const current = await preferences(env);
  if (current.revision !== input.expectedRevision) throw new CloudError('settings_conflict', 409);
  const next = preferencesSchema.parse({
    members: input.members ?? current.members,
    household: input.household ?? current.household,
    display: input.display ?? current.display,
    profilePreferences: current.profilePreferences,
    slideshowEditor: input.slideshowEditor === undefined ? current.slideshowEditor : input.slideshowEditor,
  });
  if (next.household) next.display.sleep.timezone = (input.weatherLocation ?? current.weatherLocation).timezone;
  const background = next.display.screensaver.background;
  if (next.slideshowEditor && background.kind === 'slideshow' && JSON.stringify(next.slideshowEditor.slides.map(slide => slide.assetId)) !== JSON.stringify(background.assetIds)) throw new CloudError('slideshow_mismatch', 422);
  const nextAssets = retainedAssetIds(next);
  if (nextAssets.length > photoLimits.maxRetainedAssets) throw new CloudError('image_upload_limit', 422);
  const assetsExist = nextAssets.length ? ' AND (SELECT COUNT(*) FROM ramka_assets WHERE id IN (SELECT value FROM json_each(?)))=?' : '';
  const result = await database(env).prepare("UPDATE ramka_settings SET revision=revision+1,location_json=?,preferences_json=? WHERE id='frame' AND revision=?" + assetsExist).bind(JSON.stringify(input.weatherLocation ?? current.weatherLocation), JSON.stringify(next), input.expectedRevision, ...(nextAssets.length ? [JSON.stringify(nextAssets), nextAssets.length] : [])).run();
  if (result.meta.changes !== 1) {
    if ((await preferences(env)).revision !== input.expectedRevision) throw new CloudError('settings_conflict', 409);
    throw new CloudError('background_missing', 422);
  }
  const removed = retainedAssetIds(current).filter(id => !nextAssets.includes(id));
  if (removed.length) await database(env).prepare(`DELETE FROM ramka_assets WHERE id IN (SELECT value FROM json_each(?)) AND id NOT IN (${retainedAssetIdsSql})`).bind(JSON.stringify(removed)).run();
  await database(env).prepare(`DELETE FROM ramka_assets WHERE id NOT IN (${retainedAssetIdsSql}) AND created_at<?`).bind(Date.now() - photoLimits.stagedAssetTtlMs).run();
  if (input.weatherLocation) await database(env).prepare("DELETE FROM ramka_snapshots WHERE id='weather'").run();
}
export async function acknowledgeDisplay(env: CloudEnv, input: { revision: number; status: 'applied' | 'error'; errorCode: string | null }) {
  await ensure(env);
  const current = await preferences(env);
  if (input.revision !== current.revision) throw new CloudError('settings_conflict', 409);
  const native = { appliedRevision: input.status === 'applied' ? input.revision : current.nativeDisplay.appliedRevision, acknowledgedAt: new Date().toISOString(), errorCode: input.status === 'error' ? input.errorCode ?? 'native_display_error' : null };
  const result = await database(env).prepare("UPDATE ramka_settings SET native_json=? WHERE id='frame' AND revision=?").bind(JSON.stringify(native), input.revision).run();
  if (result.meta.changes !== 1) throw new CloudError('settings_conflict', 409);
  return { ok: true };
}
