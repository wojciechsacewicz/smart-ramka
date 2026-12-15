#!/usr/bin/env node
import { chmodSync, mkdtempSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { compareBackupArchives, verifyBackupArchive, writeBackupArchive, type AssetReader } from './migration/backup.ts';
import { extractFromD1Export } from './migration/d1-source.ts';
import { extractFromWorkerHttp, type ExtractionResult } from './migration/http-source.ts';
import { pairWithWorker, readConfidentialStdin } from './migration/pairing.ts';
import { MIGRATION_LIMITS, MigrationError } from './migration/schema.ts';
import { assertDiskSpace } from './migration/zip.ts';

const FORBIDDEN_RAW_SECRET_FLAGS = new Set([
  '--session-cookie',
  '--cookie',
  '--token',
  '--device-key',
  '--encryption-key',
  '--secret',
  '--pair-url',
  '--pair-link',
  '--qr-url',
  '--setup-url',
  '--qr',
]);

const HELP_TEXT = `Smart Ramka - one-time migration tool (legacy Worker / D1 -> offline backup ZIP)

Usage:
  node scripts/migrate.ts export --mode http --auth pair --out <backup.zip> [options]
  node scripts/migrate.ts export --mode http --auth session --origin <https://host> --out <backup.zip> [options]
  node scripts/migrate.ts export --mode d1 --input <dump.sql|db.sqlite> --out <backup.zip> [options]
  node scripts/migrate.ts verify <backup.zip> [--json]
  node scripts/migrate.ts compare <original.zip> <reexported.zip> [--allow-revision-bump] [--json]

Export options (--mode http):
  --auth <pair|session>            pair: one-time QR pairing handshake with frame approval (default when no session cookie is set)
                                   session: non-interactive GET-only export using an existing __Host-ramka-settings cookie
  --origin <https://host>          Legacy Worker origin (HTTPS only; optional with --auth pair to pin expected origin)
  --pair-url-file <path|->         Read Worker QR setup URL from a 0600 file or stdin "-" (default with --auth pair: hidden stdin)
  --session-cookie-file <path|->   Read __Host-ramka-settings token from a 0600 file or stdin "-" (or RAMKA_SESSION_COOKIE env)
  --concurrency <1..8>             Parallel GET downloads (default: 4)
  --allow-insecure-localhost       Allow http://127.0.0.1 / localhost (offline local tests only)

Export options (--mode d1):
  --input <path>                   SQL dump from "wrangler d1 export" or local .sqlite file (read-only)
  --encryption-key-file <path|->   Read SETTINGS_ENCRYPTION_KEY from a 0600 file or stdin "-" (or RAMKA_ENCRYPTION_KEY env)

Common options:
  --out <backup.zip>               Target backup ZIP path (written atomically with 0600 permissions)
  --force                          Atomically overwrite an existing output file
  --json                           Emit machine-readable JSON on stdout

Security:
  Secrets and QR pairing URLs are never accepted as CLI arguments or written to logs.
  Data export is strictly GET-only; only explicit --auth pair sends POST /ramka/api/pair/claim and POST /ramka/api/pair/done.
`;

function loadSecretFromFileOrEnv(options: {
  envName?: string;
  filePath?: string;
  required: boolean;
  label: string;
  warnings: string[];
}): string | undefined {
  if (options.filePath !== undefined) {
    if (options.filePath === '-') {
      const value = readFileSync(0, 'utf8').trim();
      if (!value && options.required) {
        throw new MigrationError('secret_missing', `Missing ${options.label} on stdin.`);
      }
      return value || undefined;
    }
    const resolved = resolve(options.filePath);
    const stat = statSync(resolved);
    if (!stat.isFile()) {
      throw new MigrationError('invalid_secret_file', `Secret path is not a regular file: ${resolved}`);
    }
    if ((stat.mode & 0o077) !== 0) {
      const octal = `0${(stat.mode & 0o777).toString(8).padStart(3, '0')}`;
      options.warnings.push(`Secret file ${resolved} has permissions ${octal}; recommend chmod 600.`);
    }
    const value = readFileSync(resolved, 'utf8').trim();
    if (!value && options.required) {
      throw new MigrationError('secret_missing', `Secret file ${resolved} is empty.`);
    }
    return value || undefined;
  }
  if (options.envName) {
    const fromEnv = process.env[options.envName];
    if (fromEnv && fromEnv.trim().length > 0) {
      return fromEnv;
    }
  }
  if (options.required) {
    const hint = options.envName
      ? `${options.envName} environment variable or matching --*-file option`
      : 'matching --*-file option or stdin';
    throw new MigrationError('secret_missing', `Missing ${options.label}: provide ${hint}.`);
  }
  return undefined;
}

function parseCliArgs(argv: string[]): {
  command: string;
  positionals: string[];
  flags: Map<string, string | boolean>;
} {
  if (argv.length === 0 || argv.includes('--help') || argv.includes('-h')) {
    return { command: 'help', positionals: [], flags: new Map() };
  }
  const [command, ...rest] = argv;
  const positionals: string[] = [];
  const flags = new Map<string, string | boolean>();

  const booleanFlags = new Set([
    '--force',
    '--json',
    '--allow-insecure-localhost',
    '--allow-revision-bump',
  ]);
  const valueFlags = new Set([
    '--mode',
    '--origin',
    '--auth',
    '--out',
    '--input',
    '--pair-url-file',
    '--session-cookie-file',
    '--encryption-key-file',
    '--concurrency',
  ]);

  for (let index = 0; index < rest.length; index++) {
    const arg = rest[index];
    const flagName = arg.includes('=') ? arg.slice(0, arg.indexOf('=')) : arg;
    if (FORBIDDEN_RAW_SECRET_FLAGS.has(flagName)) {
      throw new MigrationError(
        'forbidden_secret_flag',
        `Flag ${flagName} is forbidden so secrets and pairing URLs do not leak into shell history or process lists. Pass secrets via hidden stdin, an environment variable, or a 0600 file (--*-file <path|->).`,
      );
    }
    if (flagName === '--allow-missing-editor') {
      throw new MigrationError(
        'incomplete_migration_unsupported',
        'Incomplete migrations without slideshowEditor are not supported. Use --auth pair, --auth session, or --mode d1 for a complete export.',
      );
    }
    if (booleanFlags.has(arg)) {
      flags.set(arg, true);
      continue;
    }
    if (valueFlags.has(flagName)) {
      if (arg.includes('=')) {
        flags.set(flagName, arg.slice(arg.indexOf('=') + 1));
      } else {
        const next = rest[++index];
        if (next === undefined || next.startsWith('--')) {
          throw new MigrationError('invalid_args', `Flag ${flagName} requires a value.`);
        }
        flags.set(flagName, next);
      }
      continue;
    }
    if (arg.startsWith('-')) {
      throw new MigrationError('invalid_args', `Unknown flag: ${arg}`);
    }
    positionals.push(arg);
  }

  return { command, positionals, flags };
}

function stringFlag(flags: Map<string, string | boolean>, name: string): string | undefined {
  const value = flags.get(name);
  return typeof value === 'string' ? value : undefined;
}

function boolFlag(flags: Map<string, string | boolean>, name: string): boolean {
  return flags.get(name) === true;
}

function createSpoolAssetStore(): {
  onAsset(id: string, bytes: Uint8Array): void;
  reader(): AssetReader;
  cleanup(): void;
} {
  const dir = mkdtempSync(join(tmpdir(), 'ramka-export-assets-'));
  chmodSync(dir, 0o700);
  const storedIds = new Set<string>();
  let totalBytes = 0;

  return {
    onAsset(id: string, bytes: Uint8Array): void {
      assertDiskSpace(dir, bytes.byteLength, MIGRATION_LIMITS.diskReserveBytes);
      writeFileSync(join(dir, `${id}.jpg`), bytes, { mode: 0o600 });
      storedIds.add(id);
      totalBytes += bytes.byteLength;
    },
    reader(): AssetReader {
      return {
        has: (id) => storedIds.has(id),
        keys: () => storedIds.values(),
        read: (id) => new Uint8Array(readFileSync(join(dir, `${id}.jpg`))),
        totalBytes,
      };
    },
    cleanup(): void {
      rmSync(dir, { recursive: true, force: true });
    },
  };
}

function resolveHttpAuthMode(flags: Map<string, string | boolean>): 'pair' | 'session' {
  const authRaw = stringFlag(flags, '--auth');
  const hasPairFile = stringFlag(flags, '--pair-url-file') !== undefined;
  const hasSessionFile = stringFlag(flags, '--session-cookie-file') !== undefined;
  const hasSessionEnv = Boolean(process.env.RAMKA_SESSION_COOKIE?.trim());

  if (hasPairFile && hasSessionFile) {
    throw new MigrationError('invalid_args', 'Specify either --pair-url-file or --session-cookie-file, not both.');
  }
  if (authRaw === 'device') {
    throw new MigrationError(
      'incomplete_migration_unsupported',
      'Device-key auth cannot read slideshowEditor or original source photos from the Worker. Use --auth pair, --auth session, or --mode d1.',
    );
  }
  if (authRaw !== undefined && authRaw !== 'pair' && authRaw !== 'session') {
    throw new MigrationError('invalid_args', '--auth must be "pair" or "session".');
  }
  if (authRaw === 'pair' && hasSessionFile) {
    throw new MigrationError('invalid_args', '--session-cookie-file cannot be combined with --auth pair.');
  }
  if (authRaw === 'session' && hasPairFile) {
    throw new MigrationError('invalid_args', '--pair-url-file cannot be combined with --auth session.');
  }
  if (authRaw) return authRaw;
  if (hasPairFile) return 'pair';
  if (hasSessionFile || hasSessionEnv) return 'session';
  return 'pair';
}

async function runExport(flags: Map<string, string | boolean>): Promise<number> {
  const mode = stringFlag(flags, '--mode');
  const outPath = stringFlag(flags, '--out');
  const force = boolFlag(flags, '--force');
  const asJson = boolFlag(flags, '--json');

  if (!mode || (mode !== 'http' && mode !== 'd1')) {
    throw new MigrationError('invalid_args', 'export requires --mode http or --mode d1.');
  }
  if (!outPath) {
    throw new MigrationError('invalid_args', 'export requires --out <backup.zip>.');
  }

  const secretWarnings: string[] = [];
  const spool = createSpoolAssetStore();
  let extracted: ExtractionResult;

  try {
    if (mode === 'http') {
      const authMode = resolveHttpAuthMode(flags);
      const originFlag = stringFlag(flags, '--origin');
      const allowInsecureLocalhost = boolFlag(flags, '--allow-insecure-localhost');
      const concurrencyRaw = stringFlag(flags, '--concurrency');
      const concurrency = concurrencyRaw ? Number(concurrencyRaw) : 4;
      if (!Number.isInteger(concurrency) || concurrency < 1 || concurrency > 8) {
        throw new MigrationError('invalid_args', '--concurrency must be an integer between 1 and 8.');
      }

      if (authMode === 'pair') {
        const pairUrlFile = stringFlag(flags, '--pair-url-file');
        const pairUrl = pairUrlFile !== undefined
          ? loadSecretFromFileOrEnv({
              filePath: pairUrlFile,
              required: true,
              label: 'Worker QR setup URL',
              warnings: secretWarnings,
            })!
          : await readConfidentialStdin('Paste Worker QR setup URL (input hidden): ');

        const abortController = new AbortController();
        const onSigint = () => abortController.abort();
        process.once('SIGINT', onSigint);

        let paired;
        try {
          paired = await pairWithWorker({
            pairUrl,
            expectedOrigin: originFlag,
            allowInsecureLocalhost,
            signal: abortController.signal,
            onComparisonCode(code) {
              process.stderr.write(`Pairing code: ${code}\n`);
              process.stderr.write('Confirm this 6-digit code matches the old frame, then tap Approve on the frame...\n');
            },
          });
        } finally {
          process.off('SIGINT', onSigint);
        }

        try {
          process.stderr.write('Pairing approved. Starting read-only GET export...\n');
          extracted = await extractFromWorkerHttp({
            origin: paired.origin,
            secret: paired.sessionToken,
            sourceLabel: 'http-pair',
            allowInsecureLocalhost,
            concurrency,
            onAsset: spool.onAsset,
          });
        } finally {
          const closed = await paired.close();
          if (closed.warning) {
            secretWarnings.push(closed.warning);
          }
        }
      } else {
        if (!originFlag) {
          throw new MigrationError('invalid_args', 'export --mode http --auth session requires --origin <https://...>.');
        }
        const secret = loadSecretFromFileOrEnv({
          envName: 'RAMKA_SESSION_COOKIE',
          filePath: stringFlag(flags, '--session-cookie-file'),
          required: true,
          label: 'RAMKA_SESSION_COOKIE',
          warnings: secretWarnings,
        })!;

        extracted = await extractFromWorkerHttp({
          origin: originFlag,
          secret,
          sourceLabel: 'http-session',
          allowInsecureLocalhost,
          concurrency,
          onAsset: spool.onAsset,
        });
      }
    } else {
      const inputPath = stringFlag(flags, '--input');
      if (!inputPath) {
        throw new MigrationError('invalid_args', 'export --mode d1 requires --input <dump.sql|db.sqlite>.');
      }
      const encryptionKey = loadSecretFromFileOrEnv({
        envName: 'RAMKA_ENCRYPTION_KEY',
        filePath: stringFlag(flags, '--encryption-key-file'),
        required: false,
        label: 'RAMKA_ENCRYPTION_KEY',
        warnings: secretWarnings,
      });
      extracted = await extractFromD1Export({
        inputPath,
        encryptionKey,
        onAsset: spool.onAsset,
      });
    }

    const written = writeBackupArchive(outPath, extracted.settings, spool.reader(), { force });
    const warnings = [...secretWarnings, ...extracted.warnings, ...written.report.warnings];
    const output = {
      ok: true,
      outPath: resolve(outPath),
      stats: extracted.stats,
      verification: written.report,
      warnings,
    };

    if (asJson) {
      console.log(JSON.stringify(output, null, 2));
    } else {
      console.log(`Backup written and verified: ${output.outPath}`);
      console.log(
        `Source: ${extracted.stats.source} | Revision: ${extracted.stats.revision} | Assets: ${extracted.stats.assetCount} (playback=${extracted.stats.playbackAssetCount}, sources=${extracted.stats.editorSourceCount}, slides=${extracted.stats.editorSlideCount})`,
      );
      console.log(
        `Location: ${written.report.locationLabel} | Note: ${written.report.hasNote ? 'yes' : 'no'} | slideshowEditor: ${written.report.slideshowEditorPresent ? 'present' : 'null'} | Permissions: ${written.report.permissionsOctal}`,
      );
      for (const warning of warnings) {
        console.warn(`WARNING: ${warning}`);
      }
    }
    return 0;
  } finally {
    spool.cleanup();
  }
}

function runVerify(positionals: string[], flags: Map<string, string | boolean>): number {
  if (positionals.length !== 1) {
    throw new MigrationError('invalid_args', 'verify requires exactly one <backup.zip> argument.');
  }
  const report = verifyBackupArchive(positionals[0]);
  if (boolFlag(flags, '--json')) {
    console.log(JSON.stringify(report, null, 2));
  } else {
    console.log(`OK: ${resolve(report.path)}`);
    console.log(
      `Revision: ${report.revision} | Manifest files: ${report.manifestFilesCount} | JPEG assets: ${report.assetCount} (playback=${report.playbackAssetCount}, sources=${report.editorSourceCount}, slides=${report.editorSlideCount})`,
    );
    console.log(
      `Location: ${report.locationLabel} | Background: ${report.backgroundKind} | Note: ${report.hasNote ? 'yes' : 'no'} | Permissions: ${report.permissionsOctal}`,
    );
    for (const warning of report.warnings) {
      console.warn(`WARNING: ${warning}`);
    }
  }
  return 0;
}

function runCompare(positionals: string[], flags: Map<string, string | boolean>): number {
  if (positionals.length !== 2) {
    throw new MigrationError('invalid_args', 'compare requires <original.zip> and <reexported.zip>.');
  }
  const report = compareBackupArchives(positionals[0], positionals[1], {
    allowRevisionBump: boolFlag(flags, '--allow-revision-bump'),
  });
  if (boolFlag(flags, '--json')) {
    console.log(JSON.stringify(report, null, 2));
  } else if (report.identical) {
    console.log(
      `MATCH: ${resolve(positionals[0])} == ${resolve(positionals[1])} (revision ${report.original.revision} -> ${report.reexported.revision}, assets=${report.original.assetCount})`,
    );
    for (const warning of report.warnings) {
      console.warn(`INFO: ${warning}`);
    }
  } else {
    console.error('MISMATCH between backup archives:');
    for (const diff of report.differences) {
      console.error(`  - ${diff}`);
    }
    for (const warning of report.warnings) {
      console.warn(`INFO: ${warning}`);
    }
  }
  return report.identical ? 0 : 1;
}

export async function main(argv = process.argv.slice(2)): Promise<number> {
  try {
    const { command, positionals, flags } = parseCliArgs(argv);
    if (command === 'help') {
      console.log(HELP_TEXT);
      return 0;
    }
    if (command === 'export') {
      return await runExport(flags);
    }
    if (command === 'verify') {
      return runVerify(positionals, flags);
    }
    if (command === 'compare') {
      return runCompare(positionals, flags);
    }
    throw new MigrationError('invalid_args', `Unknown command: ${command}. Run with --help.`);
  } catch (error) {
    if (error instanceof MigrationError) {
      const code = error.code === 'invalid_args' || error.code === 'forbidden_secret_flag' ? 2 : 1;
      console.error(`ERROR [${error.code}]: ${error.message}`);
      return code;
    }
    console.error(`ERROR: ${(error as Error).message}`);
    return 1;
  }
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) {
  process.exitCode = await main();
}
