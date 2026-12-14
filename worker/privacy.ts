import { fontFace } from './font';
export function privacyPage(head = false, english = false): Response {
  const nonce = crypto.randomUUID();
  const html = `<!doctype html>
<html lang="${english ? 'en' : 'pl'}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>${english ? 'Privacy' : 'Prywatność'} | Smart Ramka</title>
<style nonce="${nonce}">${fontFace}:root{color-scheme:light dark;font-family:Intern,system-ui,sans-serif;background:#f5f3ed;color:#242722}body{max-width:42rem;margin:0 auto;padding:48px 24px 64px;line-height:1.65}h1{font-size:2.2rem;line-height:1.15;letter-spacing:-.04em;margin:0 0 32px}h2{font-size:1.15rem;margin:32px 0 8px}p{margin:0 0 16px}a{color:inherit;text-underline-offset:4px}footer{margin-top:40px;color:#595e55;font-size:.9rem}@media(prefers-color-scheme:dark){:root{background:#171b19;color:#edf0e9}footer{color:#b0b8ad}}</style></head>
<body>${english ? `<main><h1>Smart Ramka privacy</h1>
<p>Smart Ramka displays photos, weather and notes. Settings require an authorised frame or a paired phone.</p>
<h2>Photos and notes</h2>
<p>Settings, household names, notes and photos are stored on Cloudflare. Photos are encrypted before storage and cached locally on the frame. If LAN control is enabled, anyone on the home network may see the screen through the local control interface.</p>
<h2>Weather</h2>
<p>City searches and the coordinates of the selected location are sent to Open-Meteo.</p>
</main><footer>Last updated 14 December 2026</footer>` : `<main><h1>Prywatność Smart Ramki</h1>
<p>Smart Ramka wyświetla zdjęcia, pogodę i karteczki. Dostęp do ustawień wymaga autoryzacji ramki lub sparowania telefonu.</p>
<h2>Zdjęcia i karteczki</h2>
<p>Ramka korzysta z Cloudflare do przechowywania ustawień, imion domowników, karteczek i zdjęć. Pliki zdjęć są szyfrowane przed zapisem w bazie. Ramka przechowuje także lokalne kopie zdjęć. Po włączeniu sterowania przez sieć lokalną osoby z dostępem do sieci domowej mogą zobaczyć zawartość ekranu przez lokalny interfejs sterowania.</p>
<h2>Pogoda</h2>
<p>Podczas wyszukiwania miejscowości serwer przekazuje zapytanie do Open-Meteo. Do pobrania prognozy używa współrzędnych wybranej lokalizacji.</p>
</main><footer>Ostatnia aktualizacja 14 grudnia 2026</footer>`}</body></html>`;
  return new Response(head ? null : html, {
    headers: {
      'Content-Type': 'text/html; charset=utf-8',
      'Content-Security-Policy': `default-src 'none'; style-src 'nonce-${nonce}'; font-src 'self'; form-action 'none'`,
    },
  });
}
