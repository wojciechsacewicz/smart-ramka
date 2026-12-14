import { useEffect, useSyncExternalStore } from 'react';
import { z } from 'zod';
import { weatherSnapshotSchema, settingsStatusSchema, type FrameNote, type DisplayPreferences } from './schema';

type SnapshotState<T> =
  | { kind: 'loading' }
  | { kind: 'error'; message: string }
  | { kind: 'ready'; data: T; refreshFailed: boolean };

const REFRESH_MS = 5 * 60_000;

export async function cloudRequest<T>(path: string, schema: z.ZodType<T>, method = 'GET', body?: unknown): Promise<T> {
  const controller = new AbortController();
  const timeout = window.setTimeout(() => controller.abort(), 20_000);
  try {
    const response = await fetch('/ramka/api/' + path, {
      signal: controller.signal,
      method,
      credentials: 'same-origin',
      cache: 'no-store',
      ...(method === 'GET' ? {} : { headers: { 'Content-Type': 'application/json' }, body: body === undefined ? undefined : JSON.stringify(body) }),
    });
    if (!response.ok) {
      throw new Error(response.status === 409 ? 'Ustawienia zmieniły się na innym urządzeniu.' : 'Nie udało się połączyć.');
    }
    return schema.parse(await response.json());
  } finally {
    window.clearTimeout(timeout);
  }
}

function createResource<T>(path: string, schema: z.ZodType<T>) {
  let state: SnapshotState<T> = { kind: 'loading' };
  let lastAttempt = 0;
  let pending: Promise<void> | null = null;
  let refreshQueued = false;
  const listeners = new Set<() => void>();
  const publish = (next: SnapshotState<T>) => {
    state = next;
    listeners.forEach((listener) => listener());
  };
  const refresh = (force = false) => {
    if (pending) {
      if (force) refreshQueued = true;
      return;
    }
    if (!force && Date.now() - lastAttempt < REFRESH_MS) return;
    lastAttempt = Date.now();
    if (state.kind === 'error') publish({ kind: 'loading' });
    pending = cloudRequest(path, schema)
      .then((data) => publish({ kind: 'ready', data, refreshFailed: false }))
      .catch(() => publish(state.kind === 'ready' ? { ...state, refreshFailed: true } : { kind: 'error', message: 'Nie udało się pobrać danych.' }))
      .finally(() => {
        pending = null;
        if (refreshQueued) {
          refreshQueued = false;
          refresh(true);
        }
      });
  };
  return {
    subscribe(listener: () => void) {
      listeners.add(listener);
      return () => { listeners.delete(listener); };
    },
    getSnapshot: () => state,
    accept(data: T) {
      publish({ kind: 'ready', data, refreshFailed: false });
      if (pending) refreshQueued = true;
    },
    refresh,
    invalidate() {
      lastAttempt = 0;
      if (listeners.size) refresh(true);
    },
  };
}

const weather = createResource('weather', weatherSnapshotSchema);
const settings = createResource('settings', settingsStatusSchema);

function useResource<T>(resource: ReturnType<typeof createResource<T>>, enabled = true) {
  const state = useSyncExternalStore(resource.subscribe, resource.getSnapshot);
  useEffect(() => {
    if (!enabled) return;
    resource.refresh();
    const interval = window.setInterval(() => { if (!document.hidden) resource.refresh(); }, REFRESH_MS);
    const onVisible = () => { if (!document.hidden) resource.refresh(); };
    const onOnline = () => resource.refresh(true);
    document.addEventListener('visibilitychange', onVisible);
    window.addEventListener('online', onOnline);
    return () => {
      window.clearInterval(interval);
      document.removeEventListener('visibilitychange', onVisible);
      window.removeEventListener('online', onOnline);
    };
  }, [resource, enabled]);
  return { state, retry: () => resource.refresh(true) };
}

export function useWeather() {
  return useResource(weather);
}

export function useFrameSettings() {
  return useResource(settings);
}

export async function saveFrameNote(expectedRevision: number, display: DisplayPreferences, note: FrameNote | null) {
  try {
    const saved = await cloudRequest('settings', settingsStatusSchema, 'PATCH', {
      expectedRevision,
      display: { ...display, screensaver: { ...display.screensaver, note } },
    });
    settings.accept(saved);
  } catch (error) {
    settings.invalidate();
    throw error;
  }
}
