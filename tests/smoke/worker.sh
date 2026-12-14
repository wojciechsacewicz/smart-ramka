#!/usr/bin/env bash
set -euo pipefail

read -r port inspector_port < <(python3 - <<'PYTHON'
import socket
with socket.socket() as one, socket.socket() as two:
    one.bind(('127.0.0.1', 0)); two.bind(('127.0.0.1', 0))
    print(one.getsockname()[1], two.getsockname()[1])
PYTHON
)
url="http://127.0.0.1:$port"
scratch="$(mktemp -d)"
test_key='abcdefghijklmnopqrstuvwxyz0123456789_-ABCDE'
cookie="__Host-ramka=$test_key"
node --input-type=module - "$scratch/wrangler.json" "$test_key" <<'JS'
import { readFileSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { createHash } from 'node:crypto';
const production=JSON.parse(readFileSync('wrangler.json','utf8'));
if (production.assets.run_worker_first!==true || production.workers_dev!==false || production.preview_urls!==false) throw new Error('Protected routing configuration regressed');
writeFileSync(process.argv[2], JSON.stringify({name:'ramka-smoke',main:resolve('tests/smoke/worker-entry.ts'),compatibility_date:production.compatibility_date,assets:{directory:resolve('dist'),binding:'ASSETS',run_worker_first:true},vars:{DEVICE_KEY_SHA256:createHash('sha256').update(process.argv[3]).digest('hex'),SETTINGS_ENCRYPTION_KEY:Buffer.alloc(32,9).toString('base64url')},d1_databases:[{binding:'RAMKA_DATA',database_name:'ramka-smoke',database_id:'00000000-0000-0000-0000-000000000001',migrations_dir:resolve('migrations')}]}));
JS
CI=true node node_modules/wrangler/bin/wrangler.js d1 migrations apply RAMKA_DATA --local --config "$scratch/wrangler.json" --persist-to "$scratch/state" > "$scratch/migrations.log" 2>&1 || { cat "$scratch/migrations.log"; exit 1; }
if command -v setsid >/dev/null 2>&1; then
  setsid node node_modules/wrangler/bin/wrangler.js dev --config "$scratch/wrangler.json" --local --persist-to "$scratch/state" --ip 127.0.0.1 --port "$port" --inspector-port "$inspector_port" > "$scratch/worker.log" 2>&1 &
  pid=$!
  cleanup() { kill -- "-$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; rm -rf "$scratch"; }
else
  node node_modules/wrangler/bin/wrangler.js dev --config "$scratch/wrangler.json" --local --persist-to "$scratch/state" --ip 127.0.0.1 --port "$port" --inspector-port "$inspector_port" > "$scratch/worker.log" 2>&1 &
  pid=$!
  cleanup() { kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; rm -rf "$scratch"; }
fi
trap cleanup EXIT
ready=0
for _ in $(seq 100); do
  if [[ "$(curl --max-time 2 --silent --output /dev/null --write-out '%{http_code}' "$url/ramka/" || true)" == 401 ]]; then ready=1; break; fi
  if ! kill -0 "$pid" 2>/dev/null; then cat "$scratch/worker.log"; exit 1; fi
  sleep 0.2
done
if [[ "$ready" != 1 ]]; then cat "$scratch/worker.log"; exit 1; fi
check() {
  local want="$1" path="$2" auth="${3:-yes}" method="${4:-GET}" got
  local args=()
  if [[ "$method" == HEAD ]]; then args+=(--head); fi
  if [[ "$auth" == yes ]]; then args+=(--header "Cookie: $cookie"); fi
  got="$(curl --max-time 5 --silent --output /dev/null --write-out '%{http_code}' --request "$method" ${args[@]+"${args[@]}"} "$url$path")"
  if [[ "$got" != "$want" ]]; then echo "$method $path auth=$auth expected $want got $got"; exit 1; fi
}
asset="$(node --input-type=module -e 'import{readFileSync}from"node:fs";const s=readFileSync("dist/ramka/index.html","utf8");console.log(s.match(/src="([^\"]+\/index-[^\"]+\.js)"/)[1])')"
for path in / /ramka /ramka/ /ramka/pair /ramka/version.json /ramka/api/market "$asset" /ramka/assets/missing.js /outside; do
  check 401 "$path" no
  check 401 "$path" no HEAD
  check 401 "$path" no OPTIONS
done
for file in intern.woff2 OFL.txt; do
  curl -fsS "$url/ramka/fonts/$file" | cmp - "public/fonts/$file"
  check 200 "/ramka/fonts/$file" no HEAD
done
check 401 /ramka/fonts/other.woff2 no
check 401 /ramka/fonts/intern.woff2 no POST
check 302 /
check 308 /ramka
for path in /ramka/ /ramka/pair /ramka/version.json "$asset"; do check 200 "$path"; done
check 404 /ramka/assets/not-a-real-file.js
check 404 /outside
check 404 /ramka/api/market yes GET
check 200 /ramka/setup no
check 401 /ramka/api/weather no
check 401 /ramka/api/settings no
check 200 /ramka/api/settings
node tests/smoke/pairing.mjs "$url" "$cookie"

# Exercise real local D1 CAS settings write (winterTheme + note).
settings_url="$url/ramka/api/settings"
write_headers=(-H "Cookie: $cookie" -H "Origin: https://frame.example.com" -H 'Content-Type: application/json')
payload='{"expectedRevision":0,"display":{"sleep":{"enabled":true,"startMinute":1320,"endMinute":420,"timezone":"Europe/Warsaw"},"screensaver":{"enabled":true,"idleMinutes":1,"background":{"kind":"palette","palette":"dark"},"winterTheme":"on","note":{"text":"Pranie do wyjęcia","expiresAt":null}}}}'
status=$(curl -s --output "$scratch/settings-write" --write-out '%{http_code}' -X PATCH "${write_headers[@]}" --data "$payload" "$settings_url")
[[ "$status" == 200 ]] || { echo "Settings write $status"; cat "$scratch/settings-write"; exit 1; }
status=$(curl -s --output /dev/null --write-out '%{http_code}' -X PATCH "${write_headers[@]}" --data "$payload" "$settings_url")
[[ "$status" == 409 ]] || { echo "Stale settings revision should conflict: $status"; exit 1; }
curl -s --fail -H "Cookie: $cookie" "$settings_url" | node -e 'let s="";process.stdin.on("data",x=>s+=x);process.stdin.on("end",()=>{let d=JSON.parse(s);if(d.revision!==1||d.display.screensaver.winterTheme!=="on"||d.display.screensaver.note.text!=="Pranie do wyjęcia")process.exit(1)})'

curl --max-time 5 --silent --fail --header "Cookie: $cookie" --dump-header "$scratch/headers" "$url/ramka/version.json" | node -e 'let raw="";process.stdin.on("data",x=>raw+=x);process.stdin.on("end",()=>{if(typeof JSON.parse(raw).version!=="string")process.exit(1)})'
grep -qi '^cache-control: private, no-store' "$scratch/headers"
grep -qi "^content-security-policy:.*frame-src 'none'" "$scratch/headers"
curl --max-time 5 --silent --fail --dump-header "$scratch/setup-headers" "$url/ramka/setup" >/dev/null
grep -qi "^content-security-policy:.*script-src 'nonce-.*connect-src 'self'" "$scratch/setup-headers"
node tests/smoke/display-sync.mjs "$url" "$cookie"
echo 'Worker authorization, assets, deep links, private caching, D1 migrations, settings revision smoke checks passed'
