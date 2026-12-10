import AxeBuilder from "@axe-core/playwright";
import type { Browser, Page } from "@playwright/test";

import { expect, test } from "./fixtures";

// WF-03 slice A (#91) through the real website: a dispatcher in company A assigns, dispatches and records the
// stop events of a synthetic load until it is delivered, and sees each step on the board; company B sees none
// of it. Company D has the synthetic fleet seeded in CI. Windows in April 2027 so they don't overlap WF-02's.
const enabled = process.env.E2E_SIGN_IN === "1";
const DISPATCHER_A = "auth0|e2e-wf01-dispatcher";
const USER_B = "auth0|e2e-wf01-other";
const COMPANY_A = "E2E Carrier D";
const COMPANY_B = "E2E Carrier E";
const SIGN_IN_HOST = "oidc.fleetops.test";
const run = Date.now().toString(36).toUpperCase();
const REFERENCE = `WF3-${run}`;

test.describe.configure({ mode: "serial" });
test.beforeEach(({}, testInfo) => {
  test.skip(!enabled, "Needs the test sign-in server and the API (set E2E_SIGN_IN=1)");
  test.skip(testInfo.project.name !== "desktop", "WF-03 runs on desktop (desktop first, UX-09)");
});

async function signedInWith(browser: Browser, subject: string, company: string): Promise<Page> {
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  const page = await context.newPage();
  await page.goto("/dispatch");
  await expect.poll(() => new URL(page.url()).hostname).toBe(SIGN_IN_HOST);
  await page.fill('input[name="login"]', subject);
  await page.fill('input[name="password"]', "synthetic-test-only");
  await page.click('button[type="submit"]');
  await page.waitForURL((url) => url.host === new URL(test.info().project.use.baseURL!).host && url.pathname === "/dispatch");
  await page.getByLabel("Organization").selectOption({ label: company });
  await page.getByRole("button", { name: "Change organization" }).click();
  await page.waitForURL((url) => url.pathname === "/dispatch");
  await expect(page.getByTestId("shell-organization")).toContainText(company);
  return page;
}

function rowFor(page: Page, reference: string) {
  return page.getByTestId("board-row").filter({ has: page.getByRole("rowheader", { name: reference, exact: true }) });
}

async function recordNext(page: Page, label: string, when: string, notice: string) {
  await page.getByRole("link", { name: `${label}: ${REFERENCE}` }).click();
  await expect(page.getByTestId("event-panel")).toBeVisible();
  await page.getByLabel(/When did the/).fill(when);
  await page.getByRole("button", { name: /^Record (arrival|departure)$/ }).click();
  await page.waitForURL((url) => url.pathname === "/dispatch");
  await expect(page.getByTestId("delivery-saved")).toHaveText(notice);
}

