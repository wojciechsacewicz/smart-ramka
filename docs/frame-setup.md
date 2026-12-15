# Using the frame

This guide assumes the app is [installed](deployment.md) and the frame is on your home Wi-Fi. To try the interface without hardware, see the [browser preview](../README.md#get-started).

## At the frame

- Tap the clock to open the seven-day forecast. Swipe through the hours, tap a day or choose **Now**. The forecast closes after 10 seconds, or 30 seconds after you last touch it.
- Choose **Note**, then tap a shortcut, type a message or choose **Draw**. Pick how long it stays before you tap a shortcut. Six hours is the default and **Forever** keeps it pinned.
- To remove a pinned note, tap it and confirm with the red bin. Tap cancel or wait three seconds to keep it.
- Hold two fingers on the screen for 1.5 seconds to open the menu: **Android home**, **Settings**, **Wi-Fi settings**, **Refresh** and **Connect phone**.

## Connect a phone

The frame serves its own settings panel over your Wi-Fi. The phone needs no app or account, but it must be on the same network.

1. Hold two fingers on the frame and choose **Connect phone**.
2. Scan the QR code within five minutes, or open the `http://` address shown under it. Check that the six digits match on both screens, then tap **Codes match** on the frame.
3. The first time, choose English or Polish for the frame, search for your city and check the time zone. You can also add household names, which never appear on the frame, and change the four note shortcuts.
4. Add or crop photos, or change the clock, winter theme or sleep schedule, then tap **Save changes**. The frame updates right away.
5. Tap **Disconnect phone** when you are done. **Disconnect phones** on the frame ends every session. Sessions also end on their own after 15 minutes.

**Home and language** changes the language, city or shortcuts later. A new city updates the clock, weather, brightness curve and sleep schedule time zone.

The panel uses plain HTTP, so anyone who can watch your Wi-Fi traffic can see what you send. Use it only on a private network you trust, and keep QR codes, panel addresses and screenshots to yourself.

## Back up and restore

The phone may resize or recompress new photos to fit the frame. Keep the originals separately. Backups preserve the files stored on the frame.

The **Backup** card downloads or restores a ZIP with `settings.json`, every photo and a `manifest.json` of SHA-256 checksums.

- **Download backup**, then tap **Allow** on the frame within two minutes.
- **Restore backup**, choose a ZIP, then tap **Restore** on the frame within two minutes. This replaces all current settings and photos.

Back up before every app update or restore. To make sure a backup is usable, restore it, download a fresh one and compare the two with [`scripts/migrate.ts compare`](migration.md#4-check-the-round-trip).

Backups are not encrypted and include photos, notes and your location. Store them somewhere private.

## Hardware and troubleshooting

The tested BLOW Frameo 79-702 has a 1280 × 800 screen at 160 dpi, an Allwinner A33 with Mali-400 MP graphics, 1 GB of RAM and Android 6.0.1 (API 23).

- **Screen stays on at night:** grant **Modify system settings** to the app. See [device permissions](../android/README.md#device-permissions).
- **No weather, or Connect phone asks for Wi-Fi:** open **Wi-Fi settings** from the two-finger menu. The panel only starts on a private Wi-Fi IPv4 address.
- **Pairing code expired:** start again from **Connect phone**.
- **Phone says frame settings changed:** someone saved first. Copy your edits, reload the panel and apply them again.
- **Restore fails:** the current data stays untouched. Check that the ZIP is a Smart Ramka backup, and verify it with `node scripts/migrate.ts verify <backup.zip>`.

The development LAN bridge on port 8765 is separate from the phone panel and only exists in builds made with `RAMKA_LAN_CONTROL=1`. See the [Android guide](../android/README.md#optional-development-lan-bridge).
