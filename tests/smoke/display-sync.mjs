import assert from 'node:assert/strict';

const [, , url, cookie] = process.argv;
const endpoint = url + '/ramka/api/settings';
const headers = { Cookie: cookie };
const initial = await fetch(endpoint + '?view=display', { headers });
assert.equal(initial.status, 200);
const { revision, display } = await initial.json();
assert.equal(revision, 1);
assert.equal(display.screensaver.note.text, 'Pranie do wyjęcia');

for (const [path, status] of [['', 200], ['?view=display&locale=1&since=' + revision, 204]]) {
  const response = await fetch(endpoint + path, { headers });
  assert.equal(response.status, status);
  assert.match(response.headers.get('cache-control'), /private, no-store/);
  if (status === 204) assert.equal(await response.text(), '');
  else assert.equal((await response.json()).revision, revision);
}
