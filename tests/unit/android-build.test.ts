import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, describe, expect, it, vi } from 'vitest';
import photoLimits from '../../shared/photo-limits.json' with { type: 'json' };
import {
  ZXING_COORDINATES,
  ZXING_SHA256,
  ZXING_URL,
  ensureZxingJar,
  resolveBuildConfig,
  rewriteJavaPackage,
  stageAssets,
} from '../../android/build.ts';

const tempDirs: string[] = [];

function makeTempDir(prefix: string): string {
  const dir = mkdtempSync(join(tmpdir(), prefix));
  tempDirs.push(dir);
  return dir;
}

afterEach(() => {
  for (const dir of tempDirs.splice(0)) {
    rmSync(dir, { recursive: true, force: true });
  }
});

describe('local Android build configuration', () => {
  const manifest = readFileSync(new URL('../../android/AndroidManifest.xml', import.meta.url), 'utf8');

  it('generates local-only Deployment.java without RAMKA_ORIGIN or PhotoLimits', () => {
    const config = resolveBuildConfig(manifest, {}, new Date(2026, 11, 15, 10, 0, 0));
    expect(config.namespace).toBe('app.smartramka');
    expect(config.app).toBe('app.smartramka');
    expect(config.updater).toBe('');
    expect(config.lan).toBe(false);
    expect(config.version).toBe('2026.12.15');
    expect(config.deploymentJava).toContain('static final String VERSION = "2026.12.15";');
    expect(config.deploymentJava).toContain('static final String UPDATER = "";');
    expect(config.deploymentJava).toContain('static final boolean LAN_CONTROL = false;');
    expect(config.deploymentJava).not.toContain('ORIGIN');
    expect(config.manifestXml).not.toContain('SIGNAL_HEALTH');
    expect(photoLimits).not.toHaveProperty('maxSourcePhotos');
    expect(photoLimits).not.toHaveProperty('maxSlides');
    expect(photoLimits).not.toHaveProperty('maxNativeDisplayJsonChars');
  });

  it('preserves optional Android package identity, updater permission, LAN control and release suffix', () => {
    const config = resolveBuildConfig(
      manifest,
      {
        RAMKA_APPLICATION_ID: 'org.example.frame',
        RAMKA_UPDATER_ID: 'org.example.updater',
        RAMKA_LAN_CONTROL: '1',
        KIOSK_RELEASE: '3',
      },
      new Date(2026, 11, 15, 10, 0, 0),
    );
    expect(config.app).toBe('org.example.frame');
    expect(config.updater).toBe('org.example.updater');
    expect(config.lan).toBe(true);
    expect(config.version).toBe('2026.12.15.3');
    expect(config.manifestXml).toContain('package="org.example.frame"');
    expect(config.manifestXml).toContain('android:name="org.example.updater.permission.SIGNAL_HEALTH"');
    expect(config.deploymentJava).toContain('package org.example.frame;');
    expect(config.deploymentJava).toContain('static final String UPDATER = "org.example.updater";');
    expect(config.deploymentJava).toContain('static final boolean LAN_CONTROL = true;');
  });

  it('rejects invalid build configuration values', () => {
    for (const env of [
      { RAMKA_APPLICATION_ID: 'invalid' },
      { RAMKA_UPDATER_ID: '123.bad' },
      { RAMKA_LAN_CONTROL: 'true' },
      { KIOSK_RELEASE: '0' },
      { KIOSK_RELEASE: '100' },
    ]) {
      expect(() => resolveBuildConfig(manifest, env)).toThrow();
    }
  });

  it('rewrites Java sources including nested packages when package identity changes', () => {
    const root = makeTempDir('ramka-pkg-');
    const src = join(root, 'src');
    const out = join(root, 'out');
    mkdirSync(join(src, 'sub'), { recursive: true });
    writeFileSync(join(src, 'Main.java'), 'package app.smartramka;\nclass Main {}\n');
    writeFileSync(join(src, 'sub', 'Helper.java'), 'package app.smartramka.sub;\nclass Helper {}\n');
    rewriteJavaPackage(src, out, 'app.smartramka', 'org.example.frame');
    expect(readFileSync(join(out, 'Main.java'), 'utf8')).toContain('package org.example.frame;');
    expect(readFileSync(join(out, 'sub', 'Helper.java'), 'utf8')).toContain('package org.example.frame.sub;');
  });

  it('stages Android assets and phone/dist under APK assets/phone/', () => {
    const root = makeTempDir('ramka-assets-');
    const androidAssets = join(root, 'android-assets');
    const phoneDist = join(root, 'phone-dist');
    const out = join(root, 'staged');
    mkdirSync(join(androidAssets, 'fonts'), { recursive: true });
    writeFileSync(join(androidAssets, 'fonts', 'OFL.txt'), 'font license');
    mkdirSync(join(phoneDist, 'assets'), { recursive: true });
    writeFileSync(join(phoneDist, 'index.html'), '<!doctype html><title>Phone</title>');
    writeFileSync(join(phoneDist, 'assets', 'app.js'), 'console.log("ok")');

    stageAssets(androidAssets, phoneDist, out);

    expect(readFileSync(join(out, 'fonts', 'OFL.txt'), 'utf8')).toBe('font license');
    expect(readFileSync(join(out, 'phone', 'index.html'), 'utf8')).toContain('Phone');
    expect(readFileSync(join(out, 'phone', 'assets', 'app.js'), 'utf8')).toContain('ok');
  });

  it('rejects missing phone/dist/index.html during asset staging', () => {
    const root = makeTempDir('ramka-assets-missing-');
    const androidAssets = join(root, 'android-assets');
    const phoneDist = join(root, 'phone-dist');
    mkdirSync(androidAssets, { recursive: true });
    mkdirSync(phoneDist, { recursive: true });
    expect(() => stageAssets(androidAssets, phoneDist, join(root, 'staged'))).toThrow('index.html');
  });

  it('rejects checksum mismatches for pinned zxing jar and never caches corrupted downloads', async () => {
    const androidDir = makeTempDir('ramka-zxing-');
    const fakeFetch = vi.fn(async () => new Response(new Uint8Array([1, 2, 3, 4]), { status: 200 }));
    await expect(
      ensureZxingJar(androidDir, { env: {}, fetchImpl: fakeFetch as unknown as typeof fetch }),
    ).rejects.toThrow(/Checksum mismatch/);
    expect(fakeFetch).toHaveBeenCalledWith(ZXING_URL, expect.any(Object));
    expect(existsSync(join(androidDir, 'build', 'deps', 'zxing-core-3.3.3.jar'))).toBe(false);

    const badOverride = join(androidDir, 'bad.jar');
    writeFileSync(badOverride, new Uint8Array([9, 8, 7]));
    await expect(
      ensureZxingJar(androidDir, { env: { ZXING_JAR: badOverride }, fetchImpl: fakeFetch as unknown as typeof fetch }),
    ).rejects.toThrow(/Checksum mismatch/);
  });

  it('includes ZXing Apache 2.0 notice in APK third-party notices and declares Wi-Fi state permission', () => {
    const notices = readFileSync(new URL('../../android/assets/third-party-notices.txt', import.meta.url), 'utf8');
    expect(notices).toContain(ZXING_COORDINATES);
    expect(notices).toContain('Apache License');
    expect(notices).toContain('Version 2.0, January 2004');
    expect(notices).toContain('Kelvin Zhang');
    expect(manifest).toContain('android.permission.ACCESS_WIFI_STATE');
    expect(manifest).not.toContain('android.intent.action.VIEW');
    expect(ZXING_SHA256).toMatch(/^[a-f0-9]{64}$/);
  });
});
