import photoLimits from '../../config/photo-limits.json' with { type: 'json' };
import { z } from 'zod';
import { settingsPatchSchema, weatherLocationSchema, weatherSnapshotSchema } from '../../src/features/cloud/schema';
import { boundedFetch, CloudError, encryptionKey, json, originFor, prefersEnglish, readJson, requireOrigin, type CloudEnv } from './core';
import { handlePairing, requireSettingsAccess } from './pairing';
import { setupPage } from './setup-page';
import { settings, weather } from './store';
import { frameDisplay, patchPreferences, acknowledgeDisplay } from './preferences';
import { background, uploadBackground, removeStagedBackground } from './background';

export type { CloudEnv } from './core';

export async function handleCloudRequest(request: Request, env: CloudEnv, context: { deviceAuthenticated: boolean }): Promise<Response | null> {
  const url = new URL(request.url);
  const isCloud = url.pathname === '/ramka/setup' || /^\/ramka\/api\/(weather|pair|settings|background)(?:\/|$)/.test(url.pathname);
  if (!isCloud) return null;
  try {
    if (url.origin !== originFor(env)) throw new CloudError('origin_denied', 403);
    if (url.pathname === '/ramka/setup') {
      if (request.method !== 'GET' && request.method !== 'HEAD') throw new CloudError('method_not_allowed', 405);
      return setupPage(request.method === 'HEAD', prefersEnglish(request));
    }
    if (!['GET', 'HEAD'].includes(request.method)) {
      requireOrigin(request, env);
      if (url.pathname !== '/ramka/api/settings/background' && request.headers.get('Content-Type')?.split(';')[0].trim() !== 'application/json') {
        throw new CloudError('json_required', 415);
      }
    }
    if (/^\/ramka\/api\/background\/[a-f\d-]{36}$/.test(url.pathname)) {
      if (!context.deviceAuthenticated) throw new CloudError('device_required', 401);
      if (request.method !== 'GET') throw new CloudError('method_not_allowed', 405);
      return await background(env, url.pathname.slice(url.pathname.lastIndexOf('/') + 1));
    }
    const pairing = await handlePairing(request, env, context.deviceAuthenticated);
    if (pairing) return pairing;
    if (url.pathname === '/ramka/api/weather') {
      if (!context.deviceAuthenticated) throw new CloudError('device_required', 401);
      if (request.method !== 'GET') throw new CloudError('method_not_allowed', 405);
      await encryptionKey(env);
      const snapshot = weatherSnapshotSchema.parse(await weather(env));
      if (snapshot.data && url.searchParams.get('range') !== 'week') {
        snapshot.data.hourly = snapshot.data.hourly.slice(0, 24);
      }
      return json(snapshot);
    }
    if (!url.pathname.startsWith('/ramka/api/settings')) throw new CloudError('not_found', 404);
    const session = await requireSettingsAccess(request, env, context.deviceAuthenticated);
    await encryptionKey(env);
    const previewAsset = url.pathname.match(/^\/ramka\/api\/settings\/background\/([a-f\d-]{36})$/);
    if (previewAsset && request.method === 'GET') return await background(env, previewAsset[1], true);
    if (previewAsset && request.method === 'DELETE') return json(await removeStagedBackground(env, previewAsset[1]));
    if (url.pathname === '/ramka/api/settings/background' && request.method === 'POST') return json(await uploadBackground(request, env), 201);
    if (url.pathname === '/ramka/api/settings/display-applied' && request.method === 'POST') {
      if (!context.deviceAuthenticated) throw new CloudError('device_required', 401);
      return json(await acknowledgeDisplay(env, await readJson(request, z.object({ revision: z.number().int().nonnegative(), status: z.enum(['applied', 'error']), errorCode: z.string().max(80).nullable() }))));
    }
    if (url.pathname === '/ramka/api/settings') {
      if (request.method === 'GET' && url.searchParams.get('view') === 'display') {
        if (!context.deviceAuthenticated) throw new CloudError('device_required', 401);
        const display = await frameDisplay(env, url.searchParams.get('since'), url.searchParams.get('locale') === '1');
        return display ? json(display) : new Response(null, { status: 204 });
      }
      if (request.method === 'GET') return json(await settings(env, session?.expires_at ?? null));
      if (request.method === 'PATCH') {
        const input = await readJson(request, settingsPatchSchema, photoLimits.maxSettingsPayloadBytes);
        await patchPreferences(env, input);
        return json(await settings(env, session?.expires_at ?? null));
      }
    }
    if (url.pathname === '/ramka/api/settings/locations' && request.method === 'GET') {
      const query = z.string().trim().min(2).max(80).safeParse(url.searchParams.get('q'));
      if (!query.success) throw new CloudError('invalid_location_query', 422);
      const endpoint = new URL('https://geocoding-api.open-meteo.com/v1/search');
      endpoint.searchParams.set('name', query.data);
      endpoint.searchParams.set('count', '6');
      endpoint.searchParams.set('language', url.searchParams.get('lang') === 'en' ? 'en' : 'pl');
      const result = z.object({
        results: z.array(z.object({
          name: z.string(),
          latitude: z.number(),
          longitude: z.number(),
          timezone: z.string(),
          country: z.string().optional(),
          admin1: z.string().optional(),
        })).max(6).optional(),
      }).parse(JSON.parse(await boundedFetch(endpoint, 32_768)));
      return json({
        locations: (result.results ?? []).map((entry) => weatherLocationSchema.parse({
          label: [entry.name, entry.admin1, entry.country].filter(Boolean).join(', ').slice(0, 80),
          latitude: entry.latitude,
          longitude: entry.longitude,
          timezone: entry.timezone,
        })),
      });
    }
    throw new CloudError('not_found', 404);
  } catch (error) {
    return json({ error: error instanceof CloudError ? error.code : 'cloud_unavailable' }, error instanceof CloudError ? error.status : 503);
  }
}
