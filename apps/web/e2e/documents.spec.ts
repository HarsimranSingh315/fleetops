import type { Browser, Page } from "@playwright/test";

import { evidencePath } from "./evidence";
import { expect, test } from "./fixtures";

// PB-02b.3 documents and evidence: real uploads through the API's scan of SYNTHETIC files to SYN-W216 (a delivered
// load seeded by e2e/seed-work.mjs with no documents). Its own serial file. Synthetic data only.
const enabled = process.env.E2E_SIGN_IN === "1";
const SIGN_IN_HOST = "oidc.fleetops.test";
const DISPATCHER = "auth0|e2e-work-dispatcher";
const ACCOUNTING = "auth0|e2e-work-accounting";
const MANAGER = "auth0|e2e-work-manager";
const WORK_ORG = "E2E Work Carrier";
const DESKTOP = { width: 1350, height: 950 };
const PDF = (label: string) => Buffer.from(`%PDF-1.4\n% FleetOps synthetic ${label}\n%%EOF\n`, "ascii");
// The standard antivirus test string (harmless by design), split so the source file itself isn't flagged.
const EICAR = Buffer.from(
  ["X5O!P%@AP[4\\PZX54(P^)7CC)7}$", "EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*"].join(""),
  "ascii",
);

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

/** Opens a page of SYN-W216 from the dispatch board ("Charges" or "Problems"). */
async function openW216(page: Page, which: "charges" | "problems") {
  await page.goto("/dispatch");
  const row = page
    .getByTestId("board-row")
    .filter({ has: page.getByRole("rowheader", { name: "SYN-W216", exact: true }) });
  await row.getByTestId(which === "charges" ? "board-charges" : "board-problems").click();
  await expect(page.getByTestId("documents-section")).toBeVisible();
}

const docs = (page: Page) => page.getByTestId("documents-section");
const group = (page: Page, type: string) => docs(page).locator(`[data-testid="document-group"][data-type="${type}"]`);
async function openUpload(page: Page) {
  const add = docs(page).getByTestId("documents-add");
  if (!(await add.evaluate((d) => (d as HTMLDetailsElement).open))) await add.locator("summary").click();
  await expect(page.getByLabel("Kind of document")).toBeVisible();
}
async function chooseFile(page: Page, name: string, buffer: Buffer, mimeType = "application/pdf") {
  await page.locator("#upload-file").setInputFiles({ name, mimeType, buffer });
}

test("DOC07_dispatchDropsAReceiptOnTheChargesPageAndItIsChosenAsEvidence", async ({ browser }) => {
  const page = await signedIn(browser, DISPATCHER, "/dispatch");
  await openW216(page, "charges");
  await expect(docs(page).getByTestId("documents-empty")).toBeVisible();
  await openUpload(page);
  await page.getByLabel("Kind of document").selectOption("lumper_receipt");
  // Drag and drop: a real drop event carrying a synthetic PDF.
  const transfer = await page.evaluateHandle(() => {
    const data = new DataTransfer();
    data.items.add(
      new File(["%PDF-1.4\n% FleetOps synthetic lumper receipt\n%%EOF\n"], "lumper-w216.pdf", {
        type: "application/pdf",
      }),
    );
    return data;
  });
  await page.getByTestId("upload-drop").dispatchEvent("drop", { dataTransfer: transfer });
  await expect(page.getByTestId("upload-file-name")).toContainText("lumper-w216.pdf");
  await page.getByRole("button", { name: "Upload", exact: true }).click();
  await expect(docs(page).getByTestId("documents-uploaded")).toBeVisible();
  const uploaded = new URL(page.url()).searchParams.get("uploaded")!;
  await expect(group(page, "lumper_receipt")).toContainText("Version 1");
  await expect(group(page, "lumper_receipt")).toContainText("Just uploaded");
  await expect(group(page, "lumper_receipt").getByTestId("document-details").first()).toContainText("lumper-w216.pdf");

  // The new charge form opens with the uploaded receipt chosen once the charge type fits it.
  const form = page.getByTestId("new-charge");
  await form.getByLabel("Charge type").selectOption("lumper");
  await expect(form.getByLabel(/Document already on this load/)).toHaveValue(uploaded);
  await page.screenshot({ path: evidencePath("documents-1350.png"), fullPage: true });
  await page.context().close();
});

