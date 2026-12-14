import assert from 'node:assert/strict';

const [, , url, cookie] = process.argv;
const endpoint = url + '/ramka/api/settings';
const headers = { Cookie: cookie };
const initial = await fetch(endpoint + '?view=display', { headers });
assert.equal(initial.status, 200);
const { revision, display } = await initial.json();
assert.equal(revision, 1);
assert.equal(display.screensaver.note.text, 'Pranie do wyjęcia');

const samples = process.env.BENCH_SYNC ? 40 : 1;
const results = [[], []];
for (let i = 0; i < samples; i++) {
  for (const variant of [i % 2, 1 - i % 2]) {
    const start = performance.now();
    const response = await fetch(variant ? endpoint + '?view=display&since=' + revision : endpoint, { headers });
    const body = await response.arrayBuffer();
    const elapsed = performance.now() - start;
    assert.equal(response.status, variant ? 204 : 200);
    assert.match(response.headers.get('cache-control'), /private, no-store/);
    if (variant) assert.equal(body.byteLength, 0);
    results[variant].push({ ms: elapsed, bytes: body.byteLength });
  }
}
if (samples > 1) {
  for (const values of results) {
    const sorted = values.slice(4).sort((a, b) => a.ms - b.ms);
    console.log('Settings median (local HTTP, response body)', sorted[sorted.length / 2]);
  }
}
