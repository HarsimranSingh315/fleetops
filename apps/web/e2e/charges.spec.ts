import { type Browser, type Page, request } from "@playwright/test";

import { evidencePath } from "./evidence";
import { expect, test } from "./fixtures";

// PB-02b.1 corrections (#190, Codex review of 18 Dec 2026): charge lists, recovery of rejected charges, terms that
// change while someone is editing, and the sole-approver exception. Real API commands on SYNTHETIC charges seeded
// by e2e/seed-work.mjs (SYN-W201..W212 in e2e-work, SYN-S301 in e2e-solo). Kept in its own file so a failure here
// never skips the PB-02 tests in work.spec.ts. Synthetic data only.
const enabled = process.env.E2E_SIGN_IN === "1";
const SIGN_IN_HOST = "oidc.fleetops.test";
const API = process.env.FLEETOPS_API_URL ?? "http://localhost:8080";
const OIDC = process.env.TEST_OIDC_HTTP ?? "http://localhost:4000";
const OWNER = "auth0|e2e-work-owner";
const DISPATCHER = "auth0|e2e-work-dispatcher";
const ACCOUNTING = "auth0|e2e-work-accounting";
const SOLO = "auth0|e2e-solo-owner";
const WORK_ORG = "E2E Work Carrier";
const DESKTOP = { width: 1350, height: 950 };

test.describe.configure({ mode: "serial" });
test.beforeEach(({}, testInfo) => {
  test.skip(!enabled, "Needs the test sign-in server, the API and the seeded work (set E2E_SIGN_IN=1)");
  test.skip(testInfo.project.name !== "desktop", "Widths are set inside each test; runs once, in the desktop project");
});

async function signedIn(browser: Browser, subject: string, path: string, organization = WORK_ORG): Promise<Page> {
  const context = await browser.newContext({
    ignoreHTTPSErrors: true,
    viewport: DESKTOP,
  });
  const page = await context.newPage();
  await page.goto(path);
  await signIn(page, subject);
  const select = page.getByLabel("Organization", { exact: true });
  if (await select.isVisible()) {
    await select.selectOption({ label: organization });
    await page.getByRole("button", { name: "Change organization" }).click();
    await page.waitForURL((url) => !url.pathname.startsWith("/api/"));
  }
  await page.goto(path);
  return page;
}

async function signIn(page: Page, subject: string) {
  await expect.poll(() => new URL(page.url()).hostname).toBe(SIGN_IN_HOST);
  await page.fill('input[name="login"]', subject);
  await page.fill('input[name="password"]', "synthetic-test-only");
  await page.click('button[type="submit"]');
  await page.waitForURL((url) => url.host === new URL(test.info().project.use.baseURL!).host);
}

