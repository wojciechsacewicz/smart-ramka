# How Smart Ramka works

The physical frame draws directly on Android Canvas. A phone edits the frame through a Cloudflare Worker. Both clients talk to the Worker over HTTPS. The phone needs no app.

| Surface | Entry point | Responsibility |
| --- | --- | --- |
| Frame | [MainActivity](../native/kiosk/src/MainActivity.java) | Clock, photos, forecast, notes, brightness and sleep |
| Phone | [Setup page](../worker/cloud/setup-page.ts) | Pairing, photo layout, location and display settings |
| Worker | [Request router](../worker/index.ts) | Origin checks, device and phone access, API and static assets |
| Browser | [StandByFrame](../src/standby/StandByFrame.tsx) | React preview at `/ramka/` with a smaller forecast and demo data in development |

## From a phone edit to the screen

1. The frame requests a short-lived pairing from [the Worker](../worker/cloud/pairing.ts). Scanning opens `/ramka/setup`. The frame must approve the matching code before the phone can edit settings.
2. The phone uploads source photos and rendered slides separately. [Background storage](../worker/cloud/background.ts) encrypts the images in D1. The frame downloads only playback assets. [Photo limits](../config/photo-limits.json) are shared with the Android build.
3. A save includes the revision the editor started from. [Preferences](../worker/cloud/preferences.ts) reject conflicting edits with HTTP 409. A failed note save leaves the draft open.
4. The frame polls every five minutes. An unchanged `/ramka/api/settings?view=display&locale=1&since=…` returns HTTP 204. A change returns the revision, display settings, location and optional language and shortcuts. The display feed omits names. The frame reports whether applying them succeeded.
5. [PhotoCache](../native/kiosk/src/PhotoCache.java) drops files outside the current album. The kiosk decodes photos as RGB_565 and crossfades between slides.

## Weather and light

[Open-Meteo](https://open-meteo.com/) supplies the forecast. The Worker caches it by location for 15 minutes. The native client requests `/ramka/api/weather?range=week` and keeps a local snapshot for outages. It drops stale forecasts older than 24 hours.

[Forecast](../native/kiosk/src/Forecast.java) prepares the sky and weather layers off the UI thread. [StandByView](../native/kiosk/src/StandByView.java) requests frames while the scene moves. The [benchmarks](../native/kiosk/benchmarks/README.md) separate rendering work from network time.

[NightBrightness](../native/kiosk/src/NightBrightness.java) uses the selected coordinates and time zone after regional setup. [ScreenSchedule](../native/kiosk/src/ScreenSchedule.java) follows the saved local sleep window. It releases the keep-awake flag and sets a 15-second screen timeout at night, then restores the previous timeout.

## Data boundaries

Photos and weather snapshots are encrypted in D1. Treat the entire database and the frame's local cache as private. Display settings can contain handwritten notes. The [LAN bridge](../native/kiosk/README.md#verify-the-frame) has a separate trust boundary.
