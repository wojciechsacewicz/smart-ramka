import { defineConfig, devices } from '@playwright/test';

// Concurrent isolated worktrees can use independent dev server ports.
const port = Number(process.env.RAMKA_E2E_PORT ?? 4173);
const url = `http://127.0.0.1:${port}/ramka/`;

export default defineConfig({
  testDir: './tests/e2e',
  timeout: 30000,
  fullyParallel: true,
  use: { baseURL: url, trace: 'on-first-retry',
    launchOptions: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH
      ? { executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH } : undefined,
  },
  projects: [
    { name: 'frame', use: { ...devices['Desktop Chrome'], viewport: { width: 1280, height: 800 }, deviceScaleFactor: 1 } },
    { name: 'touch', use: { ...devices['Desktop Chrome'], viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true } }
  ],
  webServer: { command: `pnpm exec vite --host 127.0.0.1 --port ${port} --strictPort`, url, reuseExistingServer: !process.env.CI }
});