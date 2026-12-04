import AxeBuilder from "@axe-core/playwright";
import { expect, test } from "@playwright/test";

// FND-04 smoke tests. When the API and database are running (as in CI), set EXPECT_API_UP=1.
const expectApiUp = process.env.EXPECT_API_UP === "1";

test("FND04 status page loads with its heading and both checks", async ({ page }) => {
  await page.goto("/");
  await expect(page.getByRole("heading", { level: 1, name: "System status" })).toBeVisible();
  await expect(page.getByTestId("status-api")).toBeVisible();
  await expect(page.getByTestId("status-database")).toBeVisible();
});

test("FND04 shows API and database up when both run", async ({ page }) => {
  test.skip(!expectApiUp, "Needs the API and database (set EXPECT_API_UP=1)");
  await page.goto("/");
  await expect(page.getByTestId("status-api")).toHaveText("Up");
  await expect(page.getByTestId("status-database")).toHaveText("Up");
});

test("ADR014 nothing sensitive is stored in the browser", async ({ page }) => {
  await page.goto("/");
  const stored = await page.evaluate(() => ({
    local: Object.keys(window.localStorage),
    session: Object.keys(window.sessionStorage),
    cookies: document.cookie,
  }));
  expect(stored.local).toEqual([]);
  expect(stored.session).toEqual([]);
  expect(stored.cookies).toBe("");
});

test("UX03 status page has no serious accessibility problems", async ({ page }) => {
  await page.goto("/");
  const results = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa", "wcag21aa", "wcag22aa"]).analyze();
  const serious = results.violations.filter((v) => v.impact === "serious" || v.impact === "critical");
  expect(serious.map((v) => `${v.id}: ${v.help}`)).toEqual([]);
});
