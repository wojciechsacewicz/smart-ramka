import { execFileSync } from 'node:child_process';
import { globSync, mkdirSync, readFileSync } from 'node:fs';
import { basename, delimiter, join, resolve } from 'node:path';

const { JSON_JAR, ANDROID_HOME } = process.env;
if (!JSON_JAR || !ANDROID_HOME) throw new Error('Set JSON_JAR and ANDROID_HOME');
const classpath = ['build/classes', resolve(JSON_JAR), resolve(ANDROID_HOME, 'platforms/android-34/android.jar')].join(delimiter);
process.chdir(join(import.meta.dirname, '..'));
const app = readFileSync('build/gen/application-id', 'utf8');
const tests = globSync('build/gen/tests/*Test.java');
if (!tests.length) tests.push(...globSync('tests/*Test.java'));
if (!tests.length) throw new Error('No JVM tests found');
mkdirSync('build/tests', { recursive: true });
execFileSync('javac', ['-cp', classpath, '-d', 'build/tests', ...tests], { stdio: 'inherit' });
for (const test of tests) {
  execFileSync('java', ['-cp', 'build/tests' + delimiter + classpath, app + '.' + basename(test, '.java')], { stdio: 'inherit' });
}
console.log(tests.length, 'JVM suites passed');
