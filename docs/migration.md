# One-time migration from the Cloudflare Worker version

Early versions of Smart Ramka stored settings and photos in a private Cloudflare Worker with a D1 database. The current app keeps everything on the frame and has no cloud code at all. [scripts/migrate.ts](../scripts/migrate.ts) copies your data out of the old setup once, into a backup ZIP the new app can restore.

You only need this page if you ran the Worker version. New installs can skip it.

The tool only reads from the old setup. It never changes your Worker, D1 database, secrets or old frame, so you can roll back until you decide to shut the Worker down.

## Overview

1. Export a backup ZIP from the old setup.
2. Verify the ZIP offline.
3. Install the new APK and restore the ZIP from the phone panel.
4. Download a fresh backup from the frame and compare it with the first one.
5. Only then retire the Worker.

You need Node 26 (see [.node-version](../.node-version)). The tool has no other dependencies.

## 1. Export

Pick one of three ways in. Each writes a ZIP with `0600` permissions and refuses to overwrite an existing file unless you pass `--force`.

| Path | Needs the Worker online | Needs `SETTINGS_ENCRYPTION_KEY` | When to use |
| --- | --- | --- | --- |
| **A. QR pairing** (`--auth pair`) | Yes | No | Recommended while the Worker still runs |
| **B. Session cookie** (`--auth session`) | Yes | No | You already hold an approved owner session |
| **C. D1 export** (`--mode d1`) | No | Yes, if you have photos | The Worker is gone but you kept the key |

Secrets are never accepted as command-line arguments. The tool reads them from a hidden prompt, an environment variable or a `0600` file (`--*-file <path|->`), and never prints them or private note text.

### A. QR pairing

1. Start pairing on the old frame so it shows a QR code.
2. Scan it with a QR reader and **copy the link without opening it**. Opening it in a browser uses up the one-time token.
3. Run the export and paste the link at the hidden prompt:

   ```sh
   node scripts/migrate.ts export --mode http --auth pair --out ~/smart-ramka-backup.zip
   ```

   Add `--origin https://<your-worker-host>` to reject a link that points anywhere else.

4. The tool prints a six-digit code. Approve it on the old frame only if it matches.

The tool downloads settings and photos with `GET` requests only, writes the ZIP and ends its temporary session. The only `POST` requests are the pairing claim and sign-out.

### B. Existing session cookie

If you already have an approved `__Host-ramka-settings` cookie (valid for 15 minutes after pairing):

```sh
umask 077
printf "Session cookie: "; read -rs RAMKA_SESSION_COOKIE; echo
export RAMKA_SESSION_COOKIE
node scripts/migrate.ts export --mode http --auth session \
  --origin https://<your-worker-host> --out ~/smart-ramka-backup.zip
unset RAMKA_SESSION_COOKIE
```

`--session-cookie-file <path|->` works too.

### C. Offline D1 export

Use this only if you kept your own copy of `SETTINGS_ENCRYPTION_KEY`. Cloudflare cannot show a Worker secret again, and photos cannot be decrypted without it.

1. From your old Worker setup, export the database into a private folder:

   ```sh
   umask 077
   mkdir -p ~/ramka-d1
   pnpm dlx wrangler d1 export <database-name> --remote --output ~/ramka-d1/frame.sql
   ```

2. Convert it:

   ```sh
   printf "Encryption key: "; read -rs RAMKA_ENCRYPTION_KEY; echo
   export RAMKA_ENCRYPTION_KEY
   node scripts/migrate.ts export --mode d1 --input ~/ramka-d1/frame.sql --out ~/smart-ramka-backup.zip
   unset RAMKA_ENCRYPTION_KEY
   ```

3. Delete `~/ramka-d1/frame.sql` once the backup verifies. It holds your settings and notes in plain text.

A local `.sqlite` copy also works as `--input`, opened read-only. Use it for dumps over 256 MiB.

## 2. Verify offline

```sh
node scripts/migrate.ts verify ~/smart-ramka-backup.zip
```

This checks the ZIP structure, every SHA-256 checksum in `manifest.json`, the settings schema, that every referenced photo is a valid JPEG, and that no photo is missing or unreferenced. It warns if the file is readable by other users.

## 3. Restore on the new app

Install the APK as described in [Build and install](deployment.md), [connect a phone](frame-setup.md#connect-a-phone) and use **Restore backup** in the **Backup** card.

## 4. Check the round trip

Download a fresh backup from the frame, for example `~/android-reexport.zip`, then compare:

```sh
node scripts/migrate.ts compare ~/smart-ramka-backup.zip ~/android-reexport.zip
```

`compare` verifies both archives, then checks that the revision, location, display settings, notes, drawing, household, members and slideshow match and that every photo is byte-for-byte identical. If the frame’s revision is equal to or higher than the backup’s, the frame increments its current revision so stale phone edits conflict. In that case add `--allow-revision-bump`. Add `--json` to any command for machine-readable output.

The same `verify` and `compare` commands work for any Smart Ramka backup, not just migrations.

## 5. Retire the Worker

Keep the Worker, its D1 database, the previous signed APK and the old frame's device key (`no_backup/device-key`) until all of these are true:

1. `verify` exits with code 0.
2. The restored frame shows the right photos, slideshow, notes, city and sleep schedule.
3. `compare` reports `MATCH`.
4. A second copy of the backup is stored somewhere private and offline.

To roll back before then, reinstall the previous APK. The Worker data is exactly as it was.

## What is not migrated

- The 15-minute weather cache. The frame fetches a fresh forecast.
- Pairing codes, sessions and rate limits from the Worker.
- Draft photos that were uploaded but never saved.
- The unused `profilePreferences` column, if present. The tool warns when it skips it.

## Troubleshooting

- **`revision_changed`:** settings changed during the export. Run it again when nobody is editing.
- **Session expired mid-export:** Worker sessions last 15 minutes. Start again and raise `--concurrency` (1 to 8, default 4) for large galleries.
- **Device-key exports:** not supported. The Worker leaves out the slideshow editor and original photos for device requests, so the backup would be incomplete.
