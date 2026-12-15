import type { Strings } from './i18n';
import type { BackupActionResponse, CapacityInfo, FrameSettings, SettingsPatch, WeatherLocation } from './schema';

const STORAGE_KEY = 'ramka-phone-session';

export interface StoredSession {
  csrf: string;
  expires: number;
}

export interface ClaimResponse {
  status: 'pending' | 'approved';
  comparisonCode: string;
  expiresAt: string;
  csrfToken: string;
}

export interface SessionPollResponse {
  status: 'pending' | 'approved';
  comparisonCode?: string;
  expiresAt?: string;
}

export class ApiClient {
  private csrf = '';
  private expires = 0;
  private getStrings: () => Strings;

  constructor(getStrings: () => Strings) {
    this.getStrings = getStrings;
  }

  hasSession(): boolean {
    return Boolean(this.csrf);
  }

  loadSavedSession(): StoredSession | null {
    try {
      const saved = JSON.parse(sessionStorage.getItem(STORAGE_KEY) || 'null') as StoredSession | null;
      if (!saved || typeof saved.csrf !== 'string' || !saved.csrf || saved.expires <= Date.now()) {
        this.forget();
        return null;
      }
      this.csrf = saved.csrf;
      this.expires = saved.expires;
      return saved;
    } catch {
      this.forget();
      return null;
    }
  }

  saveSession(csrf: string, expiresAtIso: string): void {
    this.csrf = csrf;
    this.expires = Date.parse(expiresAtIso);
    sessionStorage.setItem(STORAGE_KEY, JSON.stringify({ csrf: this.csrf, expires: this.expires }));
  }

  forget(): void {
    this.csrf = '';
    this.expires = 0;
    try {
      sessionStorage.removeItem(STORAGE_KEY);
    } catch {
      // ignore storage errors
    }
  }

  async claimPair(id: string, secret: string): Promise<ClaimResponse> {
    const data = await this.json<ClaimResponse>('pair/claim', 'POST', { id, secret });
    this.saveSession(data.csrfToken, data.expiresAt);
    return data;
  }

  async pollSession(): Promise<SessionPollResponse> {
    return this.json<SessionPollResponse>('pair/session', 'GET');
  }

  async disconnect(): Promise<void> {
    await this.json<{ ok: boolean }>('pair/done', 'POST', {});
    this.forget();
  }

  async getSettings(): Promise<FrameSettings> {
    return this.json<FrameSettings>('settings', 'GET');
  }

  async patchSettings(patch: SettingsPatch): Promise<FrameSettings> {
    return this.json<FrameSettings>('settings', 'PATCH', patch);
  }

  async getCapacity(): Promise<CapacityInfo> {
    return this.json<CapacityInfo>('capacity', 'GET');
  }

  async searchLocations(lang: string, query: string): Promise<{ locations: WeatherLocation[] }> {
    return this.json<{ locations: WeatherLocation[] }>(
      `settings/locations?lang=${encodeURIComponent(lang)}&q=${encodeURIComponent(query)}`,
      'GET',
    );
  }

  async uploadSlide(blob: Blob): Promise<string> {
    const s = this.getStrings();
    const res = await fetch('/api/settings/background', {
      method: 'POST',
      credentials: 'same-origin',
      cache: 'no-store',
      headers: {
        'Content-Type': 'image/jpeg',
        'X-Ramka-CSRF': this.csrf,
      },
      body: blob,
    });
    const data = await this.parseJsonSafe(res);
    if (!res.ok) {
      if (data.error === 'storage_full' || res.status === 507) throw new Error(s.storageFullError);
      if (data.error === 'session_expired' || data.error === 'session_required') {
        this.forget();
        throw new Error(s.sessionExpiredError);
      }
      const errCode = typeof data.error === 'string' && data.error ? data.error : res.status;
      throw new Error(s.photoUploadFailed(errCode));
    }
    return String(data.assetId);
  }

  async fetchSlideBlob(assetId: string): Promise<Blob> {
    const res = await fetch(`/api/settings/background/${encodeURIComponent(assetId)}`, {
      method: 'GET',
      credentials: 'same-origin',
      cache: 'no-store',
    });
    if (!res.ok) {
      throw new Error(this.getStrings().photoReadError);
    }
    return res.blob();
  }

  async requestBackupExport(): Promise<BackupActionResponse> {
    return this.json<BackupActionResponse>('backup/export/request', 'POST', {});
  }

  async requestBackupRestore(filename: string, size: number): Promise<BackupActionResponse> {
    if (!Number.isSafeInteger(size) || size <= 0) throw new Error(this.getStrings().invalidBackupError);
    return this.json<BackupActionResponse>('backup/restore/request', 'POST', { filename, size });
  }

  async pollBackupStatus(actionId: string): Promise<BackupActionResponse> {
    return this.json<BackupActionResponse>(`backup/status?id=${encodeURIComponent(actionId)}`, 'GET');
  }

  async cancelBackup(): Promise<void> {
    await this.json<{ ok: boolean }>('backup/cancel', 'POST', {});
  }

  async uploadBackupRestore(file: File): Promise<void> {
    const s = this.getStrings();
    const res = await fetch('/api/backup/restore', {
      method: 'POST',
      credentials: 'same-origin',
      cache: 'no-store',
      headers: {
        'Content-Type': 'application/zip',
        'X-Ramka-CSRF': this.csrf,
      },
      body: file,
    });
    const data = await this.parseJsonSafe(res);
    if (!res.ok) {
      throw this.mapError(res.status, data.error, s);
    }
  }

  private async json<T>(path: string, method: 'GET' | 'POST' | 'PATCH', body?: unknown): Promise<T> {
    const s = this.getStrings();
    const headers: Record<string, string> = {};
    if (method !== 'GET') {
      headers['Content-Type'] = 'application/json';
      if (this.csrf) headers['X-Ramka-CSRF'] = this.csrf;
    }
    const init: RequestInit = {
      method,
      credentials: 'same-origin',
      cache: 'no-store',
      headers,
    };
    if (method !== 'GET' && body !== undefined) {
      init.body = JSON.stringify(body);
    }
    const res = await fetch(`/api/${path}`, init);
    const data = await this.parseJsonSafe(res);
    if (!res.ok) {
      throw this.mapError(res.status, data.error, s);
    }
    return data as T;
  }

  private async parseJsonSafe(res: Response): Promise<Record<string, unknown>> {
    try {
      return (await res.json()) as Record<string, unknown>;
    } catch {
      return {};
    }
  }

  private mapError(status: number, errorCode: unknown, s: Strings): Error {
    const code = typeof errorCode === 'string' ? errorCode : '';
    if (code === 'session_expired' || code === 'session_required') {
      this.forget();
      return new Error(s.sessionExpiredError);
    }
    if (code === 'settings_busy') return new Error(s.settingsBusyError);
    if (code === 'settings_conflict') return new Error(s.conflictError);
    if (code === 'storage_full' || status === 507) return new Error(s.storageFullError);
    if (code === 'frame_unavailable') return new Error(s.frameUnavailableError);
    if (code === 'body_too_large') return new Error(s.settingsTooLargeError);
    if (['invalid_backup', 'invalid_backup_size', 'backup_size_mismatch'].includes(code)) {
      return new Error(s.invalidBackupError);
    }
    if (code === 'backup_busy') return new Error(s.backupBusyError);
    return new Error(s.connectionError(code || status));
  }
}
