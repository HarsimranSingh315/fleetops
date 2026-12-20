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

// ---- Uploaded by (#94, DOC-04): each version names who uploaded it ----

test("DOC04_eachVersionNamesWhoUploadedItAndAReplacementDoesNotRenameEarlierOnes", async ({ browser }) => {
  // Accounting uploaded the rate confirmation above; dispatch now replaces it with a new version.
  const page = await signedIn(browser, DISPATCHER, "/dispatch");
  await openW216(page, "charges");
  await group(page, "rate_confirmation").getByTestId("document-replace").click();
  await expect(page.getByLabel("Kind of document")).toHaveValue("rate_confirmation");
  await chooseFile(page, "rate-con-w216-corrected.pdf", PDF("corrected rate confirmation"));
  await page.getByRole("button", { name: "Upload", exact: true }).click();
  await expect(docs(page).getByTestId("documents-uploaded")).toBeVisible();
  await page.context().close();

  // A view-only manager sees who uploaded each version.
  const manager = await signedIn(browser, MANAGER, "/dispatch");
  await openW216(manager, "problems");
  const rate = group(manager, "rate_confirmation");
  await expect(rate.getByTestId("document-uploader").first()).toHaveText("E2E Work Dispatcher");
  await rate.getByText(/Earlier versions \(\d+\)/).click();
  const earlier = rate.getByTestId("document-versions");
  await expect(earlier.locator("li").last().getByTestId("document-uploader")).toHaveText("E2E Work Accounting");
  await expect(earlier.locator("li").last()).toContainText("Version 1");
  await rate.scrollIntoViewIfNeeded();
  await manager.screenshot({ path: evidencePath("documents-uploaded-by.png"), fullPage: true });
  await manager.context().close();
});