/** The API as a synthetic member, for the changes another person makes meanwhile (terms, policy) and for checks. */
async function api(subject: string, slug: string, method: string, path: string, body?: unknown) {
  const minted = await fetch(`${OIDC}/__test/access-token`, {
    method: "POST",
    body: JSON.stringify({ sub: subject }),
  });
  const token = (await minted.json()).access_token as string;
  const headers: Record<string, string> = {
    Authorization: `Bearer ${token}`,
    Accept: "application/json",
  };
  const me = await (await fetch(`${API}/api/v1/me`, { headers })).json();
  headers["FleetOps-Organization"] = me.memberships.find(
    (m: { organizationSlug: string }) => m.organizationSlug === slug,
  ).organizationId;
  if (method !== "GET") headers["Idempotency-Key"] = crypto.randomUUID();
  if (body !== undefined) headers["Content-Type"] = "application/json";
  const response = await fetch(`${API}${path}`, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  expect(response.ok, `${method} ${path}: ${response.status} ${text.slice(0, 300)}`).toBe(true);
  return text ? JSON.parse(text) : null;
}

async function loadOf(reference: string): Promise<{ loadId: string; orderId: string }> {
  const loads = await api(OWNER, "e2e-work", "GET", "/api/v1/loads");
  return loads.find((l: { orderReference: string }) => l.orderReference === reference);
}

const workRow = (page: Page, load: string) =>
  page.getByTestId("work-row").filter({ hasText: load }).filter({ hasText: "Charges waiting for approval" });
const cards = (page: Page) => page.getByTestId("charge-section").getByTestId("charge");
const boardRow = (page: Page, reference: string) =>
  page.getByTestId("board-row").filter({
    has: page.getByRole("rowheader", { name: reference, exact: true }),
  });

test("FIN01_noChargeIsHiddenWith9_20Or50ChargesOnALoad", async ({ browser }) => {
  const page = await signedIn(browser, ACCOUNTING, "/work?view=all&q=SYN-W201");
  await workRow(page, "SYN-W201").getByRole("link").click();
  await expect(page.getByTestId("charge-count")).toHaveText("(9)");
  await expect(cards(page)).toHaveCount(9);
  await expect(page.getByTestId("charge-show-more")).toHaveCount(0);

  await page.goto("/work?view=all&q=SYN-W203");
  await workRow(page, "SYN-W203").getByRole("link").click();
  await expect(page.getByTestId("charge-count")).toHaveText("(showing 10 of 50)");
  await expect(cards(page)).toHaveCount(10);
  for (let shown = 10; shown < 50; shown += 10) {
    await expect(page.getByTestId("charge-show-more")).toHaveText(`Show 10 more of ${50 - shown}`);
    await page.getByTestId("charge-show-more").click();
    await expect(cards(page)).toHaveCount(shown + 10);
  }
  await expect(page.getByTestId("charge-count")).toHaveText("(50)");
  await expect(page.getByTestId("charge-show-more")).toHaveCount(0);
  // Every toll is there, the first one entered included (newest first, so it is last).
  await expect(cards(page).last()).toContainText("USD 11.00");
  await expect(page.getByTestId("charge-totals")).toContainText("All charges on this load");
  await page.screenshot({ path: evidencePath("charges-50-1350.png") });

  // The load's own charge page pages the same way.
  await page.goto("/work?view=all&q=SYN-W202");
  await workRow(page, "SYN-W202").getByRole("link").click();
  await page.getByTestId("charge-all-link").click();
  await expect(page.getByRole("heading", { level: 1, name: "Charges · SYN-W202" })).toBeVisible();
  await expect(page.getByTestId("charge-count")).toHaveText("(showing 10 of 20)");
  await page.getByTestId("charge-show-more").click();
  await expect(page.getByTestId("charge-count")).toHaveText("(20)");
  await page.setViewportSize({ width: 390, height: 844 });
  await page.reload();
  await expect(cards(page).first()).toBeVisible();
  expect(
    await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth),
  ).toBeLessThanOrEqual(0);
  await page.screenshot({ path: evidencePath("charges-load-390.png") });
  await page.context().close();
});

test("FIN04_openingTheNextChargeKeepsTheSearchAndNeverApprovesIt", async ({ browser }) => {
  const page = await signedIn(browser, ACCOUNTING, "/work?view=all&q=SYN-W20");
  const first = workRow(page, "SYN-W20").first();
  await first.getByRole("link").click();
  const before = new URL(page.url()).searchParams.get("item");
  const heading = (await page.getByTestId("work-panel").getByRole("heading", { level: 2 }).textContent())!.trim();
  const card = cards(page).first();
  await expect(
    card.getByRole("checkbox", {
      name: /Then open the next charge to decide \(SYN-W20\d, Charges waiting for approval\)/,
    }),
  ).toBeChecked();
  await card.getByRole("button", { name: "Approve", exact: true }).click();
  await expect(page.getByTestId("work-done")).toContainText("Charge approved");
  const after = new URL(page.url());
  expect(after.searchParams.get("item")).not.toBe(before);
  expect(after.searchParams.get("q")).toBe("SYN-W20");
  const next = (await page.getByTestId("work-panel").getByRole("heading", { level: 2 }).textContent())!.trim();
  expect(next).not.toBe(heading);
  // The next load's charges are only opened: nothing on it is approved.
  await expect(page.getByTestId("charge-totals")).toContainText("USD 0.00 approved");
  await expect(cards(page).filter({ hasText: "Approved" })).toHaveCount(0);
  await page.context().close();
});

