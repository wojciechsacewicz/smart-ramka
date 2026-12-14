# Deploying Smart Ramka

For local development, follow the [development instructions](../README.md#development). The checked-in domain, Worker name and D1 binding are placeholders. Use your own resources for a separate deployment. The initial migration creates six tables for a fresh database. To upgrade an existing installation, verify its schema and back up D1 before applying migrations.

## Configure a separate installation

Run these commands from the repository root after installing dependencies.

```sh
pnpm exec wrangler login --use-keyring --scopes account:read user:read workers_scripts:write workers_routes:write d1:write zone:read
cp -n wrangler.json wrangler.local.json
```

- Edit only the ignored `wrangler.local.json`. Set `account_id`, the Worker `name`, the hostname in `routes[0].pattern` and your D1 database name and UUID. Keep the binding `RAMKA_DATA`. Use a domain on your Cloudflare account.
- Add `"vars": { "CANONICAL_ORIGIN": "https://frame.example.org" }` at the top level, replacing the example with the same HTTPS host and no trailing slash.
- Build the [Android kiosk](../native/kiosk/README.md) with `RAMKA_ORIGIN=https://frame.example.org bash native/kiosk/build.sh` using the same origin. Keep the `/ramka/` base path. Deploy the Worker first. Then install the APK and [pair a phone](frame-setup.md).
- Provision a unique device key on hardware you administer. The kiosk reads 32 random bytes encoded as 43 unpadded base64url characters from its private `no_backup/device-key` file. An APK install alone cannot provision it.
- Store `DEVICE_KEY_SHA256` as a Worker secret containing the lowercase hex SHA-256 digest of the 43 characters, without a newline. Set `SETTINGS_ENCRYPTION_KEY` to an independent 32-byte key encoded as unpadded base64url. Back it up privately. Losing it makes encrypted assets unreadable.

## Verify locally

Use the Node release in [.node-version](../.node-version) and the pnpm version in [package.json](../package.json).

```sh
pnpm install --frozen-lockfile
pnpm check
pnpm test:worker
pnpm test:e2e
```

The Worker smoke test needs the built web assets and applies migrations to disposable local D1 storage. Browser tests use Playwright Chromium. Set `PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH` to use an existing installation. For Android changes, also run the [native checks](../native/kiosk/README.md).

## Deploy from your computer

For manual Wrangler commands with multiple accounts, first run `export CLOUDFLARE_ACCOUNT_ID="$(node -p "require('./wrangler.local.json').account_id")"`. The deploy script selects the configured account automatically.

GitHub Actions only runs checks. A push never updates a frame or Worker. Keep your local configuration, credentials and signing keys out of Git.

1. For a fresh install, create D1 and use a unique Worker name. If the Worker does not exist yet, use `pnpm exec wrangler secret put DEVICE_KEY_SHA256 --config wrangler.local.json` and accept creation when prompted. Repeat for `SETTINGS_ENCRYPTION_KEY`. Never replace these secrets on an existing installation.
2. Review pending migrations with `pnpm exec wrangler d1 migrations list RAMKA_DATA --remote --config wrangler.local.json`. Back up existing data before schema changes. Keep applied migrations in order.
3. Run `pnpm run deploy`. The script checks the target, runs the test suite, builds the assets, tests the Worker locally, checks access to Worker deployments before applying pending D1 migrations and deploys with Wrangler. Use `pnpm run deploy --dry-run` to build and check without remote changes.
4. Confirm that `/ramka/privacy` returns 200 and anonymous `/ramka/api/settings` returns 401 on your origin. Deploy pairing changes before requesting a new QR code.
5. [Update and verify the kiosk](../native/kiosk/README.md) separately. A Worker release leaves the APK unchanged.
