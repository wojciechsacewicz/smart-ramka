# Build and install

Smart Ramka has no server to deploy. Installing it means checking the code, building and signing the Android APK, putting it on the frame and setting it up from a phone on the same Wi-Fi.

## Verify locally

Use the Node version in [.node-version](../.node-version) and the pnpm version in [package.json](../package.json).

```sh
pnpm install --frozen-lockfile
pnpm check
pnpm exec playwright install chromium
pnpm test:e2e
```

`pnpm check` runs oxlint, TypeScript, the Vitest suites (root and [phone/](../phone/)) and the production builds of the browser preview and phone panel. `pnpm test:e2e` runs Playwright against the browser preview and the phone panel, building the panel first if needed. Set `PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH` to use a Chromium you already have.

For Android changes, also run the JVM tests described in the [Android guide](../android/README.md#jvm-tests).

GitHub Actions runs the same checks, the Android JVM tests and a test-signed APK build. It never signs a release or touches a device.

## Build and install the APK

1. Build and sign `android/build/smart-ramka.apk` as described in the [Android guide](../android/README.md#build-and-sign). The build bundles the phone panel and checks the pinned ZXing Core JAR.
2. Install it with the frame's Android package installer or over USB with `adb install -r`. To update in place, keep the same application ID (`app.smartramka` by default) and signing key.
3. Grant **Modify system settings** so the sleep schedule can change the screen timeout. See [device permissions](../android/README.md#device-permissions).
4. [Connect a phone](frame-setup.md#connect-a-phone) to set the language, city, sleep schedule and photos.

Keep keystores, passwords and backup ZIPs out of Git.

## Before you update

Download a backup from the phone panel before installing a new build, and keep it until the frame looks right after the update. See [Back up and restore](frame-setup.md#back-up-and-restore).

If you are coming from the old Cloudflare Worker version, follow the [one-time migration](migration.md) instead. It exports your data before anything changes.

## Optional diagnostics

A development build can include an unauthenticated LAN bridge for health checks, screenshots and Wi-Fi APK installs. It is off unless you build with `RAMKA_LAN_CONTROL=1`, and normal use never needs it. Read the [Android guide](../android/README.md#optional-development-lan-bridge) before turning it on, and use it only on a private network you trust.