test("FIN04_aRejectedDetentionIsFoundFromTheLoadAndRevisedAfterTermsChanged", async ({ browser }) => {
  const page = await signedIn(browser, ACCOUNTING, "/work?view=all&q=SYN-W211");
  await workRow(page, "SYN-W211").getByRole("link").click();
  const detention = cards(page).filter({ hasText: "Detention" }).first();
  await expect(detention.getByTestId("charge-evidence")).not.toContainText("None attached");
  await detention.getByText("Reject…").click();
  await detention.getByLabel("Reason", { exact: true }).selectOption("not_supported_by_evidence");
  await detention.getByRole("button", { name: "Reject charge", exact: true }).click();
  await expect(page.getByTestId("work-done")).toContainText("Charge rejected");

  // The line haul is approved and the detention rejected: no charge blocker is left in Action Required...
  await page.goto("/work?view=all&q=SYN-W211");
  await expect(workRow(page, "SYN-W211")).toHaveCount(0);
  // ...but the load's charges stay reachable from the dispatch board.
  await page.goto("/dispatch");
  await boardRow(page, "SYN-W211").getByTestId("board-charges").click();
  await expect(page.getByRole("heading", { level: 1, name: "Charges · SYN-W211" })).toBeVisible();
  await expect(page.getByTestId("charge-count")).toHaveText("(2)");
  const rejected = cards(page).filter({ hasText: "Rejected" }).first();
  await expect(rejected).toContainText("Detention");
  await expect(rejected.getByTestId("charge-reason")).toContainText("Not supported by the evidence");
  await rejected.getByText("Revise into a new charge…").click();
  await expect(rejected.getByTestId("charge-terms-version")).toContainText("terms version 1");
  await rejected.getByLabel(/Unit amount/).fill("80.00");

  // Meanwhile, the owner updates the customer's payment terms and amends the order's commercial terms to match.
  const customers = await api(OWNER, "e2e-work", "GET", "/api/v1/customers?q=Recovery");
  const listed = (Array.isArray(customers) ? customers : customers.items).find(
    (c: { legalName: string }) => c.legalName === "Synthetic Recovery Freight Ltd.",
  );
  const profile = await api(OWNER, "e2e-work", "GET", `/api/v1/customers/${listed.customerId}`);
  await api(OWNER, "e2e-work", "PUT", `/api/v1/customers/${listed.customerId}`, {
    ...profile,
    paymentTermsDays: 45,
    version: profile.version,
  });
  const { orderId } = await loadOf("SYN-W211");
  const terms = await api(OWNER, "e2e-work", "GET", `/api/v1/orders/${orderId}/terms`);
  await api(OWNER, "e2e-work", "POST", `/api/v1/orders/${orderId}/terms`, {
    reason: "customer_profile_updated",
    expectedVersion: terms.current.version,
  });

  await rejected.getByRole("button", { name: "Enter revised charge", exact: true }).click();
  await expect(page.getByTestId("charge-error")).toContainText("commercial terms changed");
  const again = cards(page).filter({ hasText: "Rejected" }).first();
  await expect(again.getByTestId("charge-terms-version")).toContainText(`terms version ${terms.current.version + 1}`);
  await expect(again.getByLabel(/Unit amount/)).toHaveValue("80.00");
  await page.screenshot({
    path: evidencePath("charges-stale-terms-1350.png"),
    fullPage: true,
  });
  await again.getByRole("button", { name: "Enter revised charge", exact: true }).click();
  await expect(page.getByTestId("charges-done")).toContainText("Revised charge entered");

  await expect(page.getByTestId("charge-count")).toHaveText("(3)");
  // The original stays rejected (matched on the status tag: the revision's text also says "rejected").
  await expect(cards(page).filter({ has: page.locator(".tag").getByText("Rejected", { exact: true }) })).toHaveCount(1);
  const revision = cards(page).filter({ hasText: "Waiting for approval" }).first();
  await expect(revision).toContainText("USD 160.00");
  await expect(revision).toContainText("revises an earlier rejected charge");
  await page.screenshot({
    path: evidencePath("charges-recovered-1350.png"),
    fullPage: true,
  });
  await page.context().close();
});

test("FIN04_dispatchChangesAndWithdrawsItsOwnTollsAndAccountingVoidsWithAReason", async ({ browser }) => {
  const dispatch = await signedIn(browser, DISPATCHER, "/dispatch");
  await boardRow(dispatch, "SYN-W212").getByTestId("board-charges").click();
  await expect(dispatch.getByRole("heading", { level: 1, name: "Charges · SYN-W212" })).toBeVisible();
  const change = cards(dispatch).filter({ hasText: "USD 41.00" });
  await change.getByText("Change amount…").click();
  await change.getByLabel(/Unit amount/).fill("45.00");
  await change.getByRole("button", { name: "Save change", exact: true }).click();
  await expect(dispatch.getByTestId("charges-done")).toContainText("Charge changed");
  await expect(cards(dispatch).filter({ hasText: "USD 45.00" })).toContainText("Waiting for approval");

  const withdraw = cards(dispatch).filter({ hasText: "USD 42.00" });
  await withdraw.getByText("Withdraw…").click();
  await withdraw.getByLabel(/Reason/).fill("Synthetic: entered twice by mistake");
  await withdraw.getByRole("button", { name: "Withdraw charge", exact: true }).click();
  await expect(dispatch.getByTestId("charges-done")).toContainText("Charge withdrawn");
  await expect(cards(dispatch).filter({ hasText: "USD 42.00" })).toContainText("Withdrawn");
  // Dispatch can't void or approve.
  await expect(dispatch.getByText("Void…")).toHaveCount(0);
  await dispatch.context().close();

  const { loadId } = await loadOf("SYN-W212");
  const page = await signedIn(browser, ACCOUNTING, `/charges/${loadId}`);
  const haul = cards(page).filter({ hasText: "USD 1,800.00" });
  await haul.getByText("Void…").click();
  // The reason is required: the form is not sent without it.
  await haul.getByRole("button", { name: "Void charge", exact: true }).click();
  await expect(haul).toContainText("Approved");
  await haul.getByLabel(/Reason/).fill("Synthetic: load cancelled by the customer");
  await haul.getByRole("button", { name: "Void charge", exact: true }).click();
  await expect(page.getByTestId("charges-done")).toContainText("Charge voided");
  await expect(cards(page).filter({ hasText: "USD 1,800.00" })).toContainText("Voided");
  await page.context().close();
});

