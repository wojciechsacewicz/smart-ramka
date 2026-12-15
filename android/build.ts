import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { cpSync, existsSync, globSync, mkdirSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { delimiter, dirname, join, resolve } from 'node:path';

export const ZXING_COORDINATES = 'com.google.zxing:core:3.3.3';
export const ZXING_URL = 'https://repo1.maven.org/maven2/com/google/zxing/core/3.3.3/core-3.3.3.jar';
export const ZXING_SHA256 = '5820f81e943e4bce0329306621e2d6255d2930b0a6ce934c5c23c0d6d3f20599';

function required(key: string, env: NodeJS.ProcessEnv = process.env): string {
  const value = env[key];
  if (!value) throw new Error('Set ' + key);
  return value;
}

export function sha256Hex(bytes: Uint8Array): string {
  return createHash('sha256').update(bytes).digest('hex');
}

export async function ensureZxingJar(
  androidDir: string,
  options: { env?: NodeJS.ProcessEnv; fetchImpl?: typeof fetch } = {},
): Promise<string> {
  const env = options.env ?? process.env;
  const fetchImpl = options.fetchImpl ?? fetch;

  if (env.ZXING_JAR) {
    const override = resolve(env.ZXING_JAR);
    if (!existsSync(override)) throw new Error(`Missing ZXING_JAR at ${override}`);
    const actual = sha256Hex(readFileSync(override));
    if (actual !== ZXING_SHA256) {
      throw new Error(`Checksum mismatch for ${ZXING_COORDINATES} at ${override}: expected ${ZXING_SHA256}, got ${actual}`);
    }
    return override;
  }

  const target = join(androidDir, 'build', 'deps', 'zxing-core-3.3.3.jar');
  if (existsSync(target)) {
    const actual = sha256Hex(readFileSync(target));
    if (actual === ZXING_SHA256) return target;
    rmSync(target, { force: true });
  }

  const response = await fetchImpl(ZXING_URL, { signal: AbortSignal.timeout(30_000) });
  if (!response.ok) {
    throw new Error(`Failed to download ${ZXING_COORDINATES} (${response.status})`);
  }
  const bytes = new Uint8Array(await response.arrayBuffer());
  const actual = sha256Hex(bytes);
  if (actual !== ZXING_SHA256) {
    throw new Error(`Checksum mismatch for ${ZXING_COORDINATES}: expected ${ZXING_SHA256}, got ${actual}`);
  }
  mkdirSync(dirname(target), { recursive: true });
  const temp = `${target}.${process.pid}.tmp`;
  writeFileSync(temp, bytes);
  renameSync(temp, target);
  return target;
}

export interface BuildConfig {
  namespace: string;
  app: string;
  updater: string;
  lan: boolean;
  version: string;
  code: number;
  manifestXml: string;
  deploymentJava: string;
}

export function resolveBuildConfig(
  manifest: string,
  env: NodeJS.ProcessEnv = process.env,
  now = new Date(),
): BuildConfig {
  const namespace = manifest.match(/\bpackage="([^"]+)"/)?.[1];
  if (!namespace) throw new Error('Missing manifest package');
  const app = env.RAMKA_APPLICATION_ID || namespace;
  const updater = env.RAMKA_UPDATER_ID || '';
  const lan = env.RAMKA_LAN_CONTROL ?? '0';
  const release = env.KIOSK_RELEASE ?? '1';

  for (const name of updater ? [app, updater] : [app]) {
    if (!/^[a-zA-Z]\w*(?:\.[a-zA-Z]\w*)+$/.test(name)) throw new Error('Invalid Android package name');
  }
  if (!/^[01]$/.test(lan)) throw new Error('RAMKA_LAN_CONTROL must be 0 or 1');
  if (!/^[1-9]\d?$/.test(release)) throw new Error('KIOSK_RELEASE must be between 1 and 99');

  const midnight = Date.UTC(now.getFullYear(), now.getMonth(), now.getDate());
  const date = new Date(midnight).toISOString().slice(0, 10).replace(/-/g, '.');
  const version = release === '1' ? date : date + '.' + release;
  const code = (midnight - Date.UTC(2000, 0, 1)) / 86400000 * 100 + Number(release);
  const permission = updater ? `<uses-permission android:name="${updater}.permission.SIGNAL_HEALTH" />` : '';
  const manifestXml = manifest
    .replace(`package="${namespace}"`, `package="${app}"`)
    .replace(/<manifest[^>]*>/, tag => tag + permission);
  const deploymentJava = `package ${app};
final class Deployment {
  static final String VERSION = "${version}";
  static final String UPDATER = "${updater}";
  static final boolean LAN_CONTROL = ${lan === '1'};
}
`;

  return { namespace, app, updater, lan: lan === '1', version, code, manifestXml, deploymentJava };
}

export function resolveBuildTools(sdk: string, env: NodeJS.ProcessEnv = process.env): string {
  return resolve(env.BUILD_TOOLS || join(sdk, 'build-tools/36.1.0'));
}

export function rewriteJavaPackage(sourceDir: string, outDir: string, fromPackage: string, toPackage: string): void {
  for (const file of globSync('**/*.java', { cwd: sourceDir })) {
    const target = join(outDir, file);
    mkdirSync(dirname(target), { recursive: true });
    writeFileSync(target, readFileSync(join(sourceDir, file), 'utf8').split(fromPackage).join(toPackage));
  }
}

