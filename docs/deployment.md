# Deploying Smart Ramka

For local development, follow the [development instructions](../README.md#development). The checked-in domain, Worker name and D1 binding are placeholders. Use your own resources for a separate deployment. The initial migration creates six tables for a fresh database. To upgrade an existing installation, verify its schema and back up D1 before applying migrations.

## Configure a separate installation

- Use a Cloudflare Worker with a custom HTTPS domain, a D1 database bound as `RAMKA_DATA` and static files from `dist`. Set the domain, database and Worker identifiers in [wrangler.json](../wrangler.json). The [deployment workflow](../.github/workflows/deploy.yml) reads the Worker name from this file.
- Add `"vars": { "CANONICAL_ORIGIN": "https://frame.example.org" }` at the top level of the same file. Replace the example with your HTTPS origin, without a trailing slash. Use its hostname alone in `routes[0].pattern`.
- Build the [Android kiosk](../native/kiosk/README.md) with `RAMKA_ORIGIN=https://frame.example.org bash native/kiosk/build.sh` using the same origin. Keep the `/ramka/` base path. Deploy the Worker first. Then install the APK and [pair a phone](frame-setup.md).
- Provision a unique device key on hardware you administer. The kiosk reads 32 random bytes encoded as 43 unpadded base64url characters from its private `no_backup/device-key` file. An APK install alone cannot provision it.
- Store `DEVICE_KEY_SHA256` as a Worker secret containing the lowercase hex SHA-256 digest of the 43 characters, without a newline. Set `SETTINGS_ENCRYPTION_KEY` to an independent 32-byte key encoded as unpadded base64url. Back it up privately. Losing it makes encrypted assets unreadable.

## Keep production details out of Git

For an existing Worker and domain, leave the placeholders in Git and set the GitHub environment secret `RAMKA_TARGET` in `production` to a JSON object such as `{"host":"frame.example.org","database":"frame-db","id":"<D1 database UUID>"}`. The workflow sets the route, canonical HTTPS origin and D1 binding on the runner after tests. Keep the Worker name in `wrangler.json` aligned with your deployment. Restrict the environment to the `main` branch. The version upload preserves existing Worker variables and does not create a custom domain.

## Verify locally

Use the Node release in [.node-version](../.node-version) and the pnpm version in [package.json](../package.json).

```sh
pnpm install --frozen-lockfile
pnpm check
pnpm test:worker
pnpm test:e2e
```

The Worker smoke test needs the built web assets and applies migrations to disposable local D1 storage. Browser tests use Playwright Chromium. Set `PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH` to use an existing installation. For Android changes, also run the [native checks](../native/kiosk/README.md).

## Release order

1. Review the outgoing diff for credentials, private paths and family data. Keep every applied [migration](../migrations) in its original order.
2. The production GitHub environment needs `CLOUDFLARE_API_TOKEN` and `CLOUDFLARE_ACCOUNT_ID`. Deployment is enabled by the repository variable `CLOUDFLARE_DEPLOY_ENABLED=true`. Pushes to main and manual runs on main build the assets, apply remote migrations, upload a Worker version and promote it if the revision is still current. Run the tests locally before pushing.
3. Confirm deployment in Actions. Check that the public `/ramka/privacy` returns 200 and anonymous `/ramka/api/settings` returns 401 on your origin. Deploy pairing changes before requesting a new QR code.
4. [Update and verify the kiosk](../native/kiosk/README.md) separately. A Worker release leaves the APK unchanged.
