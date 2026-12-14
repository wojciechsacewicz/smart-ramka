# Android kiosk

Smart Ramka runs as `app.smartramka` on Android 6.0.1. For in-place updates keep the installed application ID and the original signing certificate. If the device predates this default, set `RAMKA_APPLICATION_ID` to the installed ID before building. Set `RAMKA_UPDATER_ID` only if a companion updater expects a signed health broadcast. A fresh device also needs [private provisioning](../../docs/deployment.md).

## Build and sign

From the repository root, use JDK 17, Python 3, Android SDK Platform 34 and Build Tools 36.1.0. Set `ANDROID_HOME` to your SDK directory and `SMART_RAMKA_KEYSTORE` to an existing keystore outside Git. Supply `SMART_RAMKA_KS_PASS` through your local secret manager.

For a separate deployment, export `RAMKA_ORIGIN` with the HTTPS origin configured on your Worker. Check the installed version first. The version uses the build machine’s local date (`YYYY.MM.DD`). For another release on the same day, set `KIOSK_RELEASE=2` for `YYYY.MM.DD.2`, increasing it for subsequent releases up to 99. The build derives the Android version code from the date and release number. Check that it exceeds the installed code. The build replaces `build/smart-ramka.apk`. Keep release archives under separate names.

```sh
bash native/kiosk/build.sh
"$ANDROID_HOME/build-tools/36.1.0/apksigner" verify --verbose --min-sdk-version 23 native/kiosk/build/smart-ramka.apk
```

For the JVM checks, set `JSON_JAR` to a local copy of `org.json:json:20250107` and run `bash native/kiosk/tests/run.sh` after building.

## Verify the frame

LAN control is disabled by default. To enable it on a trusted network, set `RAMKA_LAN_CONTROL=1` when building. Anyone on that network can view screenshots, send touches and request APK installation. Without this option, install and update through the device’s normal Android installer.

With LAN control enabled, the [two-finger menu](../../docs/frame-setup.md) shows the frame's address. Set `FRAME_IP` to the IP without the port. The bridge accepts private network clients without a password. Use only a trusted LAN and never forward port 8765. A screenshot can expose photos, notes and pairing credentials.

```sh
curl -fsS "http://$FRAME_IP:8765/health"
```

Check `versionCode`, `versionName`, screen dimensions and `totalPssKb`. Sample `fps` and `p95Ms` during motion. They describe frame callbacks, not physical panel refreshes.

## Update over Wi-Fi

Set `HOST_IP` to your build machine's LAN address on a private IPv4 network. Serve only the signed APK from a temporary directory.

```sh
release=$(mktemp -d)
cp native/kiosk/build/smart-ramka.apk "$release/"
python3 -m http.server 8766 --bind "$HOST_IP" --directory "$release"
```

In a second terminal with both addresses set, request installation.

```sh
curl -fsS -X POST "http://$FRAME_IP:8765/install-apk?url=http://$HOST_IP:8766/smart-ramka.apk"
```

Confirm **Install** on the frame. Stop the file server and remove the temporary copy. Check health again after relaunch. Inspect `GET /screenshot` privately at 1280 × 800. Try scrolling the forecast, drawing and going back without saving a test note.

## Assets

The kiosk bundles static cuts of [Intern](https://github.com/bvvst/intern/tree/e74ce84c3aec25b287ed833213372422a69e41b4) under the [SIL Open Font License](assets/fonts/OFL.txt). The web clients use the variable WOFF2 from the same release. See the [third-party notices](assets/third-party-notices.txt) for the glass rendering credits.