export function buildPhoneAssets(repoRoot: string): string {
  const script = join(repoRoot, 'phone', 'build.ts');
  if (!existsSync(script)) {
    throw new Error('Missing phone/build.ts; build phone setup assets first');
  }
  execFileSync(process.execPath, [script], { cwd: repoRoot, stdio: 'inherit' });
  const distDir = join(repoRoot, 'phone', 'dist');
  if (!existsSync(join(distDir, 'index.html'))) {
    throw new Error('phone/build.ts did not produce phone/dist/index.html');
  }
  return distDir;
}

export function stageAssets(assetsDir: string, phoneDistDir: string, outAssetsDir: string): void {
  if (!existsSync(join(phoneDistDir, 'index.html'))) {
    throw new Error(`Missing phone/dist/index.html in ${phoneDistDir}`);
  }
  rmSync(outAssetsDir, { recursive: true, force: true });
  mkdirSync(outAssetsDir, { recursive: true });
  cpSync(assetsDir, outAssetsDir, { recursive: true });
  const phoneTarget = join(outAssetsDir, 'phone');
  rmSync(phoneTarget, { recursive: true, force: true });
  cpSync(phoneDistDir, phoneTarget, { recursive: true });
}

function run(command: string, ...args: string[]) {
  execFileSync(command, args, { stdio: 'inherit' });
}

export async function main(args = process.argv.slice(2)): Promise<void> {
  const compileOnly = args.length === 1 && args[0] === '--compile-only';
  if (args.length > 0 && !compileOnly) {
    throw new Error('Usage: node android/build.ts [--compile-only]');
  }

  const sdk = resolve(required('ANDROID_HOME'));
  const tools = resolveBuildTools(sdk);
  const android = join(sdk, 'platforms/android-34/android.jar');
  let key = '';
  if (!compileOnly) {
    key = resolve(required('SMART_RAMKA_KEYSTORE'));
    required('SMART_RAMKA_KS_PASS');
    if (!existsSync(key)) throw new Error('Existing signing key required');
  }

  const androidDir = import.meta.dirname;
  const repoRoot = resolve(androidDir, '..');
  process.chdir(androidDir);

  const manifest = readFileSync('AndroidManifest.xml', 'utf8');
  const config = resolveBuildConfig(manifest);
  const zxingJar = await ensureZxingJar(androidDir);
  const phoneDist = buildPhoneAssets(repoRoot);

  for (const path of ['gen', 'classes', 'tests', 'assets', 'res.zip', 'base.apk', 'classes.dex', 'aligned.apk']) {
    rmSync(join('build', path), { recursive: true, force: true });
  }
  mkdirSync('build/gen', { recursive: true });
  mkdirSync('build/classes');
  stageAssets('assets', phoneDist, 'build/assets');

  writeFileSync('build/gen/application-id', config.app);
  writeFileSync('build/gen/version-name', config.version);
  writeFileSync('build/gen/AndroidManifest.xml', config.manifestXml);
  writeFileSync('build/gen/Deployment.java', config.deploymentJava);
  if (config.app !== config.namespace) {
    rewriteJavaPackage('src', 'build/gen/src', config.namespace, config.app);
    rewriteJavaPackage('tests', 'build/gen/tests', config.namespace, config.app);
  }

  const aapt = join(tools, 'aapt2');
  run(aapt, 'compile', '--dir', 'res', '-o', 'build/res.zip');
  run(aapt, 'link', '-o', 'build/base.apk', '-I', android, '--manifest', 'build/gen/AndroidManifest.xml',
    '-A', 'build/assets', 'build/res.zip', '--java', 'build/gen/res', '--min-sdk-version', '23',
    '--target-sdk-version', '23', '--version-code', String(config.code), '--version-name', config.version);

  const sources = [
    ...globSync(config.app === config.namespace ? 'src/**/*.java' : 'build/gen/src/**/*.java'),
    'build/gen/Deployment.java',
    ...globSync('build/gen/res/**/R.java'),
  ];
  const javacClasspath = [android, zxingJar].join(delimiter);
  run('javac', '-nowarn', '-source', '8', '-target', '8', '-classpath', javacClasspath, '-d', 'build/classes', ...sources);
  run(join(tools, 'd8'), '--min-api', '23', '--lib', android, '--output', 'build',
    ...globSync('build/classes/**/*.class'), zxingJar);

  if (compileOnly) {
    console.log('Compiled build/classes.dex', config.version);
    return;
  }

  run('jar', 'ufM', 'build/base.apk', '-C', 'build', 'classes.dex');
  run(join(tools, 'zipalign'), '-f', '4', 'build/base.apk', 'build/aligned.apk');
  const signer = join(tools, 'apksigner');
  const apk = 'build/smart-ramka.apk';
  run(signer, 'sign', '--ks', key, '--ks-pass', 'env:SMART_RAMKA_KS_PASS', '--key-pass', 'env:SMART_RAMKA_KS_PASS',
    '--out', apk, 'build/aligned.apk');
  run(signer, 'verify', '--min-sdk-version', '23', apk);
  console.log('Built', apk, config.version);
}

if (process.argv[1] && resolve(process.argv[1]) === import.meta.filename) {
  await main();
}
