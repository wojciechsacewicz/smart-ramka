import { z } from 'zod';
import { defaultWeatherLocation, weatherLocationSchema, weatherSnapshotSchema, type WeatherLocation, type WeatherSnapshot } from '../../src/features/cloud/schema';
import { CloudError, database, decrypt, encrypt, type CloudEnv } from './core';
import { fetchWeather } from './weather';
import { preferences } from './preferences';
const snapshotRowSchema = z.object({ cipher: z.string(), updated_at: z.number() });
async function getLocation(env: CloudEnv): Promise<WeatherLocation> {
  const row = await database(env).prepare("SELECT location_json FROM ramka_settings WHERE id='frame'").first();
  if (!row) return defaultWeatherLocation;
  const parsed = z.object({ location_json: z.string() }).parse(row);
  return weatherLocationSchema.parse(JSON.parse(parsed.location_json));
}
export async function settings(env: CloudEnv, expiresAt: number | null) {
  const { slideshowEditor, profilePreferences: _private, ...saved } = await preferences(env);
  return { schemaVersion: 2 as const, ...saved, ...(expiresAt !== null ? { slideshowEditor: slideshowEditor ?? null } : {}), sessionExpiresAt: expiresAt ? new Date(expiresAt).toISOString() : null };
}
async function snapshot<T>(env: CloudEnv, id: string, schema: z.ZodType<T>) {
  const row = await database(env).prepare('SELECT cipher,updated_at FROM ramka_snapshots WHERE id=?').bind(id).first();
  if (!row) return null;
  const parsed = snapshotRowSchema.parse(row);
  return { data: await decrypt(env, `snapshot:${id}`, parsed.cipher, schema), updatedAt: parsed.updated_at };
}
async function saveSnapshot(env: CloudEnv, id: string, data: unknown) {
  await database(env).prepare('INSERT INTO ramka_snapshots(id,cipher,updated_at) VALUES(?,?,?) ON CONFLICT(id) DO UPDATE SET cipher=excluded.cipher,updated_at=excluded.updated_at').bind(id, await encrypt(env, `snapshot:${id}`, data), Date.now()).run();
}
export async function weather(env: CloudEnv): Promise<WeatherSnapshot> {
  const location = await getLocation(env);
  const stored = await snapshot(env, 'weather', weatherSnapshotSchema);
  const cached = stored && JSON.stringify(stored.data.location) === JSON.stringify(location) ? stored : null;
  if (cached && cached.data.data?.hourly[0]?.isDay !== undefined && Date.now() - cached.updatedAt < 15 * 60_000) return cached.data;
  try {
    const result: WeatherSnapshot = { schemaVersion: 1, status: 'connected', updatedAt: new Date().toISOString(), location, attribution: 'Open-Meteo', data: await fetchWeather(location), errorCode: null };
    await saveSnapshot(env, 'weather', result);
    return result;
  } catch (error) {
    const errorCode = error instanceof CloudError ? error.code : 'weather_unavailable';
    return cached ? { ...cached.data, status: 'stale', errorCode } : { schemaVersion: 1, status: 'error', updatedAt: null, location, attribution: 'Open-Meteo', data: null, errorCode };
  }
}
