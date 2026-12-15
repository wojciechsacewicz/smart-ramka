import { readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { isIPv4 } from 'node:net';

const host = process.env.HOST_IP;
if (!host || !isIPv4(host) || !/^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/.test(host)) {
  throw new Error('Set HOST_IP to a private LAN IPv4 address');
}
const apk = readFileSync(new URL('./build/smart-ramka.apk', import.meta.url));
createServer((req, res) => {
  if (req.url !== '/smart-ramka.apk' || req.method !== 'GET') {
    res.writeHead(404).end();
    return;
  }
  res.writeHead(200, {
    'Content-Type': 'application/vnd.android.package-archive',
    'Content-Length': apk.length,
    'Cache-Control': 'no-store',
  }).end(apk);
}).listen(8766, host, () => console.log('Serving smart-ramka.apk on', host, 'until Ctrl+C'));
