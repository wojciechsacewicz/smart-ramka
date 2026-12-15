import type { Language } from './i18n';

export interface WeatherLocation {
  label: string;
  latitude: number;
  longitude: number;
  timezone: string;
}

export interface FrameNote {
  text?: string;
  drawing?: string;
  expiresAt: string | null;
}

export interface ScreensaverClock {
  x: number;
  y: number;
  scale: number;
  color: 'light' | 'dark';
  showDate: boolean;
}

export type ScreensaverBackground =
  | { kind: 'palette'; palette: 'neutral' | 'warm' | 'dark' }
  | { kind: 'image'; assetId: string }
  | {
      kind: 'slideshow';
      assetIds: string[];
      intervalSeconds: number;
      fit: 'contain' | 'cover';
      transition?: { kind: 'fade' | 'slide' | 'none'; durationMs: number };
    };

export interface DisplayPreferences {
  sleep: {
    enabled: boolean;
    startMinute: number;
    endMinute: number;
    timezone: string;
  };
  screensaver: {
    enabled: boolean;
    idleMinutes: number;
    background: ScreensaverBackground;
    clock?: ScreensaverClock;
    winterTheme?: 'auto' | 'on' | 'off';
    note?: FrameNote | null;
  };
}

export interface HouseholdConfig {
  language: Language;
  shortcuts?: [string, string, string, string];
}

export interface CapacityInfo {
  usedBytes?: number;
  freeBytes?: number;
  availableBytes?: number;
  totalBytes?: number;
  assetCount?: number;
  photoCount?: number;
}

export interface SlideshowEditor {
  renderVersion?: 2;
  sourceAssetIds: string[];
  slides: Array<{
    sources: number[];
    assetId: string;
    fit: 'contain' | 'cover';
    background: 'blur' | 'black';
  }>;
}

export interface FrameSettings {
  slideshowEditor?: SlideshowEditor | null;
  revision: number;
  weatherLocation: WeatherLocation;
  members?: string[];
  household?: HouseholdConfig;
  display: DisplayPreferences;
  sessionExpiresAt?: string | null;
  capacity?: CapacityInfo;
}

export interface SettingsPatch {
  expectedRevision: number;
  weatherLocation?: WeatherLocation;
  members?: string[];
  household?: HouseholdConfig;
  display?: DisplayPreferences;
  slideshowEditor?: SlideshowEditor;
}

export interface BackupActionResponse {
  actionId: string;
  kind: 'export' | 'restore';
  status: 'pending' | 'approved' | 'denied' | 'expired' | 'consumed';
  expiresAt: string;
}

export const defaultWeatherLocation: WeatherLocation = {
  label: 'Warsaw',
  latitude: 52.2297,
  longitude: 21.0122,
  timezone: 'Europe/Warsaw',
};

export const defaultDisplayPreferences: DisplayPreferences = {
  sleep: {
    enabled: true,
    startMinute: 1320,
    endMinute: 420,
    timezone: 'Europe/Warsaw',
  },
  screensaver: {
    enabled: true,
    idleMinutes: 1,
    background: { kind: 'palette', palette: 'dark' },
    clock: { x: 18, y: 82, scale: 1, color: 'light', showDate: true },
  },
};

export function parseMembers(raw: string): string[] | null {
  const members = raw
    .split(',')
    .map(s => s.trim())
    .filter(Boolean);
  if (members.length > 16) return null;
  const seen = new Set<string>();
  for (const name of members) {
    if (name.length > 40 || name === '__proto__' || name === 'constructor' || name === 'prototype') {
      return null;
    }
    if (seen.has(name)) return null;
    seen.add(name);
  }
  return members;
}

export function minsToTime(mins: number): string {
  const safe = Math.max(0, Math.min(1439, Math.floor(mins)));
  const h = String(Math.floor(safe / 60) % 24).padStart(2, '0');
  const m = String(safe % 60).padStart(2, '0');
  return `${h}:${m}`;
}

export function timeToMins(val: string, fallback: number): number {
  const parts = (val || '').split(':').map(Number);
  if (parts.length !== 2 || !Number.isFinite(parts[0]) || !Number.isFinite(parts[1])) {
    return fallback;
  }
  return Math.max(0, Math.min(1439, parts[0] * 60 + parts[1]));
}

export function formatBytes(bytes: number | undefined): string | null {
  if (typeof bytes !== 'number' || !Number.isFinite(bytes) || bytes < 0) return null;
  if (bytes >= 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024 * 1024)).toFixed(1)} GB`;
  if (bytes >= 1024 * 1024) return `${Math.round(bytes / (1024 * 1024))} MB`;
  if (bytes >= 1024) return `${Math.round(bytes / 1024)} KB`;
  return `${bytes} B`;
}

export function parsePairFragment(hash: string): { id: string; secret: string } | null {
  const match = /^#pair=([A-Za-z0-9_-]{22})\.([A-Za-z0-9_-]{43})$/.exec(hash);
  if (!match) return null;
  return { id: match[1], secret: match[2] };
}
