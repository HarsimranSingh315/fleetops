import type { Browser, Page } from "@playwright/test";

import { evidencePath } from "./evidence";
import { expect, test } from "./fixtures";

// PB-02: the Action Required workspace against the real API, with the synthetic work seeded by e2e/seed-work.mjs
// (organization e2e-work, loads SYN-W101 to SYN-W106). Synthetic data only. Screenshots go to the visual evidence.
const enabled = process.env.E2E_SIGN_IN === "1";
const SIGN_IN_HOST = "oidc.fleetops.test";
const OWNER = "auth0|e2e-work-owner";
const DISPATCHER = "auth0|e2e-work-dispatcher";
const ACCOUNTING = "auth0|e2e-work-accounting";
const ACCOUNTING_2 = "auth0|e2e-work-accounting-2";
const MANAGER = "auth0|e2e-work-manager";
const DESKTOP = { width: 1350, height: 950 };

test.describe.configure({ mode: "serial" });
test.beforeEach(({}, testInfo) => {
  test.skip(!enabled, "Needs the test sign-in server, the API and the seeded work (set E2E_SIGN_IN=1)");
  test.skip(testInfo.project.name !== "desktop", "Widths are set inside each test; runs once, in the desktop project");
});

async function signedIn(browser: Browser, subject: string, path = "/work", viewport = DESKTOP): Promise<Page> {
  const context = await browser.newContext({ ignoreHTTPSErrors: true, viewport });
  const page = await context.newPage();
  await page.goto(path);
  await expect.poll(() => new URL(page.url()).hostname).toBe(SIGN_IN_HOST);
  await page.fill('input[name="login"]', subject);
  await page.fill('input[name="password"]', "synthetic-test-only");
  await page.click('button[type="submit"]');
  await page.waitForURL((url) => url.host === new URL(test.info().project.use.baseURL!).host);
  // Choose the organization with the shell's own switch (nobody's organization is chosen for them).
  const select = page.getByLabel("Organization", { exact: true });
  if (await select.isVisible()) {
    await select.selectOption({ label: "E2E Work Carrier" });
    await page.getByRole("button", { name: "Change organization" }).click();
    await page.waitForURL((url) => !url.pathname.startsWith("/api/"));
  }
  await page.goto(path);
  await expect(page.getByRole("heading", { level: 1, name: "Action required" })).toBeVisible();
  return page;
}

const row = (page: Page, load: string, blocker: string) =>
  page.getByTestId("work-row").filter({ hasText: load }).filter({ hasText: blocker });
const overflow = (page: Page) => page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);

test("FIN02_workspaceShowsWhyEachDeliveredLoadIsNotReadyAndWhoFixesItAtEveryWidth", async ({ browser }) => {
  // Searched to SYN-W10x: later seeded loads (SYN-W2xx, #190) would push some of these onto page 2.
  const page = await signedIn(browser, ACCOUNTING, "/work?view=all&q=SYN-W10");
  await expect(page.getByTestId("work-row").first()).toBeVisible();
  expect(await page.getByTestId("work-row").count()).toBeGreaterThanOrEqual(6);
  for (const load of ["SYN-W101", "SYN-W102", "SYN-W103", "SYN-W104", "SYN-W105", "SYN-W106"]) {
    await expect(page.getByTestId("work-row").filter({ hasText: load }).first(), load).toBeVisible();
  }
  await expect(row(page, "SYN-W103", "Billing hold")).toBeVisible();
  await expect(row(page, "SYN-W102", "Charges waiting for approval")).toContainText("You");
  for (const [name, viewport] of [
    ["work-desktop-1350.png", DESKTOP],
    ["work-tablet-1024.png", { width: 1024, height: 768 }],
    ["work-mobile-390.png", { width: 390, height: 844 }],
  ] as const) {
    await page.setViewportSize(viewport);
    await page.reload();
    await expect(page.getByTestId("work-row").first()).toBeVisible();
    expect(await overflow(page), name).toBeLessThanOrEqual(0);
    await page.screenshot({ path: evidencePath(name), fullPage: true });
  }
  await page.context().close();
});

