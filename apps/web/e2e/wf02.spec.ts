import AxeBuilder from "@axe-core/playwright";
import type { Browser, Page } from "@playwright/test";

import { expect, test } from "./fixtures";

// WF-02 (#87) through the real website: a dispatcher in company A assigns a synthetic driver and truck to a
// planned load and sees both on the board; a busy or out-of-service truck is shown with its reason and
// refused; sending the same panel twice creates one assignment; company B sees none of it. Company D has the
// synthetic fleet from scripts/seed-synthetic-fleet.sh (S-103 out of service 2027-03-02 08:00-12:00).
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
  test.skip(testInfo.project.name !== "desktop", "WF-02 runs on desktop (desktop first, UX-09)");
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

const origin = () => ({ Origin: new URL(test.info().project.use.baseURL!).origin });

/** A planned load through the WF-01 form route. */
async function plannedLoad(page: Page, reference: string) {
  await page.goto("/dispatch/new");
  const key = await page.locator('input[name="idempotencyKey"]').inputValue();
  const response = await page.request.post("/api/session/orders/create", {
    form: { idempotencyKey: key, reference, pickup: "Synthetic yard", delivery: "Synthetic dock" },
    headers: origin(),
  });
  expect(new URL(response.url()).pathname).toBe("/dispatch");
}

function rowFor(page: Page, reference: string) {
  return page.getByTestId("board-row").filter({ has: page.getByRole("rowheader", { name: reference, exact: true }) });
}

async function openPanel(page: Page, reference: string, start: string, end: string) {
  await page.goto("/dispatch");
  await page.getByRole("link", { name: `Assign resources to ${reference}` }).click();
  await expect(page.getByTestId("assign-panel")).toBeVisible();
  await page.getByLabel("Start").fill(start);
  await page.getByLabel("End").fill(end);
  await page.getByRole("button", { name: "Check availability" }).click();
  await expect(page.getByRole("button", { name: "Save assignment" })).toBeVisible();
}

test("DSP04_dispatcherAssignsADriverAndATruckAndSeesThemOnTheBoard", async ({ browser }) => {
  const reference = `WF2-${run}-1`;
  const page = await signedInWith(browser, DISPATCHER_A, COMPANY_A);
  await plannedLoad(page, reference);
  await openPanel(page, reference, "2027-03-03T10:00", "2027-03-03T14:00");
  await page.getByLabel("Synthetic Driver A").check();
  await page.getByLabel("S-101").check();
  await page.getByRole("button", { name: "Save assignment" }).click();

  await page.waitForURL((url) => url.pathname === "/dispatch");
  await expect(page.getByTestId("assignment-saved")).toBeVisible();
  const row = rowFor(page, reference);
  await expect(row).toContainText("Planned");
  await expect(row.getByTestId("board-assignment")).toContainText("Assigned");
  await expect(row.getByTestId("board-assignment")).toContainText("Driver: Synthetic Driver A");
  await expect(row.getByTestId("board-assignment")).toContainText("Truck: S-101");
  // #89: entered as 10:00-14:00 in Edmonton after Alberta's 2026 change (old rules would say UTC-07:00 in
  // March), shown as 10:00-14:00 with its explicit offset after saving.
  await expect(row.getByTestId("assignment-window")).toHaveText("Mar 3, 10:00–14:00 (UTC-06:00)");
  await page.context().close();
});

