import AxeBuilder from "@axe-core/playwright";
import type { Browser, Page } from "@playwright/test";

import { evidencePath } from "./evidence";
import { expect, test } from "./fixtures";

// FND-18 (#22): the signed-in app shell. Its own synthetic organization and owner (provisioned in CI), so
// the other suites' "sign out everywhere" can't end these sessions. Synthetic data only.
const enabled = process.env.E2E_SIGN_IN === "1";
const OWNER = "auth0|e2e-shell";
const ORGANIZATION = "E2E Carrier C";
const SIGN_IN_HOST = "oidc.fleetops.test";

test.describe.configure({ mode: "serial" });
test.beforeEach(({}, testInfo) => {
  test.skip(!enabled, "Needs the test sign-in server and the API (set E2E_SIGN_IN=1)");
  test.skip(testInfo.project.name !== "desktop", "Signed-in shell tests run on desktop (desktop first, UX-09)");
});

async function signedIn(browser: Browser, path: string, viewport?: { width: number; height: number }): Promise<Page> {
  const context = await browser.newContext({ ignoreHTTPSErrors: true, ...(viewport ? { viewport } : {}) });
  const page = await context.newPage();
  await page.goto(path);
  await expect.poll(() => new URL(page.url()).hostname).toBe(SIGN_IN_HOST);
  await page.fill('input[name="login"]', OWNER);
  await page.fill('input[name="password"]', "synthetic-test-only");
  await page.click('button[type="submit"]');
  await page.waitForURL((url) => url.host === new URL(test.info().project.use.baseURL!).host);
  return page;
}

async function seriousProblems(page: Page) {
  const results = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa", "wcag21aa", "wcag22aa"]).analyze();
  return results.violations
    .filter((v) => v.impact === "serious" || v.impact === "critical")
    .map((v) => `${v.id}: ${v.help}`);
}

test("PLT03_signedOutVisitorOpeningTheBoardIsSentToSignIn", async ({ browser }) => {
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  const page = await context.newPage();
  // A real HTTP redirect, never a 200 page that redirects later in the browser (no streaming boundary
  // around signed-in pages).
  for (const path of ["/dispatch", "/account"]) {
    const response = await page.request.get(path, { maxRedirects: 0 });
    expect(response.status(), path).toBe(307);
    expect(response.headers()["location"], path).toContain(`/auth/login?returnTo=${path}`);
  }
  await page.goto("/dispatch");
  await expect.poll(() => new URL(page.url()).hostname).toBe(SIGN_IN_HOST);
  await context.close();
});

test("UX04_boardAsksForAnOrganizationThenShowsItsEmptyState", async ({ browser }) => {
  const page = await signedIn(browser, "/dispatch");
  await expect(page.getByRole("heading", { level: 1, name: "Dispatch board" })).toBeVisible();
  await expect(page.getByTestId("board-no-organization")).toBeVisible();
  // The organization switch in the top bar brings the person back to the board.
  await page.getByLabel("Organization").selectOption({ label: ORGANIZATION });
  await page.getByRole("button", { name: "Change organization" }).click();
  await page.waitForURL((url) => url.pathname === "/dispatch");
  await expect(page.getByTestId("board-empty")).toBeVisible();
  await expect(page.getByTestId("shell-organization")).toContainText(ORGANIZATION);
  await expect(page.getByTestId("shell-person")).toBeVisible();
  await page.context().close();
});

test("PLT02_organizationSwitchNeverRedirectsOffSite", async ({ browser }) => {
  const page = await signedIn(browser, "/account");
  const organizationId = await page.locator('select[name="organizationId"] option', { hasText: ORGANIZATION }).getAttribute("value");
  const response = await page.request.post("/api/session/organization", {
    form: { organizationId: organizationId!, returnTo: "https://attacker.example/" },
    headers: { Origin: new URL(test.info().project.use.baseURL!).origin },
  });
  expect(new URL(response.url()).pathname).toBe("/account");
  expect(new URL(response.url()).host).toBe(new URL(test.info().project.use.baseURL!).host);
  await page.context().close();
});

