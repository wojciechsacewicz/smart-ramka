import { execFileSync } from 'node:child_process';
import { existsSync, globSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import limits from '../../config/photo-limits.json' with { type: 'json' };

function required(key: string) {
  const value = process.env[key];
  if (!value) throw new Error('Set ' + key);
  return value;
}

const sdk = resolve(required('ANDROID_HOME'));
const tools = resolve(process.env.BUILD_TOOLS || join(sdk, 'build-tools/36.1.0'));
const android = join(sdk, 'platforms/android-34/android.jar');
const key = resolve(required('SMART_RAMKA_KEYSTORE'));
required('SMART_RAMKA_KS_PASS');
if (!existsSync(key)) throw new Error('Existing signing key required');

process.chdir(import.meta.dirname);
const manifest = readFileSync('AndroidManifest.xml', 'utf8');
const namespace = manifest.match(/\bpackage="([^"]+)"/)?.[1];
if (!namespace) throw new Error('Missing manifest package');
const {
  RAMKA_APPLICATION_ID: app = namespace, RAMKA_UPDATER_ID: updater = '',
  RAMKA_LAN_CONTROL: lan = '0', KIOSK_RELEASE: release = '1',
} = process.env;
const origin = required('RAMKA_ORIGIN');
for (const name of updater ? [app, updater] : [app]) {
  if (!/^[a-zA-Z]\w*(?:\.[a-zA-Z]\w*)+$/.test(name)) throw new Error('Invalid Android package name');
}
if (!/^https:\/\/[a-z0-9-]+(?:\.[a-z0-9-]+)+$/.test(origin)) throw new Error('Expected an HTTPS origin without a path');
if (!/^[01]$/.test(lan)) throw new Error('RAMKA_LAN_CONTROL must be 0 or 1');
if (!/^[1-9]\d?$/.test(release)) throw new Error('KIOSK_RELEASE must be between 1 and 99');

const now = new Date();
const midnight = Date.UTC(now.getFullYear(), now.getMonth(), now.getDate());
const date = new Date(midnight).toISOString().slice(0, 10).replace(/-/g, '.');
const version = release === '1' ? date : date + '.' + release;
const code = (midnight - Date.UTC(2000, 0, 1)) / 86400000 * 100 + Number(release);
const permission = updater ? `<uses-permission android:name="${updater}.permission.SIGNAL_HEALTH" />` : '';

for (const path of ['gen', 'classes', 'tests', 'res.zip', 'base.apk', 'classes.dex', 'aligned.apk']) {
  rmSync(join('build', path), { recursive: true, force: true });
}
mkdirSync('build/gen', { recursive: true });
mkdirSync('build/classes');
writeFileSync('build/gen/application-id', app);
writeFileSync('build/gen/version-name', version);
writeFileSync('build/gen/AndroidManifest.xml', manifest
  .replace(`package="${namespace}"`, `package="${app}"`)
  .replace(/<manifest[^>]*>/, tag => tag + permission));
writeFileSync('build/gen/PhotoLimits.java', `package ${app};
final class PhotoLimits {
  static final int MAX_SLIDES = ${limits.maxSlides};
  static final int MAX_NATIVE_DISPLAY_JSON_CHARS = ${limits.maxNativeDisplayJsonChars};
}
`);
writeFileSync('build/gen/Deployment.java', `package ${app};
final class Deployment {
  static final String VERSION = "${version}";
  static final String ORIGIN = "${origin}";
  static final String UPDATER = "${updater}";
  static final boolean LAN_CONTROL = ${lan === '1'};
}
`);
if (app !== namespace) {
  for (const dir of ['src', 'tests']) {
    mkdirSync('build/gen/' + dir);
    for (const file of globSync(dir + '/*.java')) {
      writeFileSync('build/gen/' + file, readFileSync(file, 'utf8').split(namespace).join(app));
    }
  }
}

function run(command: string, ...args: string[]) {
  execFileSync(command, args, { stdio: 'inherit' });
}

const aapt = join(tools, 'aapt2');
run(aapt, 'compile', '--dir', 'res', '-o', 'build/res.zip');
run(aapt, 'link', '-o', 'build/base.apk', '-I', android, '--manifest', 'build/gen/AndroidManifest.xml',
  '-A', 'assets', 'build/res.zip', '--java', 'build/gen/res', '--min-sdk-version', '23',
  '--target-sdk-version', '23', '--version-code', String(code), '--version-name', version);
run('javac', '-nowarn', '-source', '8', '-target', '8', '-classpath', android, '-d', 'build/classes',
  ...globSync([app === namespace ? 'src/*.java' : 'build/gen/src/*.java', 'build/gen/*.java', 'build/gen/res/**/R.java']));
run(join(tools, 'd8'), '--min-api', '23', '--lib', android, '--output', 'build', ...globSync('build/classes/**/*.class'));
run('jar', 'ufM', 'build/base.apk', '-C', 'build', 'classes.dex');
run(join(tools, 'zipalign'), '-f', '4', 'build/base.apk', 'build/aligned.apk');
const signer = join(tools, 'apksigner');
const apk = 'build/smart-ramka.apk';
run(signer, 'sign', '--ks', key, '--ks-pass', 'env:SMART_RAMKA_KS_PASS', '--key-pass', 'env:SMART_RAMKA_KS_PASS',
  '--out', apk, 'build/aligned.apk');
run(signer, 'verify', '--min-sdk-version', '23', apk);
console.log('Built', apk, version);
