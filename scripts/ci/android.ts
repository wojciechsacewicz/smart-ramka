import { execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { existsSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { resolveBuildTools } from '../../android/build.ts';

const sdk = process.env.ANDROID_HOME;
if (!sdk) throw new Error('Set ANDROID_HOME');
const tools = resolveBuildTools(sdk);
const androidDir = resolve(import.meta.dirname, '../../android');
const apk = join(androidDir, 'build/smart-ramka.apk');
const outputs = [apk, apk + '.idsig'];
if (outputs.some(path => existsSync(path))) throw new Error('Refusing to overwrite an existing APK or signature');

const temp = mkdtempSync(join(tmpdir(), 'ramka-ci-'));
try {
  const key = join(temp, 'test.p12');
  const env = {
    ...process.env,
    SMART_RAMKA_KEYSTORE: key,
    SMART_RAMKA_KS_PASS: randomBytes(24).toString('hex'),
  };
  execFileSync('keytool', [
    '-genkeypair', '-noprompt', '-keystore', key, '-storetype', 'PKCS12',
    '-alias', 'test', '-keyalg', 'RSA', '-keysize', '2048', '-validity', '1',
    '-dname', 'CN=Smart Ramka CI', '-storepass:env', 'SMART_RAMKA_KS_PASS',
  ], { env, stdio: 'inherit' });
  execFileSync(process.execPath, [join(androidDir, 'build.ts')], { env, stdio: 'inherit' });
  execFileSync(join(tools, 'apksigner'), ['verify', '--verbose', apk], { stdio: 'inherit' });
  const entries = new Set(execFileSync('jar', ['tf', apk], { encoding: 'utf8' }).split(/\r?\n/));
  for (const entry of [
    'AndroidManifest.xml', 'classes.dex', 'resources.arsc', 'assets/phone/index.html',
    'assets/phone/fonts/intern.woff2', 'assets/third-party-notices.txt',
  ]) {
    if (!entries.has(entry)) throw new Error(`Missing APK entry: ${entry}`);
  }
} finally {
  rmSync(temp, { recursive: true, force: true });
  for (const path of outputs) rmSync(path, { force: true });
}