test("DOC04_replacingADocumentAddsANewVersionAndKeepsTheEarlierOne", async ({ browser }) => {
  const page = await signedIn(browser, DISPATCHER, "/dispatch");
  await openW216(page, "charges");
  await group(page, "lumper_receipt").getByTestId("document-replace").click();
  await expect(docs(page).getByTestId("documents-add")).toContainText("Replace the lumper receipt");
  await expect(page.getByLabel("Kind of document")).toHaveValue("lumper_receipt");
  await chooseFile(page, "lumper-w216-corrected.pdf", PDF("corrected lumper receipt"));
  await page.getByRole("button", { name: "Upload", exact: true }).click();
  await expect(docs(page).getByTestId("documents-uploaded")).toBeVisible();
  await expect(group(page, "lumper_receipt")).toContainText("Version 2");
  await group(page, "lumper_receipt").getByText("Earlier versions (1)").click();
  await expect(group(page, "lumper_receipt").getByTestId("document-versions")).toContainText("Version 1");
  await expect(group(page, "lumper_receipt").getByTestId("document-versions")).toContainText("lumper-w216.pdf");
  await page.context().close();
});

test("DOC02_aBlockedFileChangesNothingAndAnotherFileCanFollow", async ({ browser }) => {
  const page = await signedIn(browser, DISPATCHER, "/dispatch");
  await openW216(page, "charges");
  await expect(docs(page).getByTestId("documents-count")).toHaveText("(2 files)");
  await openUpload(page);
  await page.getByLabel("Kind of document").selectOption("scale_ticket");
  await chooseFile(page, "scale.pdf", EICAR);
  await page.getByRole("button", { name: "Upload", exact: true }).click();
  await expect(page.getByTestId("upload-error")).toContainText("virus scan blocked this file");
  await expect(page.getByTestId("upload-error")).toContainText("documents are as they were");
  await page.reload();
  await expect(docs(page).getByTestId("documents-count")).toHaveText("(2 files)");
  await expect(group(page, "scale_ticket")).toHaveCount(0);

  await openUpload(page);
  await page.getByLabel("Kind of document").selectOption("scale_ticket");
  await chooseFile(page, "scale-clean.pdf", PDF("scale ticket"));
  await page.getByRole("button", { name: "Upload", exact: true }).click();
  await expect(docs(page).getByTestId("documents-uploaded")).toBeVisible();
  await expect(docs(page).getByTestId("documents-count")).toHaveText("(3 files)");
  await page.context().close();
});

test("DOC01_aFileOver20MbOrOfTheWrongTypeIsRefusedBeforeItIsSent", async ({ browser }) => {
  const page = await signedIn(browser, DISPATCHER, "/dispatch");
  await openW216(page, "charges");
  let sent = 0;
  page.on("request", (r) => {
    if (r.url().includes("/api/session/documents/evidence")) sent += 1;
  });
  await openUpload(page);
  await page.getByLabel("Kind of document").selectOption("bol");
  await chooseFile(page, "huge.pdf", Buffer.alloc(20 * 1024 * 1024 + 1, 0x20));
  await expect(page.getByTestId("upload-error")).toContainText("over 20 MB");
  await chooseFile(page, "notes.txt", Buffer.from("synthetic notes"), "text/plain");
  await expect(page.getByTestId("upload-error")).toContainText("Upload a PDF, JPEG or PNG file");
  await page.getByRole("button", { name: "Upload", exact: true }).click();
  await expect(page.getByTestId("upload-error")).toContainText("Upload a PDF, JPEG or PNG file");
  expect(sent, "nothing was sent").toBe(0);
  await page.setViewportSize({ width: 390, height: 844 });
  await page.reload();
  await expect(docs(page)).toBeVisible();
  expect(
    await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth),
  ).toBeLessThanOrEqual(0);
  await page.screenshot({ path: evidencePath("documents-390.png"), fullPage: true });
  await page.context().close();
});

