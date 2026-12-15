# Android app

Smart Ramka runs locally as `app.smartramka` on Android 6.0.1 (API 23) with no cloud backend or device-key provisioning. For in-place updates, keep the installed application ID and original signing certificate. If an existing device uses another package ID, set `RAMKA_APPLICATION_ID` before building. Set `RAMKA_UPDATER_ID` only if a companion updater expects a signed health broadcast.

## Build and sign

From the repository root, use JDK 17, Node 26, Android SDK Platform 34 and Build Tools 36.1.0 (override with `BUILD_TOOLS` if needed). Set `ANDROID_HOME` to your SDK directory, `SMART_RAMKA_KEYSTORE` to an existing keystore outside Git and `SMART_RAMKA_KS_PASS` through your local secret manager.

Check the installed version before building. The version uses the build machine's local date (`YYYY.MM.DD`). For additional releases on the same day, set `KIOSK_RELEASE=2` for `YYYY.MM.DD.2`, increasing up to 99. The build derives Android `versionCode` from the date and release number; confirm it exceeds the installed code.

`android/build.ts` automatically builds the bundled phone setup UI (`phone/build.ts` -> `phone/dist` staged under APK `assets/phone/`) and downloads or verifies the pinned `com.google.zxing:core:3.3.3` JAR against its SHA-256 digest (set `ZXING_JAR` to use a local copy). The build overwrites `android/build/smart-ramka.apk`; keep release archives under separate names.

```sh
node android/build.ts
"$ANDROID_HOME/build-tools/36.1.0/apksigner" verify --verbose --min-sdk-version 23 android/build/smart-ramka.apk
```

To compile through `classes.dex` without signing credentials:

```sh
node android/build.ts --compile-only
```

## JVM tests

Set `ANDROID_HOME` and `JSON_JAR` (pointing to a local copy of `org.json:json:20250107`, plus optional `ZXING_JAR`), then run:

```sh
node android/tests/run.ts
```

This compiles the Java sources and runs all JVM suites under `android/tests/` into `android/build/test-run`.

## Device permissions

- Grant **Modify system settings** (`WRITE_SETTINGS`) on the frame so `ScreenSchedule` can set and restore the night screen timeout.
- Optionally grant `WRITE_SECURE_SETTINGS` via USB `adb` if you want `MainActivity` to keep the accessibility `NavigationService` enabled automatically:

```sh
adb shell pm grant app.smartramka android.permission.WRITE_SECURE_SETTINGS
```

## Local phone panel vs. development LAN bridge

The app has two distinct local HTTP surfaces. Do not confuse them:

- **Phone settings panel (`LocalPanelServer`, default port 8480):** Always enabled on private Wi-Fi for normal users. Serves the bundled phone web UI, enforces private IPv4 Wi-Fi checks, `Host`/`Origin`/`Sec-Fetch-Site` validation, CSRF tokens, rate limits, QR pairing with on-frame 6-digit approval and physical on-frame confirmation for backup export/restore. See [Using the frame](../docs/frame-setup.md).
- **Optional development LAN bridge (`RemoteControlServer`, port 8765):** Disabled by default (`RAMKA_LAN_CONTROL=0`). Enabled only when you explicitly build with `RAMKA_LAN_CONTROL=1` for development testing or Wi-Fi APK updates. It is **unauthenticated** on the private LAN.

## Optional development LAN bridge

To enable the development bridge on a trusted network, set `RAMKA_LAN_CONTROL=1` when building. Anyone on that private network can read `/health`, capture `/screenshot` (which can expose photos, notes and pairing codes), inject touches (`/tap`, `/drag`), toggle debug states (`/debug`), reload data (`/reload`) and trigger `/install-apk`. Never forward port 8765 and never leave this enabled on an untrusted network. Without `RAMKA_LAN_CONTROL=1`, install and update APKs through the standard Android installer or USB `adb`.

With `RAMKA_LAN_CONTROL=1`, the [two-finger menu](../docs/frame-setup.md) displays the frame's LAN IP and port `8765`. Set `FRAME_IP` to the IP without the port:

```sh
curl -fsS "http://$FRAME_IP:8765/health"
```

Check `versionCode`, `versionName`, screen dimensions and `totalPssKb`. Sample `fps` and `p95Ms` during motion (these report frame callbacks, not physical panel refreshes).

### Update over Wi-Fi

Set `HOST_IP` to your build machine's private IPv4 address. Serve only the signed APK on that interface:

```sh
node android/serve.ts
```

In a second terminal with `FRAME_IP` and `HOST_IP` set, trigger installation:

```sh
curl -fsS -X POST "http://$FRAME_IP:8765/install-apk?url=http://$HOST_IP:8766/smart-ramka.apk"
```

Confirm **Install** on the frame and stop `serve.ts` with Ctrl+C. Check `/health` again after relaunch, inspect `GET /screenshot` privately at 1280 × 800, and verify forecast scrolling, drawing and pairing.

## Assets and notices

The app bundles static cuts of [Intern](https://github.com/bvvst/intern/tree/e74ce84c3aec25b287ed833213372422a69e41b4) under the [SIL Open Font License](assets/fonts/OFL.txt). Web clients use the variable WOFF2 from the same release. See [third-party notices](assets/third-party-notices.txt) for glass rendering (MIT) and ZXing Core 3.3.3 (Apache 2.0) attributions.
