import { defineConfig, devices } from "@playwright/test";

const webUrl = process.env.FLEETOPS_WEB_URL ?? "http://localhost:3000";

export default defineConfig({
  testDir: "./e2e",
  fullyParallel: true,
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 1 : 0,
  // Each CI suite sets its own folders so one run never overwrites another's report or screenshots (PB-01).
  outputDir: process.env.E2E_RESULTS_DIR ?? "test-results",
  reporter: process.env.CI
    ? [["list"], ["html", { open: "never", outputFolder: process.env.E2E_REPORT_DIR ?? "playwright-report" }]]
    : "list",
  use: {
    baseURL: webUrl,
    trace: "retain-on-failure",
    // Optional: point at an installed Chrome when Playwright can't download its own browser.
    launchOptions: process.env.PLAYWRIGHT_CHROME_PATH ? { executablePath: process.env.PLAYWRIGHT_CHROME_PATH } : {},
  },
  projects: [
    { name: "desktop", use: { ...devices["Desktop Chrome"] } },
    { name: "phone", use: { ...devices["Pixel 7"] } },
  ],
  // Starts the built web app unless one is already running. The API is started separately.
  webServer: {
    command: "npm run start",
    url: webUrl,
    // FND-17: the rate-limit step starts its own website with the real thresholds and reuses it.
    reuseExistingServer: !process.env.CI || process.env.E2E_REUSE_SERVER === "1",
    timeout: 60_000,
  },
});