test("DOC07_accountingUploadsOnlyReceiptsAndAManagerCanOnlyDownload", async ({ browser }) => {
  const page = await signedIn(browser, ACCOUNTING, "/dispatch");
  await openW216(page, "problems");
  await openUpload(page);
  const kinds = page.getByLabel("Kind of document").locator("option");
  await expect(kinds.filter({ hasText: "Proof of delivery" })).toHaveCount(0);
  await expect(kinds.filter({ hasText: "Rate confirmation" })).toHaveCount(1);
  await page.getByLabel("Kind of document").selectOption("rate_confirmation");
  await chooseFile(page, "rate-con-w216.pdf", PDF("rate confirmation"));
  await page.getByRole("button", { name: "Upload", exact: true }).click();
  await expect(docs(page).getByTestId("documents-uploaded")).toBeVisible();
  const uploaded = new URL(page.url()).searchParams.get("uploaded")!;
  await expect(group(page, "rate_confirmation")).toContainText("Version 1");
  // On the problems page the upload is chosen as the evidence of a new problem.
  await expect(page.getByTestId("new-problem").getByLabel(/Evidence document/)).toHaveValue(uploaded);
  await page.context().close();

  const manager = await signedIn(browser, MANAGER, "/dispatch");
  await openW216(manager, "problems");
  await expect(docs(manager).getByTestId("documents-add")).toHaveCount(0);
  await expect(docs(manager).getByTestId("document-replace")).toHaveCount(0);
  await expect(
    group(manager, "lumper_receipt")
      .getByRole("link", { name: /Download/ })
      .first(),
  ).toBeVisible();
  await manager.context().close();
});

// ---- Upload reliability (#194 review): typed forms survive an upload; controls lock; interrupted uploads ----

const EVIDENCE_ROUTE = "**/api/session/documents/evidence";
/** The idempotency key inside a multipart upload request. */
const keyOf = (body: Buffer | null) =>
  /name="idempotencyKey"\r\n\r\n([0-9a-f-]{36})/.exec(body?.toString("latin1") ?? "")?.[1] ?? null;

test("DOC07_typedChargeDetailsSurviveAnUploadAndTheUploadIsChosenAsEvidence", async ({ browser }) => {
  const page = await signedIn(browser, DISPATCHER, "/dispatch");
  await openW216(page, "charges");
  const form = page.getByTestId("new-charge");
  await form.getByText("Add a charge", { exact: true }).click();
  await form.getByLabel("Charge type").selectOption("toll");
  await form.getByLabel(/Unit amount/).fill("33.33");
  await form.getByLabel(/^Description/).fill("Synthetic: bridge toll on the return trip");

  await openUpload(page);
  await page.getByLabel("Kind of document").selectOption("bol");
  await chooseFile(page, "bol-w216.pdf", PDF("bill of lading"));
  await page.getByRole("button", { name: "Upload", exact: true }).click();
  await expect(docs(page).getByTestId("documents-uploaded")).toBeVisible();
  const uploaded = new URL(page.url()).searchParams.get("uploaded")!;

  // Everything typed is still there, and the new document is chosen as the toll's evidence.
  await expect(form.getByLabel("Charge type")).toHaveValue("toll");
  await expect(form.getByLabel(/Unit amount/)).toHaveValue("33.33");
  await expect(form.getByLabel(/^Description/)).toHaveValue("Synthetic: bridge toll on the return trip");
  await expect(form.getByLabel(/Document already on this load/)).toHaveValue(uploaded);
  await page.context().close();
});

test("DOC07_aTypedProblemSurvivesAnUploadAndAChosenDocumentIsNeverReplaced", async ({ browser }) => {
  const page = await signedIn(browser, DISPATCHER, "/dispatch");
  await openW216(page, "problems");
  const form = page.getByTestId("new-problem");
  await form.getByText("Report a problem", { exact: true }).click();
  await form.getByLabel("Type").selectOption("delay");
  await form.getByLabel(/^Summary/).fill("Synthetic: waiting at the dock for a door");

  await openUpload(page);
  await page.getByLabel("Kind of document").selectOption("other_receipt");
  await chooseFile(page, "dock-receipt.pdf", PDF("dock receipt"));
  await page.getByRole("button", { name: "Upload", exact: true }).click();
  await expect(docs(page).getByTestId("documents-uploaded")).toBeVisible();
  const first = new URL(page.url()).searchParams.get("uploaded")!;
  await expect(form.getByLabel("Type")).toHaveValue("delay");
  await expect(form.getByLabel(/^Summary/)).toHaveValue("Synthetic: waiting at the dock for a door");
  await expect(form.getByLabel(/Evidence document/)).toHaveValue(first);

  // A second upload doesn't replace the evidence already chosen.
  await openUpload(page);
  await page.getByLabel("Kind of document").selectOption("other_receipt");
  await chooseFile(page, "dock-receipt-2.pdf", PDF("second dock receipt"));
  await page.getByRole("button", { name: "Upload", exact: true }).click();
  await expect(page).not.toHaveURL(new RegExp(`uploaded=${first}`));
  await expect(form.getByLabel(/Evidence document/)).toHaveValue(first);
  await expect(form.getByLabel(/^Summary/)).toHaveValue("Synthetic: waiting at the dock for a door");
  await page.context().close();
});