test("UX03_shellPagesHaveNoSeriousAccessibilityProblems", async ({ browser }) => {
  const page = await signedIn(browser, "/dispatch");
  expect(await seriousProblems(page), "/dispatch").toEqual([]);
  await page.goto("/account");
  await expect(page.getByTestId("display-name")).toBeVisible();
  expect(await seriousProblems(page), "/account").toEqual([]);
  await page.context().close();
});

test("UX03_keyboardOnlyUseSkipsToContentAndMovesThroughTheNavigation", async ({ browser }) => {
  const page = await signedIn(browser, "/dispatch");
  await expect(page.getByRole("heading", { level: 1, name: "Dispatch board" })).toBeVisible();
  const focused = () => page.evaluate(() => document.activeElement?.textContent?.trim() ?? "");

  // The first Tab reaches the skip link, which becomes visible; Enter moves focus to the page content.
  await page.keyboard.press("Tab");
  expect(await focused()).toBe("Skip to content");
  await expect(page.getByRole("link", { name: "Skip to content" })).toBeInViewport();
  await page.keyboard.press("Enter");
  await expect.poll(() => page.evaluate(() => document.activeElement?.id)).toBe("main");

  // From the top, Tab reaches the navigation; the focused link has a visible outline.
  await page.goto("/dispatch");
  let steps = 0;
  while ((await focused()) !== "Account" && steps < 20) {
    await page.keyboard.press("Tab");
    steps++;
  }
  expect(await focused()).toBe("Account");
  const outline = await page.evaluate(() => getComputedStyle(document.activeElement as Element).outlineStyle);
  expect(outline).toBe("solid");
  await page.keyboard.press("Enter");
  await page.waitForURL((url) => url.pathname === "/account");
  await expect(page.getByRole("navigation", { name: "Main" }).getByRole("link", { name: "Account" })).toHaveAttribute(
    "aria-current",
    "page",
  );
  await expect(
    page.getByRole("navigation", { name: "Main" }).getByRole("link", { name: "Dispatch", exact: true }),
  ).not.toHaveAttribute("aria-current", "page");
  await page.context().close();
});

// PB-01: the Dispatch Desk shell fits at the three reference sizes: no sideways page scrolling, navigation and
// the person reachable, the current page marked. Screenshots are kept in the CI e2e report for review.
test("UX09_shellFitsWithoutSideScrollingAtDesktopTabletAndPhoneWidths", async ({ browser }) => {
  for (const viewport of [
    { width: 1350, height: 950 },
    { width: 1024, height: 768 },
    { width: 390, height: 844 },
  ]) {
    const page = await signedIn(browser, "/dispatch", viewport);
    await expect(page.getByRole("heading", { level: 1, name: "Dispatch board" })).toBeVisible();
    const where = `${viewport.width}px`;
    const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
    expect(overflow, `${where}: page scrolls sideways`).toBeLessThanOrEqual(0);
    const nav = page.getByRole("navigation", { name: "Main" });
    await expect(nav.getByRole("link", { name: "Dispatch", exact: true }), where).toHaveAttribute("aria-current", "page");
    await expect(nav.getByRole("link", { name: "Account" }), where).toBeVisible();
    // At 760 px and below Sign out sits in the account menu (PB-02).
    const toggle = page.getByTestId("account-toggle");
    if (await toggle.isVisible()) await toggle.click();
    await expect(page.getByRole("link", { name: "Sign out" }), where).toBeVisible();
    // The navy frame and the green current-page bar come from the tokens, not inline styles (CSP).
    const header = await page.locator("header.app-header").evaluate((e) => getComputedStyle(e).backgroundColor);
    expect(header, where).toBe("rgb(16, 39, 58)");
    const bar = await nav
      .getByRole("link", { name: "Dispatch", exact: true })
      .evaluate((e) => getComputedStyle(e, "::after").backgroundColor);
    expect(bar, where).toBe("rgb(104, 225, 191)");
    await page.screenshot({ path: evidencePath(`shell-${viewport.width}.png`), fullPage: true });
    await page.context().close();
  }
});
