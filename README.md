![Smart Ramka](docs/smart-ramka.svg)

**An Apple-inspired, local-only photo frame for the BLOW Frameo 79-702.** Smart Ramka brings a StandBy-style clock, a seven-day forecast and handwritten notes to a 1280 × 800 Android touchscreen. No cloud backend, no account.

I wanted a frame at home that felt as calm as StandBy on an iPhone, so I replaced the stock Frameo app with my own. Tap the clock to see the weather, swipe through the hours or pick a day. The forecast closes on its own. Leave a drawing or a quick message for six hours, a day or for good. The backlight follows local sunrise and sunset, and a sleep schedule turns the screen off at night.

Photos, settings and notes stay on the frame. A phone on the same Wi-Fi manages albums, cropping, settings and backups through a panel the frame serves itself. Forecasts come straight from [Open-Meteo](https://open-meteo.com/).

## Get started

| I want to | Go to |
| --- | --- |
| Build and install the app on a frame | [Build and install](docs/deployment.md) |
| Use the frame and connect a phone | [Using the frame](docs/frame-setup.md) |
| Understand how it works | [Architecture](docs/architecture.md) |
| Move off an old Cloudflare Worker setup | [One-time migration](docs/migration.md) |

To work on the UI without hardware, use Node 26 and pnpm 9:

```sh
pnpm install --frozen-lockfile
pnpm dev
```

Open the address Vite prints. The browser preview uses sample weather and keeps demo notes only until reload. See [Verify locally](docs/deployment.md#verify-locally) for the full test suite.

## Where the code lives

| Folder | What it is |
| --- | --- |
| [android/](android/README.md) | The frame app: Java on Android Canvas, local storage, phone panel server |
| [phone/](phone/) | The phone panel, bundled into the APK and served over Wi-Fi |
| [web/](web/) | Browser preview of the frame (React + Vite) |
| [shared/](shared/) | Settings schema and photo limits used by more than one surface |
| [scripts/](scripts/) | One-time migration tool and CI helpers |
| [tests/](tests/) | Vitest unit tests and Playwright end-to-end tests |

## Limitations

- Tested on one device: the BLOW Frameo 79-702 on Android 6.0.1. Other frames may need layout or permission changes.
- The phone panel uses plain HTTP on your local network. Use it only on a private, trusted Wi-Fi network.
- No remote access. The phone must be on the same Wi-Fi as the frame.
- Backups are unencrypted ZIP files with your photos, notes and location.
- There is no prebuilt APK. You build and sign it yourself.
- English and Polish only.

## License

Smart Ramka's original code is licensed under [GPL-3.0-only](LICENSE). Intern is distributed under the [SIL Open Font License](web/public/fonts/OFL.txt). See the [third-party notices](android/assets/third-party-notices.txt) for glass rendering and ZXing Core credits.
