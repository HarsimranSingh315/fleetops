import type { Browser, Page } from "@playwright/test";

import { evidencePath } from "./evidence";
import { expect, test } from "./fixtures";

// PB-02b.2 problems and billing holds: real API commands on SYNTHETIC problems seeded by e2e/seed-work.mjs
// (SYN-W214: a billing hold the owner set and a delay; SYN-W215: no problem yet). Its own serial file, so a failure
// here never skips other tests. Synthetic data only.
const enabled = process.env.E2E_SIGN_IN === "1";
const SIGN_IN_HOST = "oidc.fleetops.test";
const OWNER = "auth0|e2e-work-owner";
const DISPATCHER = "auth0|e2e-work-dispatcher";
const MANAGER = "auth0|e2e-work-manager";
const WORK_ORG = "E2E Work Carrier";
const DESKTOP = { width: 1350, height: 950 };

test.describe.configure({ mode: "serial" });
test.beforeEach(({}, testInfo) => {
  test.skip(!enabled, "Needs the test sign-in server, the API and the seeded work (set E2E_SIGN_IN=1)");
  test.skip(testInfo.project.name !== "desktop", "Widths are set inside each test; runs once, in the desktop project");
});

async function signedIn(browser: Browser, subject: string, path: string): Promise<Page> {
  const context = await browser.newContext({ ignoreHTTPSErrors: true, viewport: DESKTOP });
  const page = await context.newPage();
  await page.goto(path);
  await expect.poll(() => new URL(page.url()).hostname).toBe(SIGN_IN_HOST);
  await page.fill('input[name="login"]', subject);
  await page.fill('input[name="password"]', "synthetic-test-only");
  await page.click('button[type="submit"]');
  await page.waitForURL((url) => url.host === new URL(test.info().project.use.baseURL!).host);
  const select = page.getByLabel("Organization", { exact: true });
  if (await select.isVisible()) {
    await select.selectOption({ label: WORK_ORG });
    await page.getByRole("button", { name: "Change organization" }).click();
    await page.waitForURL((url) => !url.pathname.startsWith("/api/"));
  }
  await page.goto(path);
  return page;
}

const boardRow = (page: Page, reference: string) =>
  page.getByTestId("board-row").filter({ has: page.getByRole("rowheader", { name: reference, exact: true }) });
const problemCard = (page: Page, type: string) =>
  page.getByTestId("problem").filter({ has: page.locator(".charge-head b").getByText(type, { exact: true }) });

async function openProblems(page: Page, reference: string) {
  await page.goto("/dispatch");
  await boardRow(page, reference).getByTestId("board-problems").click();
  await expect(page.getByRole("heading", { level: 1, name: `Problems · ${reference}` })).toBeVisible();
}

test("FIN02_aLoadWithoutProblemsSaysSoAndDispatchReportsOneThatHoldsBilling", async ({ browser }) => {
  const page = await signedIn(browser, DISPATCHER, "/dispatch");
  await openProblems(page, "SYN-W215");
  await expect(page.getByTestId("problems-empty")).toBeVisible();
  const form = page.getByTestId("new-problem");
  await form.getByText("Report a problem", { exact: true }).click();
  await form.getByLabel("Type").selectOption("breakdown");
  await form.getByLabel("Priority").selectOption("high");
  await form.getByLabel(/^Summary/).fill("Synthetic: reefer unit failed on the way to delivery");
  // The billing impact has no default: without a choice the form isn't sent.
  await form.getByRole("button", { name: "Report problem" }).click();
  await expect(page.getByTestId("problems-done")).toHaveCount(0);
  await form.getByLabel(/Hold billing until this is sorted out/).check();
  await form.getByRole("button", { name: "Report problem" }).click();
  await expect(page.getByTestId("problems-done")).toContainText("Problem reported");
  const card = problemCard(page, "Breakdown");
  await expect(card.getByTestId("problem-hold")).toHaveText("Billing on hold");
  await expect(card.getByTestId("problem-responsible")).toHaveText("You");
  await expect(page.getByTestId("problem-count")).toHaveText("(1 open, 1 holding billing)");
  await page.setViewportSize({ width: 390, height: 844 });
  await page.reload();
  await expect(card).toBeVisible();
  expect(
    await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth),
  ).toBeLessThanOrEqual(0);
  await page.screenshot({ path: evidencePath("problems-390.png"), fullPage: true });
  await page.context().close();
});