test("FIN02_accountingSeesMoneyWaitingPerCurrencyAndDispatchSeesNoAmounts", async ({ browser }) => {
  const accounting = await signedIn(browser, ACCOUNTING, "/work?view=all");
  const atRisk = accounting.getByTestId("work-at-risk");
  await expect(atRisk.getByTestId("at-risk-CAD")).toContainText("CAD");
  await expect(atRisk.getByTestId("at-risk-USD")).toContainText("USD");
  await expect(atRisk).toContainText("never added together");
  await expect(accounting.getByRole("columnheader", { name: "Waiting to bill" })).toBeVisible();
  await expect(accounting.getByRole("combobox", { name: "Currency" })).toBeVisible();
  await accounting.screenshot({ path: evidencePath("work-accounting-1350.png"), fullPage: true });
  await accounting.context().close();

  // The dispatcher has no billing.read: the API sends no amounts, and the page shows none of them.
  const dispatcher = await signedIn(browser, DISPATCHER, "/work?view=all");
  await expect(dispatcher.getByTestId("work-list")).toBeVisible();
  await expect(dispatcher.getByTestId("work-at-risk")).toHaveCount(0);
  await expect(dispatcher.getByRole("columnheader", { name: "Waiting to bill" })).toHaveCount(0);
  await expect(dispatcher.getByRole("combobox", { name: "Currency" })).toHaveCount(0);
  expect(await dispatcher.locator("main").innerText()).not.toMatch(/\b(CAD|USD) \d/);
  await dispatcher.screenshot({ path: evidencePath("work-dispatcher-1350.png"), fullPage: true });
  await dispatcher.context().close();
});

test("UX08_searchFiltersAndSortStayWhenAnItemIsOpenedAndAfterGivingItBackAndClaimingIt", async ({ browser }) => {
  const page = await signedIn(browser, ACCOUNTING, "/work?view=all&q=SYN-W10&sort=age");
  await row(page, "SYN-W102", "Charges waiting for approval").getByRole("link").click();
  await expect(page.getByTestId("work-panel")).toBeVisible();
  const url = new URL(page.url());
  expect(url.searchParams.get("q")).toBe("SYN-W10");
  expect(url.searchParams.get("sort")).toBe("age");
  expect(url.searchParams.get("view")).toBe("all");
  await expect(page.locator("#work-q")).toHaveValue("SYN-W10");
  await expect(page.getByRole("heading", { level: 2, name: "SYN-W102" })).toBeFocused();
  await expect(page.getByTestId("work-panel")).toContainText("You have this item.");
  await page.screenshot({ path: evidencePath("work-panel-1350.png"), fullPage: true });

  await page.getByTestId("work-panel").getByRole("button", { name: "Give back" }).click();
  await expect(page.getByTestId("work-done")).toContainText("gave this item back");
  await expect(page.getByTestId("work-panel")).toContainText("Nobody has claimed this item.");
  expect(new URL(page.url()).searchParams.get("q")).toBe("SYN-W10");
  await page.getByTestId("work-panel").getByRole("button", { name: "Claim" }).click();
  await expect(page.getByTestId("work-done")).toContainText("You have this item now.");
  await expect(page.getByTestId("work-history")).toContainText("Claimed");
  await expect(page.getByTestId("work-history")).toContainText("Given back");
  await page.context().close();
});

test("FIN02_anOwnerAssignsAnItemToSomeoneWhoCanFixIt", async ({ browser }) => {
  const page = await signedIn(browser, OWNER, "/work?view=all&q=SYN-W106");
  await row(page, "SYN-W106", "Charges waiting for approval").getByRole("link").click();
  await page.getByTestId("work-open-assign").click();
  const form = page.getByTestId("work-assign");
  await expect(form).toBeVisible();
  await expect(page.getByRole("heading", { level: 3, name: /Assign SYN-W106/ })).toBeFocused();
  await page.screenshot({ path: evidencePath("work-assign-1350.png"), fullPage: true });
  await form.getByLabel("E2E Work Accounting-2").check();
  await form.getByLabel(/Reason/).fill("Synthetic: covering the USD approvals today");
  await form.getByRole("button", { name: "Save assignment" }).click();
  await expect(page.getByTestId("work-done")).toContainText("Assigned");
  await expect(page.getByTestId("work-responsible")).toContainText("E2E Work Accounting-2");
  await expect(page.getByTestId("work-history")).toContainText("covering the USD approvals");
  await page.context().close();
});

