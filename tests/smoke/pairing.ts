import assert from 'node:assert/strict';
import { z } from 'zod';
import { pairingCreatedSchema, pairingMetadataSchema } from '../../src/features/cloud/schema.ts';
import jsQR from 'jsqr';

export async function checkPairing(base: string, cookie: string) {
  const origin = 'https://frame.example.com';
  const device = { Cookie: cookie, Origin: origin, 'Content-Type': 'application/json' };
  const url = base + '/ramka/api/settings/pairings';
  const created = await fetch(url, { method: 'POST', headers: device, body: '{}' });
  assert.equal(created.status, 201);
  const { qrRows, setupUrl, id } = pairingCreatedSchema.parse(await created.json());
  const scale = Math.floor(360 / (qrRows.length + 8));
  const side = scale * (qrRows.length + 8);
  const pixels = new Uint8ClampedArray(side * side * 4).fill(255);
  for (let y = 0; y < side; y++) {
    for (let x = 0; x < side; x++) {
      if (qrRows[Math.floor(y / scale) - 4]?.[Math.floor(x / scale) - 4] === '1') {
        const start = (y * side + x) * 4;
        pixels.fill(0, start, start + 3);
      }
    }
  }
  const scan = jsQR(pixels, side, side);
  assert.ok(scan && scan.data === setupUrl);
  const link = new URL(scan.data);
  assert.equal(link.origin + link.pathname, origin + '/ramka/setup');
  const [pair, secret] = link.hash.split('.');
  assert.equal(pair, '#pair=' + id);
  const claim = await fetch(base + '/ramka/api/pair/claim', {
    method: 'POST', headers: { Origin: origin, 'Content-Type': 'application/json' },
    body: JSON.stringify({ id, secret }),
  });
  assert.equal(claim.status, 200);
  const phone = z.object({ comparisonCode: z.string() }).parse(await claim.json());
  const state = pairingMetadataSchema.parse(await (await fetch(url + '/' + id, { headers: device })).json());
  assert.equal(state.status, 'claimed');
  assert.match(phone.comparisonCode, /^\d{6}$/);
  assert.equal(state.comparisonCode, phone.comparisonCode);
  const approval = await fetch(url + '/' + id + '/approve', { method: 'POST', headers: device, body: '{}' });
  const approved = z.object({ status: z.literal('approved') });
  approved.parse(await approval.json());
  const sessionCookie = claim.headers.get('set-cookie');
  assert.ok(sessionCookie);
  const session = await fetch(base + '/ramka/api/pair/session', {
    headers: { Cookie: sessionCookie.split(';')[0] },
  });
  approved.parse(await session.json());
  console.log('QR decode, phone claim, comparison code and approval passed');
}
