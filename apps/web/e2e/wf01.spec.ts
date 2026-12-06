import AxeBuilder from "@axe-core/playwright";
import type { Browser, Page } from "@playwright/test";

import { expect, test } from "./fixtures";

// WF-01 (#81) Milestone 1, through the real website: a dispatcher in company A creates a synthetic order
// with its load and stops, and finds it on the board; a user in company B can't see it; resending the
// same form creates one load. Companies D and E are provisioned for this file only (CI). Synthetic data.
const enabled = process.env.E2E_SIGN_IN === "1";
const DISPATCHER_A = "auth0|e2e-wf01-dispatcher";
const USER_B = "auth0|e2e-wf01-other";
const COMPANY_A = "E2E Carrier D";
const COMPANY_B = "E2E Carrier E";
const SIGN_IN_HOST = "oidc.fleetops.test";
const run = Date.now().toString(36).toUpperCase();

test.describe.configure({ mode: "serial" });
test.beforeEach(({}, testInfo) => {
  test.skip(!enabled, "Needs the test sign-in server and the API (set E2E_SIGN_IN=1)");
  test.skip(testInfo.project.name !== "desktop", "WF-01 runs on desktop (desktop first, UX-09)");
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

test("DSP02_dispatcherCreatesAnOrderAndFindsItsLoadWithStopsOnTheBoard", async ({ browser }) => {
  const reference = `E2E-${run}-1`;
  const page = await signedInWith(browser, DISPATCHER_A, COMPANY_A);
  await page.getByRole("link", { name: "New order" }).click();
  await page.waitForURL((url) => url.pathname === "/dispatch/new");
  await page.getByLabel("Order reference").fill(reference);
  await page.getByLabel("1. Pickup location").fill("Synthetic yard, Calgary");
  await page.getByLabel("2. Delivery location").fill("Synthetic dock, Red Deer");
  await page.getByRole("button", { name: "Save order" }).click();

  await page.waitForURL((url) => url.pathname === "/dispatch");
  await expect(page.getByTestId("order-created")).toContainText("Order saved");
  const row = rowFor(page, reference);
  await expect(row).toHaveCount(1);
  await expect(row).toContainText("Planned");
  await expect(row).toContainText("1. Pickup: Synthetic yard, Calgary");
  await expect(row).toContainText("2. Delivery: Synthetic dock, Red Deer");
  await page.context().close();
});

test("CR14_sendingTheSameOrderFormTwiceCreatesOneLoad", async ({ browser }) => {
  const reference = `E2E-${run}-2`;
  const page = await signedInWith(browser, DISPATCHER_A, COMPANY_A);
  await page.goto("/dispatch/new");
  const key = await page.locator('input[name="idempotencyKey"]').inputValue();
  const form = { idempotencyKey: key, reference, pickup: "Synthetic yard", delivery: "Synthetic dock" };
  const headers = { Origin: new URL(test.info().project.use.baseURL!).origin };
  for (let i = 0; i < 2; i++) {
    const response = await page.request.post("/api/session/orders/create", { form, headers });
    expect(new URL(response.url()).pathname).toBe("/dispatch");
  }
  await page.goto("/dispatch");
  await expect(rowFor(page, reference)).toHaveCount(1);
  await page.context().close();
});

test("DSP02_aTakenReferenceIsExplainedAndNothingIsAdded", async ({ browser }) => {
  const page = await signedInWith(browser, DISPATCHER_A, COMPANY_A);
  await page.goto("/dispatch/new");
  await page.getByLabel("Order reference").fill(`e2e-${run}-1`);
  await page.getByLabel("1. Pickup location").fill("Somewhere");
  await page.getByLabel("2. Delivery location").fill("Elsewhere");
  await page.getByRole("button", { name: "Save order" }).click();
  await page.waitForURL((url) => url.pathname === "/dispatch/new");
  await expect(page.getByTestId("new-order-error")).toContainText("already exists");
  await page.context().close();
});

test("SEC06_aUserInAnotherCompanyCannotSeeTheLoad", async ({ browser }) => {
  const page = await signedInWith(browser, USER_B, COMPANY_B);
  await expect(page.getByRole("heading", { level: 1, name: "Dispatch board" })).toBeVisible();
  await expect(page.getByText(`E2E-${run}-1`)).toHaveCount(0);
  await expect(page.getByText(`E2E-${run}-2`)).toHaveCount(0);
  await expect(page.getByText("Synthetic yard, Calgary")).toHaveCount(0);
  await page.context().close();
});

test("UX03_boardWithLoadsAndTheNewOrderFormHaveNoSeriousAccessibilityProblems", async ({ browser }) => {
  const page = await signedInWith(browser, DISPATCHER_A, COMPANY_A);
  for (const path of ["/dispatch", "/dispatch/new"]) {
    await page.goto(path);
    const results = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa", "wcag21aa", "wcag22aa"]).analyze();
    const serious = results.violations.filter((v) => v.impact === "serious" || v.impact === "critical");
    expect(serious.map((v) => `${v.id}: ${v.help}`), path).toEqual([]);
  }
  await page.context().close();
});