test("UX05_aFailedSaveSaysWhatHappenedAndKeepsWhatWasTyped", async ({ browser }) => {
  const page = await signedIn(browser, OWNER, "/work?view=all&q=SYN-W101");
  await row(page, "SYN-W101", "Line haul missing").getByRole("link").click();
  await page.getByTestId("work-open-assign").click();
  const form = page.getByTestId("work-assign");
  await form.getByLabel("E2E Work Accounting", { exact: true }).check();
  await form.getByLabel(/Reason/).fill("Synthetic: please check the POD with the receiver");
  // Someone changed the item after this form was drawn: the API refuses the old version (stale-version).
  await form.locator('input[name="expectedVersion"]').evaluate((input: HTMLInputElement) => (input.value = "99"));
  await form.getByRole("button", { name: "Save assignment" }).click();
  await expect(page.getByTestId("work-error-message")).toContainText("Someone else changed this item");
  await expect(page.getByTestId("work-assign").getByLabel(/Reason/)).toHaveValue("Synthetic: please check the POD with the receiver");
  await page.screenshot({ path: evidencePath("work-failed-save-1350.png"), fullPage: true });
  await page.context().close();
});

test("UX05_aClaimRacedBySomeoneElseShowsWhoHasItNow", async ({ browser }) => {
  const first = await signedIn(browser, ACCOUNTING, "/work?view=all&q=SYN-W104");
  const item = first.getByTestId("work-row").filter({ hasText: "SYN-W104" }).filter({ hasText: "Charges waiting for approval" });
  await item.getByRole("link").click();
  await expect(first.getByTestId("work-panel").getByRole("button", { name: "Claim" })).toBeVisible();

  const second = await signedIn(browser, ACCOUNTING_2, first.url().replace(/^https?:\/\/[^/]+/, ""));
  await second.getByTestId("work-panel").getByRole("button", { name: "Claim" }).click();
  await expect(second.getByTestId("work-done")).toContainText("You have this item now.");
  await second.context().close();

  await first.getByTestId("work-panel").getByRole("button", { name: "Claim" }).click();
  await expect(first.getByTestId("work-error-message")).toContainText(/took this item|changed this item/);
  await expect(first.getByTestId("work-panel")).toContainText("E2E Work Accounting-2 has this item.");
  await expect(first.getByTestId("work-why-not")).toContainText("Someone who assigns work and can see this item can reassign it");
  await first.screenshot({ path: evidencePath("work-stale-1350.png"), fullPage: true });
  await first.context().close();
});

test("UX04_emptyAndOfflineStatesSayWhatToDo", async ({ browser }) => {
  const page = await signedIn(browser, MANAGER, "/work?view=mine");
  await expect(page.getByTestId("work-empty")).toContainText("Nothing is waiting for you.");
  await expect(page.getByRole("link", { name: "Open the team queue" })).toBeVisible();
  await page.screenshot({ path: evidencePath("work-empty-1350.png"), fullPage: true });

  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto("/work?view=all");
  await page.context().setOffline(true);
  await expect(page.getByTestId("offline-notice")).toBeVisible();
  await page.screenshot({ path: evidencePath("work-offline-390.png"), fullPage: true });
  await page.context().setOffline(false);
  await expect(page.getByTestId("offline-notice")).toBeHidden();
  await page.context().close();
});

// PB-02 corrections (Codex review of #187): the panel at five widths with the largest amounts the API accepts.
// "Clipped" means any element inside the panel whose content is wider than its own box, or that leaves the panel.
test("UX09_thePanelShowsLargeAmountsWithoutClippingFrom320To1350Px", async ({ browser }) => {
  const page = await signedIn(browser, ACCOUNTING, "/work?view=all&q=SYN-W107");
  await row(page, "SYN-W107", "Charges waiting for approval").getByRole("link").click();
  const panel = page.getByTestId("work-panel");
  await expect(panel).toBeVisible();
  for (const width of [320, 390, 768, 1024, 1350]) {
    await page.setViewportSize({ width, height: 900 });
    await page.reload();
    await expect(panel).toBeVisible();
    const amounts = panel.getByTestId("work-amounts");
    await expect(amounts, `${width}px`).toContainText("Pending");
    await expect(amounts, `${width}px`).toContainText("USD 1,111,111,110,111.10");
    const clipped = await panel.evaluate((root) => {
      const edge = root.getBoundingClientRect();
      return [...root.querySelectorAll<HTMLElement>("*")]
        .filter((el) => {
          const box = el.getBoundingClientRect();
          if (box.width === 0 || getComputedStyle(el).overflowX === "auto") return false;
          return el.scrollWidth > el.clientWidth + 1 || box.right > edge.right + 0.5 || box.left < edge.left - 0.5;
        })
        .map((el) => `${el.tagName.toLowerCase()} "${(el.textContent ?? "").trim().slice(0, 30)}"`);
    });
    expect(clipped, `${width}px`).toEqual([]);
    expect(await overflow(page), `${width}px`).toBeLessThanOrEqual(0);
    await page.screenshot({ path: evidencePath(`work-panel-large-${width}.png`), fullPage: false });
  }
  await page.context().close();
});