test("FIN04_theSoleApproverExceptionIsOffUntilTheOwnerTurnsItOnAndThenNeedsAReason", async ({ browser }) => {
  const policy = await api(SOLO, "e2e-solo", "GET", "/api/v1/billing/policy");
  if (policy.selfApprovalEnabled) {
    await api(SOLO, "e2e-solo", "PUT", "/api/v1/billing/policy", {
      selfApprovalEnabled: false,
      expectedVersion: policy.version,
    });
  }
  const page = await signedIn(browser, SOLO, "/work?view=all&q=SYN-S301", "E2E Solo Carrier");
  await workRow(page, "SYN-S301").getByRole("link").click();
  const card = cards(page).first();
  await expect(card).toContainText("Entered by You");
  await expect(card.getByRole("button", { name: "Approve", exact: true })).toHaveCount(0);

  const current = await api(SOLO, "e2e-solo", "GET", "/api/v1/billing/policy");
  await api(SOLO, "e2e-solo", "PUT", "/api/v1/billing/policy", {
    selfApprovalEnabled: true,
    reason: "Synthetic: one-person carrier",
    expectedVersion: current.version,
  });
  await page.reload();
  const own = cards(page).first();
  const why = own.getByLabel(/Why approve it yourself\?/);
  await expect(why).toBeVisible();
  await own.getByRole("button", { name: "Approve", exact: true }).click();
  // Required: nothing is sent without the explanation.
  await expect(own).toContainText("Waiting for approval");
  await why.fill("Synthetic: I am the only person here who can approve");
  await page.screenshot({
    path: evidencePath("charges-sole-approver-1350.png"),
    fullPage: true,
  });
  await own.getByRole("button", { name: "Approve", exact: true }).click();
  await expect(page.getByTestId("work-done")).toContainText("Charge approved");

  const { loadId } = (await api(SOLO, "e2e-solo", "GET", "/api/v1/loads")).find(
    (l: { orderReference: string }) => l.orderReference === "SYN-S301",
  );
  const list = await api(SOLO, "e2e-solo", "GET", `/api/v1/loads/${loadId}/charges`);
  expect(list.items[0].status).toBe("approved");
  expect(list.items[0].selfApproved).toBe(true);
  await page.context().close();
});

test("UX05_aResentDecisionIsAppliedOnce", async ({ browser }) => {
  const { loadId } = await loadOf("SYN-W201");
  const page = await signedIn(browser, ACCOUNTING, `/charges/${loadId}`);
  const firstId = (await cards(page).first().getAttribute("data-charge"))!;
  const approved = async () => {
    const detail = await api(OWNER, "e2e-work", "GET", `/api/v1/loads/${loadId}/charges/${firstId}`);
    return detail.history.filter((h: { status: string }) => h.status === "approved").length;
  };

  // Approve, then go back and send the same form again: it is applied once.
  const card = page.locator(`[data-charge="${firstId}"]`);
  await card.getByRole("button", { name: "Approve", exact: true }).click();
  await expect(page.getByTestId("charges-done")).toContainText("Charge approved");
  await page.goBack();
  const resent = page.locator(`[data-charge="${firstId}"]`).getByRole("button", { name: "Approve", exact: true });
  if (await resent.isVisible()) {
    await resent.click();
    await expect(page.getByTestId("charges-done").or(page.getByTestId("charge-error"))).toBeVisible();
  }
  expect(await approved()).toBe(1);
  await page.context().close();
});

// ---- Charge management (#94): entering new charges, evidence, possible duplicates (SYN-W213) ----

/** The new-charge form only: the charge cards below have their own Quantity, Unit amount and Reference fields. */
const fresh = (page: Page) => page.getByTestId("new-charge");
async function openNewCharge(page: Page) {
  await fresh(page).getByText("Add a charge", { exact: true }).click();
  await expect(fresh(page).getByLabel("Charge type")).toBeVisible();
}
async function chooseDocument(page: Page, text: string) {
  const value = await fresh(page).locator("#new-document option", { hasText: text }).first().getAttribute("value");
  await fresh(page)
    .getByLabel(/Document already on this load/)
    .selectOption(value!);
}