test("DSP04_aBusyTruckIsShownWithItsReasonAndAForcedSaveIsRefused", async ({ browser }) => {
  const reference = `WF2-${run}-2`;
  const page = await signedInWith(browser, DISPATCHER_A, COMPANY_A);
  await plannedLoad(page, reference);
  await openPanel(page, reference, "2027-03-03T12:00", "2027-03-03T16:00");
  const busy = page.getByTestId("resource-S-101");
  await expect(busy).toContainText(`Busy: Assigned to WF2-${run}-1`);
  await expect(page.getByLabel("S-101")).toBeDisabled();

  // Sending the busy truck anyway (bypassing the page) is refused by the API with a reason.
  const form = page.locator('form[action="/api/session/assignments/create"]');
  const fields = {
    idempotencyKey: await form.locator('input[name="idempotencyKey"]').inputValue(),
    loadId: await form.locator('input[name="loadId"]').inputValue(),
    start: "2027-03-03T12:00",
    end: "2027-03-03T16:00",
    driverId: await page.getByLabel("Synthetic Driver B").getAttribute("value"),
    truckId: await page.getByLabel("S-101").getAttribute("value"),
  };
  const response = await page.request.post("/api/session/assignments/create", { form: fields as Record<string, string>, headers: origin() });
  expect(new URL(response.url()).searchParams.get("error")).toBe("resource-unavailable");
  await page.goto(response.url());
  await expect(page.getByTestId("assign-error")).toContainText("booked in that window");
  await expect(rowFor(page, reference).getByTestId("board-assignment")).toContainText("Unassigned");
  await page.context().close();
});

test("DSP03_anOutOfServiceTruckIsShownAndCanNotBeChosen", async ({ browser }) => {
  const reference = `WF2-${run}-3`;
  const page = await signedInWith(browser, DISPATCHER_A, COMPANY_A);
  await plannedLoad(page, reference);
  await openPanel(page, reference, "2027-03-02T09:00", "2027-03-02T11:00");
  await expect(page.getByTestId("resource-S-103")).toContainText("Out of service");
  await expect(page.getByLabel("S-103")).toBeDisabled();
  await expect(page.getByLabel("S-102")).toBeEnabled();
  await page.context().close();
});

test("CR14_sendingTheSamePanelTwiceCreatesOneAssignment", async ({ browser }) => {
  const reference = `WF2-${run}-4`;
  const page = await signedInWith(browser, DISPATCHER_A, COMPANY_A);
  await plannedLoad(page, reference);
  await openPanel(page, reference, "2027-03-04T10:00", "2027-03-04T14:00");
  const form = page.locator('form[action="/api/session/assignments/create"]');
  const fields = {
    idempotencyKey: await form.locator('input[name="idempotencyKey"]').inputValue(),
    loadId: await form.locator('input[name="loadId"]').inputValue(),
    start: "2027-03-04T10:00",
    end: "2027-03-04T14:00",
    driverId: (await page.getByLabel("Synthetic Driver C").getAttribute("value"))!,
    truckId: (await page.getByLabel("S-102").getAttribute("value"))!,
  };
  for (let i = 0; i < 2; i++) {
    const response = await page.request.post("/api/session/assignments/create", { form: fields, headers: origin() });
    expect(new URL(response.url()).searchParams.get("assigned")).toBe("1");
  }
  await page.goto("/dispatch");
  await expect(rowFor(page, reference).getByTestId("board-assignment")).toContainText("Truck: S-102");
  // Truck S-102 is booked once: a different load can't take it in that window.
  await plannedLoad(page, `WF2-${run}-5`);
  await openPanel(page, `WF2-${run}-5`, "2027-03-04T11:00", "2027-03-04T12:00");
  await expect(page.getByTestId("resource-S-102")).toContainText(`Assigned to ${reference}`);
  await page.context().close();
});

test("UX03_theAssignmentPanelHasNoSeriousAccessibilityProblems", async ({ browser }) => {
  const page = await signedInWith(browser, DISPATCHER_A, COMPANY_A);
  await openPanel(page, `WF2-${run}-5`, "2027-03-05T10:00", "2027-03-05T14:00");
  const results = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa", "wcag21aa", "wcag22aa"]).analyze();
  const serious = results.violations.filter((v) => v.impact === "serious" || v.impact === "critical");
  expect(serious.map((v) => `${v.id}: ${v.help}`)).toEqual([]);
  await page.context().close();
});

test("SEC06_anotherCompanySeesNoneOfTheAssignments", async ({ browser }) => {
  const page = await signedInWith(browser, USER_B, COMPANY_B);
  await expect(page.getByText(`WF2-${run}-1`)).toHaveCount(0);
  await expect(page.getByText("Synthetic Driver A")).toHaveCount(0);
  await expect(page.getByText("S-101")).toHaveCount(0);
  await page.context().close();
});