test("UX09_onAPhoneSearchAndEveryViewStayVisibleAndFiltersFoldBehindOneButton", async ({ browser }) => {
  const page = await signedIn(browser, ACCOUNTING, "/work?view=all&priority=high");
  await page.setViewportSize({ width: 390, height: 844 });
  await page.reload();
  await expect(page.locator("#work-q")).toBeVisible();
  const views = page.getByRole("navigation", { name: "Work views" }).getByRole("link");
  expect(await views.count()).toBe(5);
  for (const view of await views.all()) {
    const box = (await view.boundingBox())!;
    expect(box.x >= 0 && box.x + box.width <= 390, `${await view.textContent()} is on screen`).toBe(true);
  }
  const toggle = page.getByTestId("filters-toggle");
  await expect(toggle).toHaveText("Filters (1 active)");
  await expect(toggle).toHaveAttribute("aria-expanded", "false");
  await expect(page.getByRole("combobox", { name: "Priority" })).toBeHidden();
  await toggle.focus();
  await page.keyboard.press("Enter");
  await expect(toggle).toHaveAttribute("aria-expanded", "true");
  await expect(page.getByRole("combobox", { name: "Priority" })).toBeVisible();
  await page.keyboard.press("Tab");
  await expect(page.getByRole("combobox", { name: "Blocker" })).toBeFocused();
  await page.screenshot({ path: evidencePath("work-filters-open-390.png"), fullPage: true });
  expect(await overflow(page)).toBeLessThanOrEqual(0);
  await page.context().close();
});

// ---- PB-02b.1 charge decisions (real API commands on the seeded synthetic charges) ---------------------------------

const chargeCard = (page: Page) => page.getByTestId("charge-section").getByTestId("charge");

test("FIN04_accountingApprovesAChargeWithTheExactCalculationAndOpensTheNextItem", async ({ browser }) => {
  const page = await signedIn(browser, ACCOUNTING, "/work?view=all&q=SYN-W10");
  await row(page, "SYN-W102", "Charges waiting for approval").getByRole("link").click();
  const card = chargeCard(page).filter({ hasText: "Line haul" }).first();
  await expect(card).toBeVisible();
  await expect(card.getByTestId("charge-calculation")).toContainText("1.000 × USD 1,950.00 = USD 1,950.00");
  await expect(card.getByTestId("charge-calculation")).toContainText("calculated by FleetOps");
  await expect(card).toContainText("Entered by E2E Work Dispatcher");
  await expect(card).toContainText("No agreed rate is recorded");
  await expect(page.getByTestId("charge-totals")).toContainText("USD 1,950.00");
  await page.screenshot({ path: evidencePath("work-charge-1350.png"), fullPage: true });

  const before = new URL(page.url()).searchParams.get("item");
  // One decision button; moving on is a choice (checked by default) that names the next item, never an approval.
  const next = card.getByRole("checkbox", {
    name: /Then open the next charge to decide/,
  });
  await expect(next).toBeChecked();
  await expect(card.getByRole("button", { name: /Approve/ })).toHaveCount(1);
  await expect(card).not.toContainText("ADR");
  await card.getByRole("button", { name: "Approve", exact: true }).click();
  await expect(page.getByTestId("work-done")).toContainText("Charge approved");
  const after = new URL(page.url());
  expect(after.searchParams.get("item")).not.toBe(before);
  expect(after.searchParams.get("q")).toBe("SYN-W10");
  await expect(page.getByTestId("work-panel")).toBeVisible();
  // The approved charge's item has left the list.
  await expect(row(page, "SYN-W102", "Charges waiting for approval")).toHaveCount(0);
  await page.context().close();
});

