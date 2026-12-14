#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
config=wrangler.local.json
if [[ $# -gt 1 || ( $# -eq 1 && $1 != --dry-run ) ]]; then
  echo "Usage: pnpm run deploy [--dry-run]" >&2
  exit 2
fi
if [[ ! -f "$config" ]]; then
  echo "Set up wrangler.local.json first. See docs/deployment.md." >&2
  exit 1
fi
account=$(node --input-type=module - "$config" <<'JS'
import { readFileSync } from 'node:fs';
const config = JSON.parse(readFileSync(process.argv[2], 'utf8'));
const database = config.d1_databases?.find(db => db.binding === 'RAMKA_DATA');
const host = config.routes?.[0]?.pattern;
if (!config.name || !/^[a-f0-9]{32}$/i.test(config.account_id) ||
    !database?.database_name || !database.database_id || database.database_id === '00000000-0000-0000-0000-000000000000' ||
    !host || host === 'frame.example.com' || config.vars?.CANONICAL_ORIGIN !== 'https://' + host) {
  throw new Error('Check the account, Worker, D1 and matching HTTPS origin in wrangler.local.json');
}
console.error('Target:', config.name, host, database.database_name);
console.log(config.account_id);
JS
)
pnpm check
pnpm test:worker
export CLOUDFLARE_ACCOUNT_ID="$account"
if [[ ${1:-} != --dry-run ]]; then
  pnpm exec wrangler deployments list --config "$config" --json >/dev/null
  pnpm exec wrangler d1 migrations apply RAMKA_DATA --remote --config "$config"
fi
pnpm exec wrangler deploy --config "$config" --keep-vars "$@"
