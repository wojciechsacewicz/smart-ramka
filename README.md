![Smart Ramka](docs/smart-ramka.svg)

**An Apple-inspired photo frame for the BLOW Frameo 79-702.** Smart Ramka brings a StandBy-style clock, a seven-day forecast and handwritten notes to a 1280 × 800 Android touchscreen.

Tap the clock to see the weather, swipe through the hours or pick a day. The forecast closes on its own. Leave a drawing or a quick message for six hours, a day or as long as you like. A paired phone handles albums, cropping and settings.

The backlight follows local sunrise and sunset. A separate sleep schedule lets the display go dark at night.

## Set up a frame

Start with the [deployment guide](docs/deployment.md) to configure your Worker and provision the [Android kiosk](native/kiosk/README.md). Then [pair a phone](docs/frame-setup.md) and choose a language and city. The clock, weather and sleep schedule follow that city.

## Development

Use Node 24 and pnpm 9. Run `pnpm install --frozen-lockfile`, then `pnpm dev`. Open the local address printed by Vite. The browser uses sample weather and clears demo notes on reload.

[Architecture](docs/architecture.md) · [Running the tests](docs/deployment.md#verify-locally)

## Artwork

The three sky backgrounds, holiday light filaments, five note icons and Android launcher icon were generated with Google Nano Banana for Smart Ramka.

## License

Smart Ramka's original code is licensed under [GPL-3.0-only](LICENSE). Intern is distributed under the [SIL Open Font License](public/fonts/OFL.txt). See the [third-party notices](native/kiosk/assets/third-party-notices.txt) for the glass rendering credits.