test("FIN04_nobodyApprovesTheirOwnCharge", async ({ browser }) => {
  // SYN-W104's line haul was entered by this accounting person: they may withdraw it, not approve it.
  const page = await signedIn(browser, ACCOUNTING, "/work?view=all&q=SYN-W104");
  await row(page, "SYN-W104", "Charges waiting for approval").getByRole("link").click();
  const card = chargeCard(page).first();
  await expect(card).toContainText("Entered by You");
  await expect(card.getByRole("button", { name: "Approve" })).toHaveCount(0);
  await expect(card.getByText("Withdraw…")).toBeVisible();
  await page.context().close();
});

test("FIN04_aRejectedChargeKeepsItsReasonAndIsRevisedIntoANewOne", async ({ browser }) => {
  const page = await signedIn(browser, ACCOUNTING, "/work?view=all&q=SYN-W103");
  await row(page, "SYN-W103", "Charges waiting for approval").getByRole("link").click();
  const card = chargeCard(page).first();
  await card.getByText("Reject…").click();
  await card.getByLabel("Reason", { exact: true }).selectOption("other");
  // "Other" without an explanation is refused; the choice stays and the form stays open.
  await card.getByRole("button", { name: "Reject charge", exact: true }).click();
  await expect(page.getByTestId("charge-error")).toContainText("Give a reason");
  await expect(chargeCard(page).first().getByLabel("Reason", { exact: true })).toHaveValue("other");
  await page.screenshot({ path: evidencePath("work-charge-failed-1350.png"), fullPage: true });

  await chargeCard(page).first().getByLabel(/Explanation/).fill("Synthetic: receiver disputes the rate");
  await chargeCard(page).first().getByRole("button", { name: "Reject charge", exact: true }).click();
  await expect(page.getByTestId("work-done")).toContainText("Charge rejected");

  // With no line haul left, the load shows "Line haul missing"; the rejected charge can be revised from there.
  await page.goto("/work?view=all&q=SYN-W103");
  await row(page, "SYN-W103", "Line haul missing").getByRole("link").click();
  const rejected = chargeCard(page).filter({ hasText: "Rejected" }).first();
  await expect(rejected.getByTestId("charge-reason")).toContainText("receiver disputes the rate");
  await rejected.getByText("Revise into a new charge…").click();
  await rejected.getByLabel(/Unit amount/).fill("2500.00");
  await rejected.getByRole("button", { name: "Enter revised charge", exact: true }).click();
  await expect(page.getByTestId("work-done")).toContainText("Revised charge entered");
  await page.goto("/work?view=all&q=SYN-W103");
  await row(page, "SYN-W103", "Charges waiting for approval").getByRole("link").click();
  const revision = chargeCard(page).filter({ hasText: "revises an earlier rejected charge" }).first();
  await expect(revision.getByTestId("charge-calculation")).toContainText("CAD 2,500.00");
  await revision.getByText("History (1)").click();
  await expect(revision.getByTestId("charge-history")).toContainText("Waiting for approval by You");
  await page.screenshot({ path: evidencePath("work-charge-revised-1350.png"), fullPage: true });
  await page.context().close();
});

test("UX05_aChargeSomeoneElseDecidedFirstIsRefusedAndTheOutcomeIsShown", async ({ browser }) => {
  const first = await signedIn(browser, ACCOUNTING, "/work?view=all&q=SYN-W106");
  await row(first, "SYN-W106", "Charges waiting for approval").getByRole("link").click();
  await expect(chargeCard(first).first().getByRole("button", { name: "Approve", exact: true })).toBeVisible();

  const second = await signedIn(browser, ACCOUNTING_2, first.url().replace(/^https?:\/\/[^/]+/, ""));
  await chargeCard(second).first().getByRole("button", { name: "Approve", exact: true }).click();
  await expect(second.getByTestId("work-done")).toContainText("Charge approved");
  await second.context().close();

  await chargeCard(first).first().getByRole("button", { name: "Approve", exact: true }).click();
  await expect(first.getByTestId("work-gone-message")).toContainText(/changed this charge|moved on/);
  await first.screenshot({ path: evidencePath("work-charge-stale-1350.png"), fullPage: true });
  await first.context().close();
});