test("FIN02_resolvingAProblemKeepsItsBillingHoldUntilItIsReleased", async ({ browser }) => {
  const page = await signedIn(browser, DISPATCHER, "/dispatch");
  await openProblems(page, "SYN-W215");
  const card = problemCard(page, "Breakdown");
  await card.getByText("Resolve…").click();
  await card.getByLabel(/How it was resolved/).fill("Synthetic: unit repaired, load delivered cold");
  await card.getByRole("button", { name: "Resolve problem" }).click();
  await expect(page.getByTestId("problems-done")).toContainText("Problem resolved");
  const resolved = problemCard(page, "Breakdown");
  await expect(resolved).toContainText("Resolved");
  await expect(resolved.getByTestId("problem-hold")).toBeVisible();
  await expect(resolved.getByTestId("problem-closed-hold")).toBeVisible();
  await expect(resolved.getByTestId("problem-resolution")).toContainText("unit repaired");
  // Dispatch can't release holds.
  await expect(resolved.getByText("Release the billing hold…")).toHaveCount(0);
  await page.context().close();
});

test("FIN02_whoeverSetAHoldCantReleaseItAndAManagerReleasesItFromActionRequired", async ({ browser }) => {
  const owner = await signedIn(browser, OWNER, "/dispatch");
  await openProblems(owner, "SYN-W214");
  const dispute = problemCard(owner, "Rate dispute");
  await expect(dispute.getByTestId("problem-own-hold")).toContainText("another owner or manager must release it");
  await expect(dispute.getByText("Release the billing hold…")).toHaveCount(0);
  await owner.screenshot({ path: evidencePath("problems-hold-1350.png"), fullPage: true });
  await owner.context().close();

  const page = await signedIn(browser, MANAGER, "/work?view=all&q=SYN-W214");
  await page
    .getByTestId("work-row")
    .filter({ hasText: "SYN-W214" })
    .filter({ hasText: "Billing hold" })
    .getByRole("link")
    .first()
    .click();
  const section = page.getByTestId("problem-section");
  await expect(section).toBeVisible();
  await expect(section.getByTestId("problem-all-link")).toHaveAttribute("href", /\/problems\//);
  const card = problemCard(page, "Rate dispute");
  await card.getByText("Release the billing hold…").click();
  // The card also has a cancel form with its own Reason field: use the release form's.
  await card
    .locator("details", { hasText: "Release the billing hold" })
    .getByLabel(/^Reason/)
    .fill("Synthetic: customer confirmed the agreed rate in writing");
  await card.getByRole("button", { name: "Release hold" }).click();
  await expect(page.getByTestId("work-done").or(page.getByTestId("problems-done"))).toContainText(
    "Billing hold released",
  );

  await openProblems(page, "SYN-W214");
  const released = problemCard(page, "Rate dispute");
  await expect(released.getByTestId("problem-hold")).toHaveCount(0);
  await released.getByText(/^History/).click();
  await expect(released.getByTestId("problem-history")).toContainText("customer confirmed the agreed rate");
  await page.context().close();
});

test("UX05_aProblemChangedInAnotherTabIsRefusedWithoutUndoingTheOtherChange", async ({ browser }) => {
  const tabA = await signedIn(browser, DISPATCHER, "/dispatch");
  await openProblems(tabA, "SYN-W214");
  const tabB = await tabA.context().newPage();
  await tabB.goto(tabA.url());

  const a = problemCard(tabA, "Delay");
  await a.getByText("Change…").click();
  await a.getByLabel("Priority").selectOption("critical");
  await a.getByRole("button", { name: "Save change" }).click();
  await expect(tabA.getByTestId("problems-done")).toContainText("Problem changed");

  // Tab B still shows the old version: its change is refused, nothing saved, the typed summary kept.
  const b = problemCard(tabB, "Delay");
  await b.getByText("Change…").click();
  await b.getByLabel(/^Summary/).fill("Synthetic: three hours late at delivery");
  await b.getByRole("button", { name: "Save change" }).click();
  const refused = problemCard(tabB, "Delay");
  await expect(refused.getByTestId("problem-error")).toContainText("Someone else changed this problem");
  await expect(refused.getByLabel(/^Summary/)).toHaveValue("Synthetic: three hours late at delivery");
  // The other tab's priority is shown, not undone.
  await expect(refused.getByLabel("Priority")).toHaveValue("critical");
  await refused.getByRole("button", { name: "Save change" }).click();
  await expect(tabB.getByTestId("problems-done")).toContainText("Problem changed");
  await expect(problemCard(tabB, "Delay")).toContainText("three hours late");
  await expect(problemCard(tabB, "Delay")).toContainText("Critical");
  await tabA.context().close();
});
