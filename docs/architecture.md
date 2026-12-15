# How Smart Ramka works

Smart Ramka runs entirely on the Android frame. The frame draws on Android Canvas, keeps settings and photos in private app storage, fetches weather from Open-Meteo and serves a phone panel over local Wi-Fi. There is no cloud backend at runtime, and the phone needs no app.

## Surfaces

| Surface | Entry point | Responsibility |
| --- | --- | --- |
| Frame | [MainActivity](../android/src/MainActivity.java) | StandBy clock, photos, forecast, notes, brightness, sleep schedule, hosts the local server |
| Local store | [LocalStore](../android/src/LocalStore.java) | Versioned settings JSON, JPEG storage, free-space reserve, ZIP backup and restore |
| Phone panel | [phone/index.html](../phone/index.html) served by [LocalPanelServer](../android/src/LocalPanelServer.java) | Pairing, albums, cropping, settings and backups over Wi-Fi (port 8480) |
| Browser preview | [StandByFrame](../web/src/standby/StandByFrame.tsx) | React preview at `/ramka/` with sample weather and in-memory notes, for UI work without hardware |
| Shared contracts | [schema.ts](../shared/schema.ts), [household.ts](../shared/household.ts), [photo-limits.json](../shared/photo-limits.json) | Settings shape and upload limits shared by the preview, phone panel, Android build and tests |

The browser preview reuses the frame's look but is not what runs on the device. The Android app is the product; the preview is a design and test harness.

## From a phone edit to the screen

1. Holding two fingers on the frame and choosing **Connect phone** starts a 5-minute pairing in [PanelAuth](../android/src/PanelAuth.java). [QrCodeMatrix](../android/src/QrCodeMatrix.java) draws a QR code for `http://<frame-ip>:8480/#pair=<id>.<secret>`.
2. Scanning opens the phone panel. Claiming the pairing issues an `HttpOnly` session cookie, a CSRF token and a 6-digit comparison code. Settings, uploads and backups unlock only after someone taps **Codes match** on the frame. Sessions last 15 minutes and either side can end them.
3. The phone uploads source photos and rendered 1280 × 800 slides as JPEGs. [LocalStore](../android/src/LocalStore.java) checks each upload against the [photo limits](../shared/photo-limits.json) and keeps 64 MiB of free space in reserve.
4. Saving sends `PATCH /api/settings` with `expectedRevision`. A stale revision fails with HTTP 409 instead of overwriting newer changes. Accepted saves atomically write `settings.json`, delete unreferenced JPEGs and notify the frame.
5. [LocalPhotoLoader](../android/src/LocalPhotoLoader.java) decodes JPEGs as `RGB_565`, downsampled to 1280 × 800, and [StandByView](../android/src/StandByView.java) crossfades between slides.

## Backups

A backup is a ZIP with `settings.json`, every retained `assets/<uuid>.jpg` and a `manifest.json` of SHA-256 checksums. Export and restore both need a tap on the frame within two minutes ([BackupConfirmDialog](../android/src/BackupConfirmDialog.java)).

[LocalBackupArchive](../android/src/LocalBackupArchive.java) streams exports straight from storage. Restores are validated in a new generation directory, then `state.json` switches atomically and the previous generation is removed. A failed restore leaves the current data untouched.

## Weather and light

[WeatherClient](../android/src/WeatherClient.java) fetches the seven-day forecast from [Open-Meteo](https://open-meteo.com/) over HTTPS. It bundles the ISRG Root X1 and X2 certificates because Android 6.0.1 lacks them. City search in the phone panel goes through the frame to Open-Meteo geocoding. The frame checks every five minutes and refreshes when its forecast is older than 15 minutes. It keeps the last forecast for outages and drops it after 24 hours.

[Forecast](../android/src/Forecast.java) prepares sky and weather layers off the UI thread. [NightBrightness](../android/src/NightBrightness.java) sets the backlight from sunrise and sunset for the chosen city. [ScreenSchedule](../android/src/ScreenSchedule.java) handles the sleep window: at night it drops the keep-awake flag and sets a 15-second screen timeout, then restores the previous timeout in the morning.

## Data and trust

Settings, photos and notes live in the app's private storage (`android:allowBackup="false"`) and in any backup ZIPs you download. Treat both as private.

- **Phone panel ([LocalPanelServer](../android/src/LocalPanelServer.java), port 8480).** Always on, bound to the frame's private Wi-Fi address. It accepts only private IPv4 clients and checks `Host`, `Origin`, `Sec-Fetch-Site`, CSRF tokens and rate limits. Pairing needs on-frame approval, and backups need a physical tap. Traffic is plain HTTP, so anyone who can watch your Wi-Fi can read it. Use it only on a trusted home network.
- **Development LAN bridge ([RemoteControlServer](../android/src/RemoteControlServer.java), port 8765).** Optional diagnostics, off by default and compiled in only with `RAMKA_LAN_CONTROL=1`. It has no authentication. Normal use never needs it. See the [Android guide](../android/README.md#optional-development-lan-bridge) before enabling it.
