import type { Browser, Page } from "@playwright/test";

import { evidencePath } from "./evidence";
import { expect, test } from "./fixtures";

// #202: an upload updates the page in place while a form is half typed. The form must keep the version it was opened
// with, so another person's change is refused by the API instead of silently undone. Real API commands on SYNTHETIC
// data seeded by e2e/seed-work.mjs (SYN-W218: a pending toll and an open delay). Its own serial file.
const enabled = process.env.E2E_SIGN_IN === "1";
const SIGN_IN_HOST = "oidc.fleetops.test";
const API = process.env.FLEETOPS_API_URL ?? "http://localhost:8080";
const OIDC = process.env.TEST_OIDC_HTTP ?? "http://localhost:4000";
const OWNER = "auth0|e2e-work-owner";
const DISPATCHER = "auth0|e2e-work-dispatcher";
const ACCOUNTING = "auth0|e2e-work-accounting";
const WORK_ORG = "E2E Work Carrier";
const DESKTOP = { width: 1350, height: 950 };

test.describe.configure({ mode: "serial" });
test.beforeEach(({}, testInfo) => {
  test.skip(!enabled, "Needs the test sign-in server, the API and the seeded work (set E2E_SIGN_IN=1)");
  test.skip(testInfo.project.name !== "desktop", "Widths are set inside each test; runs once, in the desktop project");
});

async function signedIn(browser: Browser, subject: string, path: string): Promise<Page> {
  const context = await browser.newContext({
    ignoreHTTPSErrors: true,
    viewport: DESKTOP,
  });
  const page = await context.newPage();
  await page.goto(path);
  await signIn(page, subject);
  const select = page.getByLabel("Organization", { exact: true });
  if (await select.isVisible()) {
    await select.selectOption({ label: WORK_ORG });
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

async function uploadBol(page: Page, name: string) {
  const add = page.getByTestId("documents-add");
  if (!(await add.evaluate((d) => (d as HTMLDetailsElement).open))) await add.locator("summary").click();
  await page.getByLabel("Kind of document").selectOption("bol");
  const buffer = Buffer.from(`%PDF-1.4\n% FleetOps synthetic ${name}\n%%EOF\n`, "ascii");
  await page.locator("#upload-file").setInputFiles({ name, mimeType: "application/pdf", buffer });
  await page.getByRole("button", { name: "Upload", exact: true }).click();
  await expect(page.getByTestId("documents-uploaded")).toBeVisible();
}

test("FIN04_aChargeChangedByAnotherPersonDuringAnUploadIsNeverOverwrittenUnseen", async ({ browser }) => {
  const { loadId } = await loadOf("SYN-W218");
  const page = await signedIn(browser, DISPATCHER, `/charges/${loadId}`);
  const card = page.getByTestId("charge-section").getByTestId("charge").first();
  const chargeId = (await card.getAttribute("data-charge"))!;
  await card.getByText("Change amount…").click();
  await card.getByLabel(/Unit amount/).fill("45.00");

  // Meanwhile accounting corrects the same toll, and the dispatcher uploads a document on the page.
  const path = `/api/v1/loads/${loadId}/charges/${chargeId}`;
  const { charge } = await api(ACCOUNTING, "e2e-work", "GET", path);
  await api(ACCOUNTING, "e2e-work", "PUT", path, {
    type: charge.type,
    quantity: charge.quantity,
    unitAmount: "900.00",
    currency: charge.currency,
    taxable: charge.taxable,
    description: charge.description,
    evidence: null,
    termsVersion: charge.termsVersion,
    expectedVersion: charge.version,
  });
  await uploadBol(page, "bol-w218.pdf");

  // The card shows the latest charge; the form keeps what was typed and the version it was opened with, and says so.
  await expect(card).toContainText("USD 900.00");
  const form = card.locator('form[action="/api/session/charges/update"]');
  await expect(card.getByLabel(/Unit amount/)).toHaveValue("45.00");
  await expect(form.locator('input[name="expectedVersion"]')).toHaveValue(String(charge.version));
  await expect(form.getByTestId("form-version-changed")).toContainText("Someone changed this charge");
  await page.screenshot({ path: evidencePath("charges-edit-conflict-1350.png"), fullPage: true });

  await form.getByRole("button", { name: "Save change", exact: true }).click();
  await expect(page.getByTestId("charge-error")).toContainText("Someone changed this charge while you were looking");
  expect((await api(OWNER, "e2e-work", "GET", path)).charge.unitAmount, "the other person's amount is kept").toBe("900.00");

  // The refused form came back with what was typed, now against the latest version: a deliberate save goes through.
  await expect(card.getByLabel(/Unit amount/)).toHaveValue("45.00");
  await expect(form.getByTestId("form-version-changed")).toHaveCount(0);
  await form.getByRole("button", { name: "Save change", exact: true }).click();
  await expect(page.getByTestId("charges-done")).toContainText("Charge changed");
  await expect(card).toContainText("USD 45.00");
  await page.context().close();
});

test("FIN02_aProblemChangedByAnotherPersonDuringAnUploadIsNeverOverwrittenUnseen", async ({ browser }) => {
  const { loadId } = await loadOf("SYN-W218");
  const page = await signedIn(browser, DISPATCHER, `/problems/${loadId}`);
  const card = page.getByTestId("problem").first();
  const problemId = (await card.getAttribute("data-problem"))!;
  await card.getByText("Change…").click();
  const form = card.locator('form[action="/api/session/problems/update"]');
  await form.getByLabel(/^Summary/).fill("Synthetic: ninety minutes late at delivery");

  // Meanwhile accounting puts billing on hold for the same problem, and the dispatcher uploads a document.
  const list = await api(ACCOUNTING, "e2e-work", "GET", `/api/v1/loads/${loadId}/problems`);
  const current = (Array.isArray(list) ? list : list.items).find((p: { problemId: string }) => p.problemId === problemId);
  await api(ACCOUNTING, "e2e-work", "PUT", `/api/v1/loads/${loadId}/problems/${problemId}`, {
    expectedVersion: current.version,
    priority: "critical",
    billingImpact: "hold",
    responsibleMembershipId: current.responsibleMembershipId,
    summary: current.summary,
    evidenceDocumentId: current.evidenceDocumentId,
  });
  await uploadBol(page, "bol-w218-2.pdf");

  await expect(card.getByTestId("problem-hold")).toBeVisible();
  await expect(form.getByLabel(/^Summary/)).toHaveValue("Synthetic: ninety minutes late at delivery");
  await expect(form.locator('input[name="expectedVersion"]')).toHaveValue(String(current.version));
  await expect(form.getByTestId("form-version-changed")).toContainText("Someone changed this problem");
  await form.getByRole("button", { name: "Save change", exact: true }).click();
  await expect(page.getByTestId("problem-error")).toContainText("Someone else changed this problem");
  await expect(card).toContainText("Critical");
  await expect(card).toContainText("Synthetic: one hour late at delivery");
  await expect(form.getByLabel(/^Summary/)).toHaveValue("Synthetic: ninety minutes late at delivery");
  await page.context().close();
});