test("FIN01_dispatchEntersANewTollAndTheLoadTotalsUpdate", async ({ browser }) => {
  const { loadId } = await loadOf("SYN-W213");
  const page = await signedIn(browser, DISPATCHER, `/charges/${loadId}`);
  await expect(page.getByTestId("charge-count")).toHaveText("(0)");
  await openNewCharge(page);
  await expect(page.getByTestId("new-charge-terms")).toContainText("terms version 1");
  await fresh(page).getByLabel("Charge type").selectOption("toll");
  // A toll has no stop: the stop field is not offered.
  await expect(fresh(page).getByLabel(/^Stop/)).toHaveCount(0);
  await fresh(page)
    .getByLabel(/Unit amount/)
    .fill("18.75");
  await fresh(page)
    .getByLabel(/^Reference/)
    .fill("TOLL-551");
  await fresh(page).getByRole("button", { name: "Enter charge" }).click();
  await expect(page.getByTestId("charges-done")).toContainText("Charge entered");
  await expect(page.getByTestId("charge-count")).toHaveText("(1)");
  const toll = cards(page).filter({ has: page.locator(".charge-head b").getByText("Toll", { exact: true }) });
  await expect(toll).toContainText("USD 18.75");
  await expect(toll).toContainText("Waiting for approval");
  await expect(toll.getByTestId("charge-evidence")).toContainText("Reference TOLL-551");
  await expect(page.getByTestId("charge-totals")).toContainText("USD 18.75 waiting");
  await page.context().close();
});

test("FIN01_aLumperOffersOnlyTheLumperReceiptAndAPossibleDuplicateNeedsAReason", async ({ browser }) => {
  const { loadId } = await loadOf("SYN-W213");
  const page = await signedIn(browser, DISPATCHER, `/charges/${loadId}`);
  await openNewCharge(page);
  await fresh(page).getByLabel("Charge type").selectOption("lumper");
  const options = fresh(page).locator("#new-document option");
  await expect(options.filter({ hasText: "Lumper receipt" })).toHaveCount(1);
  await expect(options.filter({ hasText: "Proof of delivery" })).toHaveCount(0);
  await fresh(page).getByLabel(/^Stop/).selectOption({ label: "Delivery: Synthetic DC, Red Deer" });
  await chooseDocument(page, "Lumper receipt");
  await fresh(page)
    .getByLabel(/Unit amount/)
    .fill("120.00");
  await fresh(page).getByRole("button", { name: "Enter charge" }).click();
  await expect(page.getByTestId("charges-done")).toContainText("Charge entered");

  // The same lumper again: refused as a possible duplicate, nothing saved, the match shown, what was typed kept.
  await openNewCharge(page);
  await fresh(page).getByLabel("Charge type").selectOption("lumper");
  await fresh(page).getByLabel(/^Stop/).selectOption({ label: "Delivery: Synthetic DC, Red Deer" });
  await chooseDocument(page, "Lumper receipt");
  await fresh(page)
    .getByLabel(/Unit amount/)
    .fill("120.00");
  await fresh(page).getByRole("button", { name: "Enter charge" }).click();
  await expect(page.getByTestId("new-charge-error")).toContainText("Nothing was saved");
  await expect(page.getByTestId("new-charge-duplicates")).toContainText("Lumper, USD 120.00, waiting for approval");
  await expect(page.getByTestId("charge-count")).toHaveText("(2)");
  await expect(fresh(page).getByLabel("Charge type")).toHaveValue("lumper");
  await expect(fresh(page).getByLabel(/Unit amount/)).toHaveValue("120.00");
  await page.screenshot({ path: evidencePath("charges-duplicate-1350.png"), fullPage: true });
  // Confirming needs the box and a reason; the browser doesn't send it without them.
  await fresh(page).getByRole("button", { name: "Enter charge" }).click();
  await expect(page.getByTestId("new-charge-duplicates")).toBeVisible();
  await fresh(page)
    .getByLabel(/This is a separate charge/)
    .check();
  await fresh(page)
    .getByLabel(/Why it isn't a duplicate/)
    .fill("Synthetic: a second crew unloaded the extra pallets");
  await fresh(page).getByRole("button", { name: "Enter charge" }).click();
  await expect(page.getByTestId("charges-done")).toContainText("Charge entered");
  await expect(page.getByTestId("charge-count")).toHaveText("(3)");
  // Matched on the card's type heading: other cards' evidence drop-downs also list "Lumper receipt".
  await expect(
    cards(page).filter({ has: page.locator(".charge-head b").getByText("Lumper", { exact: true }) }),
  ).toHaveCount(2);
  await page.context().close();
});

test("FIN01_aDetentionTakesItsPeriodFromTheRecordedStopTimes", async ({ browser }) => {
  const { loadId } = await loadOf("SYN-W213");
  const page = await signedIn(browser, DISPATCHER, `/charges/${loadId}`);
  await openNewCharge(page);
  await fresh(page).getByLabel("Charge type").selectOption("detention");
  await fresh(page).getByLabel(/^Stop/).selectOption({ label: "Delivery: Synthetic DC, Red Deer" });
  await expect(fresh(page).getByLabel(/Use the recorded time at this stop/)).toBeChecked();
  await fresh(page).getByLabel("Quantity").fill("2");
  await fresh(page)
    .getByLabel(/Unit amount/)
    .fill("75.00");
  await page.setViewportSize({ width: 390, height: 844 });
  expect(
    await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth),
  ).toBeLessThanOrEqual(0);
  await page.screenshot({ path: evidencePath("charges-new-390.png"), fullPage: true });
  await fresh(page).getByRole("button", { name: "Enter charge" }).click();
  await expect(page.getByTestId("charges-done")).toContainText("Charge entered");
  const detention = cards(page).filter({ has: page.locator(".charge-head b").getByText("Detention", { exact: true }) });
  await expect(detention).toContainText("USD 150.00");
  await expect(detention.getByTestId("charge-evidence")).toContainText(/UTC to .* UTC/);
  await page.context().close();
});