test("DOC02_theKindFileAndDropAreaAreLockedWhileAFileIsSending", async ({ browser }) => {
  const page = await signedIn(browser, DISPATCHER, "/dispatch");
  await openW216(page, "charges");
  await openUpload(page);
  let release: () => void = () => {};
  const held = new Promise<void>((resolve) => (release = resolve));
  await page.route(EVIDENCE_ROUTE, async (route) => {
    await held;
    await route.continue();
  });
  await page.getByLabel("Kind of document").selectOption("scale_ticket");
  await chooseFile(page, "scale-2.pdf", PDF("second scale ticket"));
  await page.getByRole("button", { name: "Upload", exact: true }).click();
  await expect(page.getByTestId("upload-progress")).toBeVisible();
  await expect(page.getByLabel("Kind of document")).toBeDisabled();
  await expect(page.locator("#upload-file")).toBeDisabled();
  await expect(page.getByRole("button", { name: "Upload", exact: true })).toBeDisabled();
  // A file dropped mid-upload is ignored.
  const transfer = await page.evaluateHandle(() => {
    const data = new DataTransfer();
    data.items.add(new File(["%PDF-1.4\n%%EOF\n"], "dropped-mid-upload.pdf", { type: "application/pdf" }));
    return data;
  });
  await page.getByTestId("upload-drop").dispatchEvent("drop", { dataTransfer: transfer });
  await expect(page.getByTestId("upload-file-name")).toContainText("scale-2.pdf");
  release();
  await expect(docs(page).getByTestId("documents-uploaded")).toBeVisible();
  await expect(group(page, "scale_ticket")).toContainText("Version 2");
  await page.unroute(EVIDENCE_ROUTE);
  await page.context().close();
});

test("DOC02_anInterruptedOrUnconfirmedUploadIsRetriedWithTheSameKeyAndStoredOnce", async ({ browser }) => {
  const page = await signedIn(browser, DISPATCHER, "/dispatch");
  await openW216(page, "charges");
  await openUpload(page);
  await page.getByLabel("Kind of document").selectOption("pod");
  await chooseFile(page, "pod-w216.pdf", PDF("proof of delivery"));
  const keys: (string | null)[] = [];

  // 1. The connection drops before the upload reaches FleetOps.
  await page.route(EVIDENCE_ROUTE, async (route) => {
    keys.push(keyOf(route.request().postDataBuffer()));
    await route.abort("connectionreset");
  });
  await page.getByRole("button", { name: "Upload", exact: true }).click();
  await expect(page.getByTestId("upload-error")).toContainText("stopped before FleetOps confirmed it");
  await page.unroute(EVIDENCE_ROUTE);

  // 2. The upload reaches FleetOps and is stored, but the answer is lost on the way back.
  await page.route(EVIDENCE_ROUTE, async (route) => {
    keys.push(keyOf(route.request().postDataBuffer()));
    await route.fetch();
    await route.abort("connectionreset");
  });
  await page.getByRole("button", { name: "Retry upload" }).click();
  await expect(page.getByTestId("upload-error")).toContainText("stopped before FleetOps confirmed it");
  await page.unroute(EVIDENCE_ROUTE);

  // 3. Retry once more: the same key, so FleetOps answers with the file it already stored.
  // (Read through the same kind of route as the first two: a plain request listener doesn't always see a multipart body.)
  await page.route(EVIDENCE_ROUTE, async (route) => {
    keys.push(keyOf(route.request().postDataBuffer()));
    await route.continue();
  });
  await page.getByRole("button", { name: "Retry upload" }).click();
  await expect(docs(page).getByTestId("documents-uploaded")).toBeVisible();
  await page.unroute(EVIDENCE_ROUTE);
  expect(keys.length).toBe(3);
  expect(new Set(keys).size, `every attempt used the same idempotency key: ${JSON.stringify(keys)}`).toBe(1);
  expect(keys[0]).toMatch(/^[0-9a-f-]{36}$/);
  // Stored once: version 1, no earlier versions.
  await expect(group(page, "pod")).toContainText("Version 1");
  await expect(group(page, "pod").getByText(/Earlier versions/)).toHaveCount(0);
  await page.context().close();
});
