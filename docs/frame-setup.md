# Using the frame

These steps assume a provisioned [Android kiosk](../native/kiosk/README.md) and its matching [Worker](deployment.md). For a preview without hardware or credentials, start with the [development instructions](../README.md#development).

## At the frame

- Tap the clock to open the forecast. Swipe through the hours, tap a day or choose **Now**. The forecast closes after 10 seconds, or 30 seconds after interaction.
- Choose **Note** and tap a shortcut, type a message or choose **Draw**. Pick the duration before tapping a shortcut. Six hours is the default. **Forever** keeps it pinned.
- Tap a pinned note and confirm with the red bin to take it down. Wait three seconds to cancel.
- Hold two fingers for 1.5 seconds to refresh data or open Wi-Fi and Android settings.

## Pair a phone and set up a home

1. Hold two fingers on the frame and choose **Connect phone**.
2. Scan the QR code within five minutes. Check all six digits on both screens. Only choose **Codes match** on the frame if they match.
3. The phone uses the browser language. On a new installation, choose English or Polish for the frame and select a city from the search results. Check the time zone, then customise the four note shortcuts if you like. Names are optional and stay off the frame.
4. Edit the slideshow and choose **Save changes**. Use **Refresh** on the frame to skip the wait for the next sync.
5. Choose **Disconnect phone** when finished. The session expires 15 minutes after the scan.

Open the household section to change language or shortcuts. Choosing a city also updates the clock, daylight curve and sleep time zone.

Keep the QR code, pairing URL and screenshots private. If the code expires, start again from the frame.

## Hardware and recovery

The tested BLOW Frameo 79-702 has a 1280 × 800 display at 160 dpi, Allwinner A33, Mali-400 MP, 1 GB of RAM and Android 6.0.1 (API 23). Allow the app to modify system settings so the night schedule can change the screen timeout.

**Never factory-reset this frame, clear app storage or uninstall the kiosk.** These actions remove its private device key. Update in place with the original signing key.

If the frame is offline, check Wi-Fi from the two-finger menu. If you enabled LAN control, check [LAN health](../native/kiosk/README.md#verify-the-frame) before attempting an update.
