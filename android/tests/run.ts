import { execFileSync } from 'node:child_process';
import { existsSync, globSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { delimiter, join, resolve } from 'node:path';
import { ensureZxingJar, resolveBuildConfig, resolveBuildTools, rewriteJavaPackage } from '../build.ts';

const { JSON_JAR, ANDROID_HOME } = process.env;
if (!JSON_JAR || !ANDROID_HOME) throw new Error('Set JSON_JAR and ANDROID_HOME');

const jsonJar = resolve(JSON_JAR);
const sdk = resolve(ANDROID_HOME);
const tools = resolveBuildTools(sdk);
const android = join(sdk, 'platforms/android-34/android.jar');
if (!existsSync(jsonJar)) throw new Error(`Missing JSON_JAR at ${jsonJar}`);
if (!existsSync(android)) throw new Error(`Missing Android platform JAR at ${android}`);

const androidDir = resolve(import.meta.dirname, '..');
process.chdir(androidDir);

const manifest = readFileSync('AndroidManifest.xml', 'utf8');
const config = resolveBuildConfig(manifest);
const zxingJar = await ensureZxingJar(androidDir);

const out = 'build/test-run';
rmSync(out, { recursive: true, force: true });
mkdirSync(join(out, 'gen'), { recursive: true });
mkdirSync(join(out, 'classes'), { recursive: true });
mkdirSync(join(out, 'tests'), { recursive: true });

writeFileSync(join(out, 'gen', 'AndroidManifest.xml'), config.manifestXml);
writeFileSync(join(out, 'gen', 'Deployment.java'), config.deploymentJava);
if (config.app !== config.namespace) {
  rewriteJavaPackage('src', join(out, 'gen', 'src'), config.namespace, config.app);
  rewriteJavaPackage('tests', join(out, 'gen', 'tests'), config.namespace, config.app);
}

const aapt = join(tools, 'aapt2');
execFileSync(aapt, ['compile', '--dir', 'res', '-o', join(out, 'res.zip')], { stdio: 'inherit' });
execFileSync(aapt, [
  'link', '-o', join(out, 'base.apk'), '-I', android,
  '--manifest', join(out, 'gen', 'AndroidManifest.xml'),
  join(out, 'res.zip'), '--java', join(out, 'gen', 'res'),
  '--min-sdk-version', '23', '--target-sdk-version', '23',
  '--version-code', String(config.code), '--version-name', config.version,
], { stdio: 'inherit' });

const sources = [
  ...globSync(config.app === config.namespace ? 'src/**/*.java' : `${out}/gen/src/**/*.java`),
  join(out, 'gen', 'Deployment.java'),
  ...globSync(`${out}/gen/res/**/R.java`),
];
execFileSync('javac', [
  '-nowarn', '-source', '8', '-target', '8',
  '-classpath', [android, zxingJar].join(delimiter),
  '-d', join(out, 'classes'),
  ...sources,
], { stdio: 'inherit' });

const testsRoot = config.app === config.namespace ? 'tests' : join(out, 'gen', 'tests');
const tests = globSync('**/*Test.java', { cwd: testsRoot }).sort();
if (!tests.length) throw new Error('No JVM tests found');

const classpath = [join(out, 'classes'), zxingJar, jsonJar, android].join(delimiter);
execFileSync('javac', ['-cp', classpath, '-d', join(out, 'tests'), ...tests.map(file => join(testsRoot, file))], { stdio: 'inherit' });
for (const test of tests) {
  const className = config.app + '.' + test.replace(/\.java$/, '').replace(/[/\\]/g, '.');
  execFileSync('java', ['-cp', join(out, 'tests') + delimiter + classpath, className], { stdio: 'inherit' });
}
console.log(tests.length, 'JVM suites passed');