test("FIN01_aChargeRejectedForItsEvidenceIsRevisedWithAnotherDocument", async ({ browser }) => {
  const { loadId } = await loadOf("SYN-W213");
  const page = await signedIn(browser, ACCOUNTING, `/charges/${loadId}`);
  const toll = cards(page).filter({ hasText: "TOLL-551" });
  await toll.getByText("Reject…").click();
  await toll.getByLabel("Reason", { exact: true }).selectOption("not_supported_by_evidence");
  await toll.getByRole("button", { name: "Reject charge", exact: true }).click();
  await expect(page.getByTestId("charges-done")).toContainText("Charge rejected");

  const rejected = cards(page)
    .filter({ hasText: "TOLL-551" })
    .filter({ has: page.locator(".tag").getByText("Rejected", { exact: true }) });
  await rejected.getByText("Revise into a new charge…").click();
  const evidence = rejected.getByTestId("charge-evidence-fields");
  const pod = await evidence.locator("option", { hasText: "Proof of delivery" }).first().getAttribute("value");
  await evidence.getByLabel("Evidence document").selectOption(pod!);
  await rejected.getByRole("button", { name: "Enter revised charge", exact: true }).click();
  await expect(page.getByTestId("charges-done")).toContainText("Revised charge entered");
  const revision = cards(page).filter({ hasText: "revises an earlier rejected charge" });
  await expect(revision).toContainText("Waiting for approval");
  await expect(revision.getByTestId("charge-evidence")).toContainText("Download the evidence document");
  await expect(revision.getByTestId("charge-evidence")).toContainText("Reference TOLL-551");
  await page.context().close();
});

// ---- Refused forms stay with their own load and tab; sessions (#191 review, #190 follow-up) ----

const ACCOUNTING_3 = "auth0|e2e-work-accounting-3"; // only these session tests use it

/** Enter a toll with a reference on the load's charge page (in this tab). */
async function enterToll(page: Page, unit: string, reference: string) {
  await openNewCharge(page);
  await fresh(page).getByLabel("Charge type").selectOption("toll");
  await fresh(page)
    .getByLabel(/Unit amount/)
    .fill(unit);
  await fresh(page)
    .getByLabel(/^Reference/)
    .fill(reference);
  await fresh(page).getByRole("button", { name: "Enter charge" }).click();
}