test("UX09_chargeDecisionsFitAPhoneAndATablet", async ({ browser }) => {
  // Read-only look at SYN-W107 (its 14-digit charges stay pending for the money tests).
  const page = await signedIn(browser, ACCOUNTING, "/work?view=all&q=SYN-W107");
  const item = (await row(page, "SYN-W107", "Charges waiting for approval").getAttribute("data-item"))!;
  for (const viewport of [
    { width: 390, height: 844 },
    { width: 1024, height: 768 },
  ]) {
    const width = viewport.width;
    await page.setViewportSize(viewport);
    await page.goto(`/work?view=all&q=SYN-W107&item=${encodeURIComponent(item)}#charges-title`);
    await expect(chargeCard(page).first()).toBeVisible();
    expect(await overflow(page), `${width}px`).toBeLessThanOrEqual(0);
    await page.screenshot({ path: evidencePath(`work-charge-${width}.png`) });
  }
  await page.context().close();
});

/**
 * Every amount on the page ("USD 1,111,111,110,111.10"): it must sit on one line (no decimals split off) and stay
 * inside the box that would clip it. A box that scrolls sideways (the wide table) doesn't clip, so it is skipped.
 */
async function moneyProblems(page: Page): Promise<{ checked: number; problems: string[] }> {
  return page.evaluate(() => {
    const pattern = /\b(CAD|USD) -?[\d,]+\.\d{2}\b/g;
    const problems: string[] = [];
    let checked = 0;
    const walker = document.createTreeWalker(document.querySelector("main")!, NodeFilter.SHOW_TEXT);
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      const text = node.textContent ?? "";
      for (const match of text.matchAll(pattern)) {
        const element = node.parentElement!;
        if (element.closest("[hidden]") || getComputedStyle(element).display === "none") continue;
        const range = document.createRange();
        range.setStart(node, match.index!);
        range.setEnd(node, match.index! + match[0].length);
        const rects = [...range.getClientRects()].filter((r) => r.width > 0);
        if (rects.length === 0) continue;
        checked++;
        const lines = new Set(rects.map((r) => Math.round(r.top)));
        if (lines.size > 1) problems.push(`${match[0]} is split over ${lines.size} lines`);
        const box = range.getBoundingClientRect();
        for (let parent = element.parentElement; parent; parent = parent.parentElement) {
          const overflow = getComputedStyle(parent).overflowX;
          if (overflow === "auto" || overflow === "scroll") break;
          if (overflow === "hidden" || overflow === "clip") {
            const edge = parent.getBoundingClientRect();
            if (box.right > edge.right + 0.5 || box.left < edge.left - 0.5) problems.push(`${match[0]} is clipped by ${parent.className || parent.tagName}`);
            break;
          }
        }
      }
    }
    return { checked, problems };
  });
}

test("UX06_everyAmountInTheWorkspaceStaysWholeAndVisibleFrom320To1350Px", async ({ browser }) => {
  const page = await signedIn(browser, ACCOUNTING, "/work?view=all&q=SYN-W107");
  const item = (await row(page, "SYN-W107", "Charges waiting for approval").getAttribute("data-item"))!;
  for (const width of [320, 390, 768, 1350]) {
    await page.setViewportSize({ width, height: 900 });
    // The list (summary bar and table) on its own, then with the item's panel open.
    await page.goto("/work?view=all&q=SYN-W107");
    await expect(page.getByTestId("work-at-risk").getByTestId("at-risk-USD")).toBeVisible();
    const list = await moneyProblems(page);
    expect(list.checked, `${width}px list: amounts found`).toBeGreaterThanOrEqual(3);
    expect(list.problems, `${width}px list`).toEqual([]);
    expect(await overflow(page), `${width}px list`).toBeLessThanOrEqual(0);
    await page.screenshot({ path: evidencePath(`work-money-list-${width}.png`), fullPage: true });

    await page.goto(`/work?view=all&q=SYN-W107&item=${encodeURIComponent(item)}`);
    await expect(page.getByTestId("work-amounts")).toContainText("USD 1,111,111,110,111.10");
    const panel = await moneyProblems(page);
    expect(panel.problems, `${width}px panel`).toEqual([]);
    expect(await overflow(page), `${width}px panel`).toBeLessThanOrEqual(0);
    await page.screenshot({ path: evidencePath(`work-money-panel-${width}.png`) });
  }
  await page.context().close();
});
