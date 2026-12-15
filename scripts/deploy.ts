import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { z } from 'zod';

process.chdir(import.meta.dirname + '/..');
const args = process.argv.slice(2);
if (args.length > 1 || (args.length === 1 && args[0] !== '--dry-run')) {
  console.error('Usage: pnpm run deploy [--dry-run]');
  process.exit(2);
}

const config = 'wrangler.local.json';
if (!existsSync(config)) throw new Error('Set up wrangler.local.json first. See docs/deployment.md.');
const target = z.object({
  name: z.string().min(1),
  account_id: z.string().regex(/^[a-f0-9]{32}$/i),
  routes: z.array(z.object({ pattern: z.string().min(1) })).nonempty(),
  vars: z.object({ CANONICAL_ORIGIN: z.string() }),
  d1_databases: z.array(z.object({ binding: z.string(), database_name: z.string().min(1), database_id: z.string().min(1) })),
}).parse(JSON.parse(readFileSync(config, 'utf8')));
const database = target.d1_databases.find(db => db.binding === 'RAMKA_DATA');
const host = target.routes[0].pattern;
if (!database || database.database_id === '00000000-0000-0000-0000-000000000000' ||
    host === 'frame.example.com' || target.vars.CANONICAL_ORIGIN !== 'https://' + host) {
  throw new Error('Check D1 and matching HTTPS origin in wrangler.local.json');
}
console.log('Target:', target.name, host, database.database_name);
execFileSync('pnpm', ['check'], { stdio: 'inherit' });
execFileSync('pnpm', ['test:worker'], { stdio: 'inherit' });
process.env.CLOUDFLARE_ACCOUNT_ID = target.account_id;
if (!args.length) {
  execFileSync('pnpm', ['exec', 'wrangler', 'deployments', 'list', '--config', config, '--json'], { stdio: ['ignore', 'ignore', 'inherit'] });
  execFileSync('pnpm', ['exec', 'wrangler', 'd1', 'migrations', 'apply', 'RAMKA_DATA', '--remote', '--config', config], { stdio: 'inherit' });
}
execFileSync('pnpm', ['exec', 'wrangler', 'deploy', '--config', config, '--keep-vars', ...args], { stdio: 'inherit' });