test("UX05_refusedFormsInTwoTabsNeverFillEachOtherAndASuccessfulRetryClearsThem", async ({ browser }) => {
  const [a, b] = await Promise.all([loadOf("SYN-W201"), loadOf("SYN-W202")]);
  const tabA = await signedIn(browser, DISPATCHER, `/charges/${a.loadId}`);
  const tabB = await tabA.context().newPage();
  await tabB.goto(`/charges/${b.loadId}`);

  // Tab A: a toll, then the same toll again (same reference): refused as a possible duplicate, typed values kept.
  await enterToll(tabA, "11.11", "TAB-A-1");
  await expect(tabA.getByTestId("charges-done")).toContainText("Charge entered");
  await enterToll(tabA, "11.11", "TAB-A-1");
  await expect(tabA.getByTestId("new-charge-error")).toContainText("Nothing was saved");
  const refusedA = tabA.url();

  // Tab B, another load, refused the same way with other values.
  await enterToll(tabB, "22.22", "TAB-B-1");
  await expect(tabB.getByTestId("charges-done")).toContainText("Charge entered");
  await enterToll(tabB, "22.22", "TAB-B-1");
  await expect(tabB.getByTestId("new-charge-error")).toContainText("Nothing was saved");

  // Reloading tab A after tab B's refusal still shows tab A's own values, never tab B's.
  await tabA.reload();
  await expect(fresh(tabA).getByLabel(/Unit amount/)).toHaveValue("11.11");
  await expect(fresh(tabA).getByLabel(/^Reference/)).toHaveValue("TAB-A-1");
  await expect(fresh(tabB).getByLabel(/Unit amount/)).toHaveValue("22.22");
  // Another load's URL with tab A's refusal token restores nothing (the values belong to load A).
  const token = new URL(refusedA).searchParams.get("kept")!;
  await tabB.goto(`/charges/${b.loadId}?error=possible-duplicate&form=propose&kept=${token}#new-charge`);
  await expect(fresh(tabB).getByLabel(/Unit amount/)).toHaveValue("");

  // Tab A confirms with a reason: saved once; the refusal's kept values are gone afterwards.
  await fresh(tabA)
    .getByLabel(/This is a separate charge/)
    .check();
  await fresh(tabA)
    .getByLabel(/Why it isn't a duplicate/)
    .fill("Synthetic: second toll on the return trip");
  await fresh(tabA).getByRole("button", { name: "Enter charge" }).click();
  await expect(tabA.getByTestId("charges-done")).toContainText("Charge entered");
  await expect(cards(tabA).filter({ hasText: "TAB-A-1" })).toHaveCount(2);
  await tabA.goto(refusedA);
  await expect(fresh(tabA).getByLabel(/Unit amount/)).toHaveValue("");
  await tabA.context().close();
});

test("UX05_aSessionEndedOnTheServerSavesNothingFromAnOpenPage", async ({ browser }) => {
  const { loadId } = await loadOf("SYN-W202");
  const page = await signedIn(browser, ACCOUNTING_3, `/charges/${loadId}`);
  const firstId = (await cards(page).first().getAttribute("data-charge"))!;
  const approvals = async () =>
    (await api(OWNER, "e2e-work", "GET", `/api/v1/loads/${loadId}/charges/${firstId}`)).history.filter(
      (h: { status: string }) => h.status === "approved",
    ).length;

  // The same person signs out on every device from another browser: every FleetOps session of theirs ends.
  const other = await signedIn(browser, ACCOUNTING_3, "/account");
  await other.getByRole("button", { name: "Sign out on every device" }).click();
  await other.waitForURL((url) => !url.pathname.startsWith("/account"));
  await other.context().close();

  // The first page is still open with the old cookie: its decision is refused and nothing is saved.
  await cards(page).first().getByRole("button", { name: "Approve", exact: true }).click();
  await page.waitForLoadState();
  expect(await approvals(), `nothing is approved with an ended session (landed on ${page.url()})`).toBe(0);
  await expect(page.getByTestId("charges-done")).toHaveCount(0);
  await page.context().close();
});

// #195 review (29 Dec 2026): an upload updates the page in place and keeps what was typed. Terms that changed meanwhile
// must be shown, never adopted silently: 150.00 typed in CAD must not become USD 150.00 (SYN-W217, its own customer).
test("FIN04_termsChangedDuringAnUploadAreShownAndNeverAdoptedByThemselves", async ({ browser }) => {
  const { loadId, orderId } = await loadOf("SYN-W217");
  /** Another person changes the customer's profile and then the order's terms. */
  const amendTerms = async (change: Record<string, unknown>) => {
    const customers = await api(OWNER, "e2e-work", "GET", "/api/v1/customers?q=Border");
    const { customerId } = (Array.isArray(customers) ? customers : customers.items).find(
      (c: { legalName: string }) => c.legalName === "Synthetic Border Produce Ltd.",
    );
    const profile = await api(OWNER, "e2e-work", "GET", `/api/v1/customers/${customerId}`);
    await api(OWNER, "e2e-work", "PUT", `/api/v1/customers/${customerId}`, { ...profile, ...change, version: profile.version });
    const terms = await api(OWNER, "e2e-work", "GET", `/api/v1/orders/${orderId}/terms`);
    await api(OWNER, "e2e-work", "POST", `/api/v1/orders/${orderId}/terms`, {
      reason: "customer_profile_updated",
      expectedVersion: terms.current.version,
    });
  };
  const uploadBol = async (page: Page, name: string) => {
    const before = new URL(page.url()).searchParams.get("uploaded");
    const add = page.getByTestId("documents-add");
    if (!(await add.evaluate((d) => (d as HTMLDetailsElement).open))) await add.locator("summary").click();
    await page.getByLabel("Kind of document").selectOption("bol");
    const buffer = Buffer.from(`%PDF-1.4\n% FleetOps synthetic ${name}\n%%EOF\n`, "ascii");
    await page.locator("#upload-file").setInputFiles({ name, mimeType: "application/pdf", buffer });
    await page.getByRole("button", { name: "Upload", exact: true }).click();
    await expect(page.getByTestId("documents-uploaded")).toBeVisible();
    await expect.poll(() => new URL(page.url()).searchParams.get("uploaded")).not.toBe(before);
  };

  const page = await signedIn(browser, DISPATCHER, `/charges/${loadId}`);
  await openNewCharge(page);
  await fresh(page).getByLabel("Charge type").selectOption("toll");
  await fresh(page).getByLabel(/Unit amount \(CAD/).fill("150.00");
  const changed = fresh(page).getByTestId("new-charge-terms-changed");

  // 1. The billing currency changes to USD while the dispatcher uploads a document.
  await amendTerms({ billingCurrency: "USD" });
  await uploadBol(page, "bol-w217.pdf");
  await expect(changed).toContainText("version 1 is now version 2");
  await expect(changed).toContainText("changed from CAD to USD");
  // The form still says what it was opened with: nothing was adopted.
  await expect(fresh(page).getByLabel(/Unit amount \(CAD/)).toHaveValue("150.00");
  await expect(fresh(page).locator('input[name="termsVersion"]')).toHaveValue("1");
  await expect(fresh(page).locator('input[name="currency"]')).toHaveValue("CAD");
  await page.screenshot({ path: evidencePath("charges-terms-changed-upload-1350.png"), fullPage: true });

  // 2. Entered anyway, the API refuses it and nothing is saved. The refused form says the currency is another one now.
  await fresh(page).getByRole("button", { name: "Enter charge" }).click();
  await expect(fresh(page).getByTestId("new-charge-error")).toContainText("commercial terms changed");
  await expect(page.getByTestId("charge-count")).toHaveText("(0)");
  await expect(fresh(page).getByLabel(/Unit amount \(USD/)).toHaveValue("150.00");
  await expect(fresh(page).getByTestId("new-charge-currency-changed")).toContainText("started in CAD");

  // 3. The terms change again during another upload. This time the dispatcher checks the amount and uses the new terms.
  await amendTerms({ paymentTermsDays: 45 });
  await uploadBol(page, "bol-w217-2.pdf");
  await expect(changed).toContainText("version 2 is now version 3");
  await expect(changed).not.toContainText("currency");
  await fresh(page).getByRole("button", { name: "Use terms version 3 (USD)" }).click();
  await expect(changed).toHaveCount(0);
  await expect(fresh(page).getByLabel(/Unit amount \(USD/)).toBeFocused();
  await fresh(page).getByLabel(/Unit amount/).fill("110.00");
  await fresh(page).getByRole("button", { name: "Enter charge" }).click();
  await expect(page.getByTestId("charges-done")).toContainText("Charge entered");
  await expect(page.getByTestId("charge-count")).toHaveText("(1)");
  await expect(cards(page).first()).toContainText("USD 110.00");
  await page.context().close();
});

// #190 diagnosis (CI 50589261167): after Playwright's clearCookies() the context listed no cookies, yet Chromium still
// sent __fleetops_session with the next request, which is why the earlier approval went through. So the proof is made
// without the browser: the same decision form, sent from a fresh client that has no cookies at all.
test("UX05_aDecisionSentWithoutASessionCookieSavesNothing", async ({ browser }) => {
  const { loadId } = await loadOf("SYN-W202");
  const page = await signedIn(browser, ACCOUNTING_3, `/charges/${loadId}`);
  const card = cards(page).first();
  const firstId = (await card.getAttribute("data-charge"))!;
  const form = card.locator('form[action="/api/session/charges/approve"]');
  const fields: Record<string, string> = {};
  for (const input of await form.locator('input[type="hidden"]').all()) {
    fields[(await input.getAttribute("name"))!] = (await input.getAttribute("value")) ?? "";
  }
  await page.context().close();
  const baseURL = test.info().project.use.baseURL!;
  const anonymous = await request.newContext({ baseURL, ignoreHTTPSErrors: true });
  const response = await anonymous.post("/api/session/charges/approve", {
    form: fields,
    headers: { Origin: new URL(baseURL).origin },
    maxRedirects: 0,
  });
  expect(response.status(), "redirected, not saved").toBe(303);
  expect(response.headers()["location"]).toContain("/auth/login");
  const after = await api(OWNER, "e2e-work", "GET", `/api/v1/loads/${loadId}/charges/${firstId}`);
  expect(after.charge.status, "nothing is saved without a session").toBe("proposed");
  await anonymous.dispose();
});
