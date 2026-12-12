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
  // #95: the time is filled in (now, by FleetOps); the test types an earlier time over it.
  await expect(page.getByLabel(/When did the/)).toHaveValue(/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/);
  await page.getByLabel(/When did the/).fill(when);
  await page.getByRole("button", { name: /^Record (arrival|departure)$/ }).click();
  await page.waitForURL((url) => url.pathname === "/dispatch");
  await expect(page.getByTestId("delivery-saved")).toContainText(notice);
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
  // #95: the assignment window is in April 2027, so this time is saved with a warning.
  await expect(page.getByTestId("outside-window-warning")).toContainText("outside the driver and truck assignment window");
  await expect(rowFor(page, REFERENCE).getByTestId("stop-arrived").first()).toHaveText(
    "Arrived Dec 1, 08:00 (UTC-06:00) (outside the assignment window)",
  );
  await recordNext(page, "Record departure from stop 1 (pickup)", "2026-12-01T09:00", "Departure recorded.");
  await expect(rowFor(page, REFERENCE)).toContainText("In transit");
  await recordNext(page, "Record arrival at stop 2 (delivery)", "2026-12-01T15:00", "Arrival recorded.");
  await recordNext(page, "Record departure from stop 2 (delivery)", "2026-12-01T16:00", "Departure recorded.");
  const row = rowFor(page, REFERENCE);
  await expect(row.locator(".status-badge").first()).toHaveText("Delivered");
  // WF-03 slice B: a delivered load asks for its proof of delivery.
  await expect(row.getByTestId("pod-status")).toContainText("POD missing");
  await expect(row.getByTestId("stop-departed").last()).toHaveText(
    "Departed Dec 1, 16:00 (UTC-06:00) (outside the assignment window)",
  );
  // #95: after delivery the board says the driver and truck stay booked until the window ends (rule open, #94).
  await expect(row.getByTestId("board-assignment").locator(".status-badge")).toHaveText("Booking held");
  await expect(row.getByTestId("assignment-held")).toHaveText(
    "Delivered. Driver and truck stay booked until Apr 10, 14:00 (UTC-06:00).",
  );
  await page.context().close();
});

// WF-03 slice B (#91): proof of delivery on the load delivered above. Synthetic files, made here.
const SYNTHETIC_PDF = Buffer.from("%PDF-1.4\n% FleetOps synthetic proof of delivery\n%%EOF\n", "ascii");
const SYNTHETIC_PNG = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 0x0d, 0x49, 0x48, 0x44, 0x52]);

async function uploadPod(page: Page, label: string, file: { name: string; mimeType: string; buffer: Buffer }) {
  await rowFor(page, REFERENCE).getByRole("link", { name: `${label} for ${REFERENCE}` }).click();
  await expect(page.getByTestId("pod-panel")).toBeVisible();
  await page.getByLabel("Signed POD or delivery receipt").setInputFiles(file);
  await page.getByRole("button", { name: "Upload POD" }).click();
  await page.waitForURL((url) => url.pathname === "/dispatch");
}

test("DOC04_dispatcherAddsAPodDownloadsItAndAddsANewVersion", async ({ browser }) => {
  const page = await signedInWith(browser, DISPATCHER_A, COMPANY_A);
  await uploadPod(page, "Add proof of delivery", { name: "pod-1001.pdf", mimeType: "application/pdf", buffer: SYNTHETIC_PDF });
  await expect(page.getByTestId("delivery-saved")).toHaveText("Proof of delivery saved. It passed the virus scan.");
  const row = rowFor(page, REFERENCE);
  await expect(row.getByTestId("pod-status")).toContainText("POD received");
  await expect(row.getByTestId("pod-details")).toContainText("Version 1, PDF, 1 KB, uploaded");
  await expect(row.getByTestId("pod-details")).toContainText("(UTC-06:00)");

  // The download is the same file, as an attachment.
  const [download] = await Promise.all([
    page.waitForEvent("download"),
    row.getByRole("link", { name: `Download the POD for ${REFERENCE}` }).click(),
  ]);
  expect(download.suggestedFilename()).toBe("pod-1001.pdf");
  const saved = await download.path();
  const { readFile } = await import("node:fs/promises");
  expect(Buffer.compare(await readFile(saved), SYNTHETIC_PDF)).toBe(0);

  // A new file becomes version 2; the type comes from the content, not the name.
  await uploadPod(page, "Add a new POD version", { name: "photo.pdf", mimeType: "application/pdf", buffer: SYNTHETIC_PNG });
  await expect(rowFor(page, REFERENCE).getByTestId("pod-details")).toContainText("Version 2, PNG");
  await page.context().close();
});

