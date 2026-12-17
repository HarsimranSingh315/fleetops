import type { Browser, Page } from "@playwright/test";

import { evidencePath } from "./evidence";
import { expect, test } from "./fixtures";

// PB-01 hardening (Codex review of #185): the signed-in shell with a 60-character organization name, a long person
// name and email, five organizations (owner, driver, accounting, dispatcher, suspended), widths from 320 to 1920
// px, reflow, keyboard and organization switching. One synthetic person provisioned in CI for these tests only.
const enabled = process.env.E2E_SIGN_IN === "1";
const SUBJECT = "auth0|e2e-shell-multi";
const SIGN_IN_HOST = "oidc.fleetops.test";
const LONG_ORG = "Northern Prairie Cross-Border Refrigerated Logistics Ltd. AB"; // 60 characters
const PERSON = "Gurpreet Kaur Sandhu-Wellington Montgomery-Alexandrovna Smith";
const EMAIL = "gurpreet.kaur.sandhu-wellington.montgomery@long-synthetic-carrier.example.test";
const DRIVER_ORG = "E2E Shell Driver Carrier";
const ACCOUNTING_ORG = "E2E Shell Accounting Carrier";
const DISPATCHER_ORG = "E2E Shell Dispatcher Carrier";
const SUSPENDED_ORG = "E2E Shell Suspended Carrier";

test.describe.configure({ mode: "serial" });
test.beforeEach(({}, testInfo) => {
  test.skip(!enabled, "Needs the test sign-in server and the API (set E2E_SIGN_IN=1)");
  test.skip(testInfo.project.name !== "desktop", "Widths are set inside each test; runs once, in the desktop project");
});

async function signedIn(browser: Browser, viewport = { width: 1350, height: 900 }): Promise<Page> {
  const context = await browser.newContext({ ignoreHTTPSErrors: true, viewport });
  const page = await context.newPage();
  await page.goto("/account");
  await expect.poll(() => new URL(page.url()).hostname).toBe(SIGN_IN_HOST);
  await page.fill('input[name="login"]', SUBJECT);
  await page.fill('input[name="password"]', "synthetic-test-only");
  await page.click('button[type="submit"]');
  await page.waitForURL((url) => url.host === new URL(test.info().project.use.baseURL!).host);
  return page;
}

/** At 760 px and below the organization and profile controls sit behind one button (PB-02). */
async function openAccountMenu(page: Page) {
  const toggle = page.getByTestId("account-toggle");
  if (await toggle.isVisible()) {
    if ((await toggle.getAttribute("aria-expanded")) !== "true") await toggle.click();
    await expect(toggle).toHaveAttribute("aria-expanded", "true");
  }
}

/** Switches with the shell's own control and returns the path the switch landed on. */
async function switchTo(page: Page, organization: string): Promise<string> {
  await openAccountMenu(page);
  const select = page.getByLabel("Organization");
  const option = select.locator("option", { hasText: organization });
  await select.selectOption({ label: (await option.textContent())!.trim() });
  await page.getByRole("button", { name: "Change organization" }).click();
  await page.waitForURL((url) => !url.pathname.startsWith("/api/"));
  await openAccountMenu(page);
  await expect(page.getByTestId("shell-organization")).toBeVisible();
  return new URL(page.url()).pathname;
}

const navLabels = (page: Page) => page.getByRole("navigation", { name: "Main" }).getByRole("link").allTextContents();

/** Problems a person would see: sideways scrolling, controls outside the screen, text cut off inside its box. */
async function layoutProblems(page: Page): Promise<string[]> {
  return page.evaluate(() => {
    const found: string[] = [];
    const overflow = document.documentElement.scrollWidth - document.documentElement.clientWidth;
    if (overflow > 0) found.push(`page scrolls sideways by ${overflow}px`);
    for (const el of document.querySelectorAll<HTMLElement>("header a, header button, header select, header label, header .org-name, header .person")) {
      // The account-menu button exists only at 760 px and below; wider, the CSS hides it on purpose.
      if (el.dataset.testid === "account-toggle" && getComputedStyle(el).display === "none") continue;
      const box = el.getBoundingClientRect();
      const name = `${el.tagName.toLowerCase()} "${(el.textContent ?? "").trim().slice(0, 24)}"`;
      if (box.width === 0 || box.height === 0) found.push(`${name} is hidden`);
      else if (box.left < -0.5 || box.right > window.innerWidth + 0.5) found.push(`${name} is outside the screen`);
      // A native select shortens its shown value on purpose (the full name is in its list), so skip it here.
      if (el.tagName !== "SELECT" && el.scrollWidth > el.clientWidth + 1) found.push(`${name} is cut off`);
    }
    return found;
  });
}

test("UX09_longNamesFitTheShellFrom320To1920PxIncludingReflowAt200PercentZoom", async ({ browser }) => {
  const page = await signedIn(browser);
  expect(await switchTo(page, LONG_ORG)).toBe("/dispatch");
  // 640 px is a 1280 px screen at 200% zoom and 320 px the same screen at 400% (WCAG 1.4.10 reflow).
  for (const width of [320, 390, 640, 768, 1024, 1350, 1920]) {
    await page.setViewportSize({ width, height: 900 });
    await page.goto("/dispatch");
    await expect(page.getByRole("heading", { level: 1, name: "Dispatch board" })).toBeVisible();
    if (width <= 760) {
      // The folded menu names the full organization for screen readers, then shows every control when opened.
      await expect(page.getByTestId("account-toggle")).toHaveAttribute("aria-label", `Account menu, ${LONG_ORG}`);
      await openAccountMenu(page);
    }
    expect(await layoutProblems(page), `${width}px`).toEqual([]);
    await expect(page.getByTestId("shell-person"), `${width}px`).toHaveText(PERSON);
    await expect(page.getByLabel("Organization").locator("option:checked"), `${width}px`).toHaveText(LONG_ORG);
    await expect(page.getByRole("navigation", { name: "Main" }).getByRole("link", { name: "Dispatch", exact: true })).toHaveAttribute(
      "aria-current",
      "page",
    );
    await page.screenshot({ path: evidencePath(`shell-long-names-${width}.png`), fullPage: true });
  }
  // The account page shows the long email; it must wrap too.
  await page.setViewportSize({ width: 320, height: 900 });
  await page.goto("/account");
  await expect(page.getByText(EMAIL)).toBeVisible();
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
  expect(overflow, "account page at 320px").toBeLessThanOrEqual(0);
  await page.context().close();
});