test("DSP05_dispatcherDispatchesAndRecordsTheDeliveryStepByStep", async ({ browser }) => {
  const page = await signedInWith(browser, DISPATCHER_A, COMPANY_A);
  // A planned load, assigned through the WF-02 panel.
  await page.goto("/dispatch/new");
  await page.getByLabel("Order reference").fill(REFERENCE);
  await page.getByLabel("1. Pickup location").fill("Synthetic yard, Calgary");
  await page.getByLabel("2. Delivery location").fill("Synthetic dock, Red Deer");
  await page.getByRole("button", { name: "Save order" }).click();
  await page.waitForURL((url) => url.pathname === "/dispatch");
  await page.getByRole("link", { name: `Assign resources to ${REFERENCE}` }).click();
  await page.getByLabel("Start").fill("2027-04-10T10:00");
  await page.getByLabel("End").fill("2027-04-10T14:00");
  await page.getByRole("button", { name: "Check availability" }).click();
  await page.getByLabel("Synthetic Driver A").check();
  await page.getByLabel("S-101").check();
  await page.getByRole("button", { name: "Save assignment" }).click();
  await page.waitForURL((url) => url.pathname === "/dispatch");

  // Dispatch.
  await rowFor(page, REFERENCE).getByRole("button", { name: `Dispatch ${REFERENCE}` }).click();
  await page.waitForURL((url) => url.pathname === "/dispatch");
  await expect(page.getByTestId("delivery-saved")).toHaveText("Load dispatched.");
  await expect(rowFor(page, REFERENCE)).toContainText("Dispatched");

  // Stop events in sequence; the load's status follows.
  await recordNext(page, "Record arrival at stop 1 (pickup)", "2026-12-01T08:00", "Arrival recorded.");
  await expect(rowFor(page, REFERENCE).getByTestId("stop-arrived").first()).toHaveText("Arrived Dec 1, 08:00 (UTC-06:00)");
  await recordNext(page, "Record departure from stop 1 (pickup)", "2026-12-01T09:00", "Departure recorded.");
  await expect(rowFor(page, REFERENCE)).toContainText("In transit");
  await recordNext(page, "Record arrival at stop 2 (delivery)", "2026-12-01T15:00", "Arrival recorded.");
  await recordNext(page, "Record departure from stop 2 (delivery)", "2026-12-01T16:00", "Departure recorded.");
  const row = rowFor(page, REFERENCE);
  await expect(row.locator(".status-badge").first()).toHaveText("Delivered");
  await expect(row.getByTestId("board-next-step")).toHaveText("Delivered");
  await expect(row.getByTestId("stop-departed").last()).toHaveText("Departed Dec 1, 16:00 (UTC-06:00)");
  await page.context().close();
});

test("DSP10_anEventTimeBeforeThePreviousOneIsRefusedWithAReason", async ({ browser }) => {
  const reference = `${REFERENCE}-T`;
  const page = await signedInWith(browser, DISPATCHER_A, COMPANY_A);
  await page.goto("/dispatch/new");
  await page.getByLabel("Order reference").fill(reference);
  await page.getByLabel("1. Pickup location").fill("Synthetic yard");
  await page.getByLabel("2. Delivery location").fill("Synthetic dock");
  await page.getByRole("button", { name: "Save order" }).click();
  await page.waitForURL((url) => url.pathname === "/dispatch");
  await page.getByRole("link", { name: `Assign resources to ${reference}` }).click();
  await page.getByLabel("Start").fill("2027-04-12T10:00");
  await page.getByLabel("End").fill("2027-04-12T14:00");
  await page.getByRole("button", { name: "Check availability" }).click();
  await page.getByLabel("Synthetic Driver B").check();
  await page.getByLabel("S-102").check();
  await page.getByRole("button", { name: "Save assignment" }).click();
  await page.waitForURL((url) => url.pathname === "/dispatch");
  await rowFor(page, reference).getByRole("button", { name: `Dispatch ${reference}` }).click();
  await page.waitForURL((url) => url.pathname === "/dispatch");

  await page.getByRole("link", { name: `Record arrival at stop 1 (pickup): ${reference}` }).click();
  await page.getByLabel(/When did the/).fill("2026-12-02T10:00");
  await page.getByRole("button", { name: "Record arrival" }).click();
  await page.waitForURL((url) => url.pathname === "/dispatch");
  await page.getByRole("link", { name: `Record departure from stop 1 (pickup): ${reference}` }).click();
  await page.getByLabel(/When did the/).fill("2026-12-02T09:00");
  await page.getByRole("button", { name: "Record departure" }).click();
  await expect(page.getByTestId("event-error")).toHaveText("That time is earlier than this load's previous event.");
  await expect(rowFor(page, reference)).toContainText("Dispatched");

  // The panel itself has no serious accessibility problems.
  const results = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa", "wcag21aa", "wcag22aa"]).analyze();
  const serious = results.violations.filter((v) => v.impact === "serious" || v.impact === "critical");
  expect(serious.map((v) => `${v.id}: ${v.help}`)).toEqual([]);
  await page.context().close();
});

test("SEC06_anotherCompanySeesNoneOfTheDeliveryProgress", async ({ browser }) => {
  const page = await signedInWith(browser, USER_B, COMPANY_B);
  await expect(page.getByText(REFERENCE)).toHaveCount(0);
  await expect(page.getByText("Synthetic yard, Calgary")).toHaveCount(0);
  await page.context().close();
});