test("DOC02_theEicarTestFileIsBlockedByTheVirusScan", async ({ browser }) => {
  const page = await signedInWith(browser, DISPATCHER_A, COMPANY_A);
  // The standard anti-virus test file (harmless), put together here so the repository doesn't contain it.
  const eicar = ["X5O!P%@AP[4\\PZX54(P^)7CC)7}$", "EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*"].join("");
  await uploadPod(page, "Add a new POD version", { name: "pod.pdf", mimeType: "application/pdf", buffer: Buffer.from(eicar, "ascii") });
  await expect(page.getByTestId("pod-error")).toHaveText(
    "The virus scan blocked this file. It wasn't saved. Ask the sender for a clean copy.",
  );
  // Nothing new was saved.
  await page.goto("/dispatch");
  await expect(rowFor(page, REFERENCE).getByTestId("pod-details")).toContainText("Version 2, PNG");
  // The panel has no serious accessibility problems.
  await rowFor(page, REFERENCE).getByRole("link", { name: `Add a new POD version for ${REFERENCE}` }).click();
  const results = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa", "wcag21aa", "wcag22aa"]).analyze();
  const serious = results.violations.filter((v) => v.impact === "serious" || v.impact === "critical");
  expect(serious.map((v) => `${v.id}: ${v.help}`)).toEqual([]);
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

// #108: two tabs (or two dispatchers) submit the same final departure; the stale one gets a clear message.
test("DSP10_aStaleTabSubmittingTheSameFinalDepartureGetsAClearMessage", async ({ browser }) => {
  const reference = `${REFERENCE}-S`;
  const first = await signedInWith(browser, DISPATCHER_A, COMPANY_A);
  await first.goto("/dispatch/new");
  await first.getByLabel("Order reference").fill(reference);
  await first.getByLabel("1. Pickup location").fill("Synthetic yard");
  await first.getByLabel("2. Delivery location").fill("Synthetic dock");
  await first.getByRole("button", { name: "Save order" }).click();
  await first.waitForURL((url) => url.pathname === "/dispatch");
  await first.getByRole("link", { name: `Assign resources to ${reference}` }).click();
  await first.getByLabel("Start").fill("2027-04-14T10:00");
  await first.getByLabel("End").fill("2027-04-14T14:00");
  await first.getByRole("button", { name: "Check availability" }).click();
  await first.getByLabel("Synthetic Driver A").check();
  await first.getByLabel("S-101").check();
  await first.getByRole("button", { name: "Save assignment" }).click();
  await first.waitForURL((url) => url.pathname === "/dispatch");
  await rowFor(first, reference).getByRole("button", { name: `Dispatch ${reference}` }).click();
  await first.waitForURL((url) => url.pathname === "/dispatch");
  const steps: [string, string][] = [
    ["Record arrival at stop 1 (pickup)", "2026-12-03T08:00"],
    ["Record departure from stop 1 (pickup)", "2026-12-03T09:00"],
    ["Record arrival at stop 2 (delivery)", "2026-12-03T12:00"],
  ];
  for (const [label, when] of steps) {
    await first.getByRole("link", { name: `${label}: ${reference}` }).click();
    await first.getByLabel(/When did the/).fill(when);
    await first.getByRole("button", { name: /^Record (arrival|departure)$/ }).click();
    await first.waitForURL((url) => url.pathname === "/dispatch");
  }

  // Both tabs open the same final step.
  const second = await signedInWith(browser, DISPATCHER_A, COMPANY_A);
  for (const page of [first, second]) {
    await page.goto("/dispatch");
    await page.getByRole("link", { name: `Record departure from stop 2 (delivery): ${reference}` }).click();
    await page.getByLabel(/When did the/).fill("2026-12-03T13:00");
  }
  await first.getByRole("button", { name: "Record departure" }).click();
  await first.waitForURL((url) => url.pathname === "/dispatch");
  await expect(first.getByTestId("delivery-saved")).toContainText("Departure recorded.");

  await second.getByRole("button", { name: "Record departure" }).click();
  await second.waitForURL((url) => url.pathname === "/dispatch");
  await expect(second.getByTestId("delivery-error")).toHaveText("This load's status changed. Check the board.");

  // After a reload both see the same thing: delivered, one departure from stop 2.
  for (const page of [first, second]) {
    await page.goto("/dispatch");
    const row = rowFor(page, reference);
    await expect(row.locator(".status-badge").first()).toHaveText("Delivered");
    await expect(row.getByTestId("stop-departed")).toHaveCount(2);
    await expect(row.getByTestId("stop-departed").last()).toContainText("Departed Dec 3, 13:00 (UTC-06:00)");
  }
  await first.context().close();
  await second.context().close();
});

test("SEC06_anotherCompanySeesNoneOfTheDeliveryProgress", async ({ browser }) => {
  const page = await signedInWith(browser, USER_B, COMPANY_B);
  await expect(page.getByText(REFERENCE)).toHaveCount(0);
  await expect(page.getByText("Synthetic yard, Calgary")).toHaveCount(0);
  await page.context().close();
});