test("UX04_switchingOrganizationsShowsEachRolesNavigationAndNeverLandsOnAPageItCannotOpen", async ({ browser }) => {
  const page = await signedIn(browser);
  // Driver: profile only. The switch form asks for the dispatch board; the shell lands on Account instead.
  expect(await switchTo(page, DRIVER_ORG)).toBe("/account");
  expect(await navLabels(page)).toEqual(["Account"]);
  // Opening the board directly still shows its own no-permission state (the server decides, not the menu).
  await page.goto("/dispatch");
  await expect(page.getByTestId("board-not-allowed").or(page.getByTestId("no-access"))).toBeVisible();

  // The work list needs loads.view too: the driver gets its own no-permission state there.
  await page.goto("/work");
  await expect(page.getByTestId("work-not-allowed")).toBeVisible();

  for (const [organization, landing] of [
    [ACCOUNTING_ORG, "/dispatch"],
    [DISPATCHER_ORG, "/dispatch"],
    [LONG_ORG, "/dispatch"],
  ] as const) {
    expect(await switchTo(page, organization), organization).toBe(landing);
    expect(await navLabels(page), organization).toEqual(["Action required", "Dispatch", "Account"]);
    await expect(page.getByTestId("shell-organization")).toContainText(organization);
  }

  // Suspended: read only, so the board is still listed; the list marks the organization as suspended.
  await expect(page.getByLabel("Organization").locator("option", { hasText: SUSPENDED_ORG })).toHaveText(
    `${SUSPENDED_ORG} (suspended)`,
  );
  expect(await switchTo(page, SUSPENDED_ORG)).toBe("/dispatch");
  expect(await navLabels(page)).toEqual(["Action required", "Dispatch", "Account"]);

  // And back to the driver: Dispatch disappears again (no stale navigation from the previous organization).
  expect(await switchTo(page, DRIVER_ORG)).toBe("/account");
  expect(await navLabels(page)).toEqual(["Account"]);
  await page.context().close();
});

test("UX03_keyboardReachesEveryShellControlWithVisibleFocusOnAPhone", async ({ browser }) => {
  const page = await signedIn(browser, { width: 390, height: 844 });
  await switchTo(page, LONG_ORG);
  await page.goto("/dispatch");
  const focusedNow = () =>
    page.evaluate(() => {
      const el = document.activeElement as HTMLElement | null;
      if (!el || el === document.body) return null;
      const box = el.getBoundingClientRect();
      const style = getComputedStyle(el);
      return {
        name: el.tagName === "SELECT" ? "Organization select" : el.dataset.testid === "account-toggle" ? "Account menu" : (el.textContent ?? "").trim(),
        inHeaderOrSkip: !!el.closest("header") || el.classList.contains("skip-link"),
        outline: style.outlineStyle,
        onScreen: box.right <= window.innerWidth + 0.5 && box.left >= -0.5,
      };
    });
  const reached: string[] = [];
  const walk = async (wanted: string[]) => {
    for (let step = 0; step < 15 && !wanted.every((w) => reached.includes(w)); step++) {
      await page.keyboard.press("Tab");
      const focused = await focusedNow();
      if (!focused || !focused.inHeaderOrSkip) continue;
      expect(focused.outline, `${focused.name} focus is visible`).toBe("solid");
      expect(focused.onScreen, `${focused.name} is on screen`).toBe(true);
      if (!reached.includes(focused.name)) reached.push(focused.name);
      if (focused.name === "Account menu" && wanted.includes("Account menu") && !wanted.includes("Sign out")) return;
    }
  };
  // First pass: skip link, navigation, then the folded menu's button.
  await walk(["Skip to content", "Action required", "Dispatch", "Account", "Account menu"]);
  expect(reached).toEqual(expect.arrayContaining(["Skip to content", "Action required", "Dispatch", "Account", "Account menu"]));
  // Enter opens it; Tab then reaches the organization switch and Sign out; Esc closes it and keeps focus on the button.
  await page.keyboard.press("Enter");
  await expect(page.getByTestId("account-toggle")).toHaveAttribute("aria-expanded", "true");
  await walk(["Organization select", "Change organization", "Sign out"]);
  expect(reached).toEqual(expect.arrayContaining(["Organization select", "Change organization", "Sign out"]));
  await page.keyboard.press("Escape");
  await expect(page.getByTestId("account-toggle")).toHaveAttribute("aria-expanded", "false");
  await expect(page.getByTestId("account-toggle")).toBeFocused();
  await page.screenshot({ path: evidencePath("shell-menu-closed-390.png") });
  await page.getByTestId("account-toggle").click();
  await page.screenshot({ path: evidencePath("shell-menu-open-390.png") });
  await page.context().close();
});
