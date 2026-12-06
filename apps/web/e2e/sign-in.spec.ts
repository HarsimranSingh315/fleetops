import type { Browser, BrowserContext, Page } from "@playwright/test";

import { expect, test } from "./fixtures";

// ID-2 (#65) website sign-in tests. They need the test sign-in server (e2e/oidc/test-provider.mjs), the API
// trusting it, and two provisioned test organizations, as set up in the CI "e2e-smoke" job. Synthetic data only.
const enabled = process.env.E2E_SIGN_IN === "1";
const OWNER = "auth0|e2e-owner";
const STRANGER = "auth0|e2e-stranger";
const ORGANIZATION = "E2E Carrier A";
const foreignOrganizationId = process.env.E2E_FOREIGN_ORG_ID ?? "";
const SIGN_IN_HOST = "oidc.fleetops.test";
const COOKIE = "__fleetops_session";
const EVENTS_URL = process.env.E2E_OIDC_EVENTS_URL ?? "http://localhost:4000/__test/events";
const apiUp = process.env.EXPECT_API_UP === "1";

type ProviderEvents = { refreshed: number; refreshTokenReused: number; grantRevoked: number; refreshTokenRevoked: number; tokenErrors: number };
async function providerEvents(): Promise<ProviderEvents> {
  const response = await fetch(EVENTS_URL);
  return (await response.json()) as ProviderEvents;
}

// One account signs in many times and "sign out everywhere" ends all its sessions, so these run in order,
// on the desktop project only.
test.describe.configure({ mode: "serial" });
test.beforeEach(({}, testInfo) => {
  test.skip(!enabled, "Needs the test sign-in server and the API (set E2E_SIGN_IN=1)");
  test.skip(testInfo.project.name !== "desktop", "Sign-in flows run once, on desktop");
});

async function signIn(page: Page, subject: string) {
  await page.goto("/account");
  await expect.poll(() => new URL(page.url()).hostname).toBe(SIGN_IN_HOST);
  await page.fill('input[name="login"]', subject);
  await page.fill('input[name="password"]', "synthetic-test-only");
  await page.click('button[type="submit"]');
  await page.waitForURL((url) => url.host === new URL(test.info().project.use.baseURL!).host && url.pathname === "/account");
}

async function newSignedInContext(browser: Browser, subject: string): Promise<{ context: BrowserContext; page: Page }> {
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  const page = await context.newPage();
  await signIn(page, subject);
  return { context, page };
}

function sameOriginHeaders() {
  return { Origin: new URL(test.info().project.use.baseURL!).origin };
}

test("PLT03_signedOutVisitorIsSentToSignInWithPkce", async ({ browser }) => {
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  const page = await context.newPage();
  const login = page.waitForRequest((r) => new URL(r.url()).hostname === SIGN_IN_HOST && new URL(r.url()).pathname === "/auth");
  await page.goto("/account");
  const params = new URL((await login).url()).searchParams;
  expect(params.get("code_challenge_method")).toBe("S256");
  expect(params.get("state")).toBeTruthy();
  expect(params.get("nonce")).toBeTruthy();
  expect(params.get("prompt")).toBe("login");
  await context.close();
});

test("PLT03_ownerSignsInAndSeesTheirOrganization", async ({ browser }) => {
  const { context, page } = await newSignedInContext(browser, OWNER);
  await expect(page.getByTestId("display-name")).toBeVisible();
  // The top bar (FND-18) also names the organization: check the Account page itself.
  await expect(page.getByRole("main").getByText(ORGANIZATION, { exact: true })).toBeVisible();
  await expect(page.getByText("Owner", { exact: true })).toBeVisible();
  await context.close();
});

test("SEC13_sessionCookieIsHttpOnlySecureLaxAndNoTokensReachTheBrowser", async ({ browser }) => {
  const { context, page } = await newSignedInContext(browser, OWNER);
  const cookies = await context.cookies();
  const session = cookies.find((c) => c.name === COOKIE);
  expect(session, "session cookie").toBeTruthy();
  expect(session!.httpOnly).toBe(true);
  expect(session!.secure).toBe(true);
  expect(session!.sameSite).toBe("Lax");
  // Only an encrypted reference to the server-side session, never the tokens themselves.
  expect(session!.value.length).toBeLessThan(400);
  const inBrowser = await page.evaluate(() => ({
    local: Object.keys(window.localStorage),
    session: Object.keys(window.sessionStorage),
    cookies: document.cookie,
  }));
  expect(inBrowser.local).toEqual([]);
  expect(inBrowser.session).toEqual([]);
  expect(inBrowser.cookies).not.toContain(COOKIE);
  expect(await page.content()).not.toMatch(/eyJ[A-Za-z0-9_-]{10,}\.eyJ/);
  const tokenRoute = await page.request.get("/auth/access-token");
  expect(tokenRoute.status()).not.toBe(200);
  await context.close();
});

test("PLT02_ownerSelectsTheirOrganization", async ({ browser }) => {
  const { context, page } = await newSignedInContext(browser, OWNER);
  await page.getByRole("button", { name: `Switch to ${ORGANIZATION}` }).click();
  await expect(page.getByTestId("selected-organization")).toBeVisible();
  await context.close();
});

test("PLT02_anotherTenantsOrganizationIsRefused", async ({ browser }) => {
  test.skip(!foreignOrganizationId, "Set E2E_FOREIGN_ORG_ID");
  const { context, page } = await newSignedInContext(browser, OWNER);
  const response = await page.request.post("/api/session/organization", {
    form: { organizationId: foreignOrganizationId },
    headers: sameOriginHeaders(),
  });
  expect(response.url()).toContain("/account?error=organization");
  await page.goto("/account");
  await expect(page.getByTestId("selected-organization")).toHaveCount(0);
  await context.close();
});

test("SEC13_crossSitePostsAreRefused", async ({ browser }) => {
  const { context, page } = await newSignedInContext(browser, OWNER);
  const evil = { Origin: "https://attacker.example" };
  const switchOrg = await page.request.post("/api/session/organization", {
    form: { organizationId: "00000000-0000-0000-0000-000000000000" },
    headers: evil,
    maxRedirects: 0,
  });
  expect(switchOrg.status()).toBe(403);
  const everywhere = await page.request.post("/api/session/sign-out-everywhere", { headers: evil, maxRedirects: 0 });
  expect(everywhere.status()).toBe(403);
  // Still signed in: the refused request changed nothing.
  await page.goto("/account");
  await expect(page.getByTestId("display-name")).toBeVisible();
  await context.close();
});

test("PLT03_unknownIdentitySeesTheNoAccessPage", async ({ browser }) => {
  const { context, page } = await newSignedInContext(browser, STRANGER);
  await expect(page.getByTestId("no-access")).toBeVisible();
  await context.close();
});

test("SEC13_cookieFromASignedOutSessionCannotBeReused", async ({ browser }) => {
  const { context, page } = await newSignedInContext(browser, OWNER);
  const saved = (await context.cookies()).filter((c) => c.name === COOKIE);
  expect(saved).toHaveLength(1);
  await page.goto("/auth/logout");
  await context.close();

  const replay = await browser.newContext({ ignoreHTTPSErrors: true });
  await replay.addCookies(saved);
  const again = await replay.newPage();
  await again.goto("/account");
  await expect.poll(() => new URL(again.url()).hostname).toBe(SIGN_IN_HOST);
  await replay.close();
});

test("SEC13_overlappingRequestsWithRefreshTokenRotationKeepTheSessionWorking", async ({ browser }) => {
  // CI gives 30-second access tokens (less than the 60-second refresh margin), so every request below
  // refreshes and rotates the refresh token, while the rolling middleware and an organization switch write
  // the session at the same time. A stale refresh token reaching the sign-in server would be refused and
  // revoke the whole grant, signing the person out.
  const before = await providerEvents();
  const { context, page } = await newSignedInContext(browser, OWNER);
  const organizationId = apiUp ? await page.locator('input[name="organizationId"]').first().inputValue().catch(() => "") : "";
  for (let round = 0; round < 3; round += 1) {
    const requests: Promise<unknown>[] = Array.from({ length: 8 }, () => page.request.get("/account", { maxRedirects: 0 }));
    if (organizationId) {
      requests.push(page.request.post("/api/session/organization", { form: { organizationId }, headers: sameOriginHeaders(), maxRedirects: 0 }));
    }
    const responses = (await Promise.all(requests)) as { status(): number }[];
    for (const response of responses) {
      expect([200, 303]).toContain(response.status());
    }
  }
  await page.goto("/account");
  expect(new URL(page.url()).pathname).toBe("/account");
  if (apiUp) {
    await expect(page.getByTestId("display-name")).toBeVisible();
    if (organizationId) await expect(page.getByTestId("selected-organization")).toBeVisible();
  }
  const after = await providerEvents();
  expect(after.refreshed - before.refreshed, "refresh tokens were rotated").toBeGreaterThan(0);
  expect(after.refreshTokenReused - before.refreshTokenReused, "a stale refresh token was reused").toBe(0);
  expect(after.grantRevoked - before.grantRevoked, "the grant was revoked").toBe(0);
  await context.close();
});

test("SEC13_logoutRedirectCarriesNoIdToken", async ({ browser }) => {
  const { context, page } = await newSignedInContext(browser, OWNER);
  const response = await page.request.get("/auth/logout", { maxRedirects: 0 });
  expect(response.status()).toBeGreaterThanOrEqual(300);
  expect(response.status()).toBeLessThan(400);
  const location = new URL(response.headers()["location"] ?? "http://missing.invalid/");
  expect(location.hostname).toBe(SIGN_IN_HOST);
  expect(location.searchParams.has("id_token_hint")).toBe(false);
  expect(location.searchParams.get("client_id")).toBe("fleetops-web-e2e");
  expect(location.toString()).not.toMatch(/eyJ[A-Za-z0-9_-]{10,}/);
  await context.close();
});

test("SEC13_signOutEverywhereEndsSessionsOnOtherDevicesAndRevokesTheirRefreshTokens", async ({ browser }) => {
  const laptop = await newSignedInContext(browser, OWNER);
  const phone = await newSignedInContext(browser, OWNER);
  const before = await providerEvents();
  await laptop.page.getByRole("button", { name: "Sign out on every device" }).click();
  await phone.page.goto("/account");
  await expect.poll(() => new URL(phone.page.url()).hostname).toBe(SIGN_IN_HOST);
  const after = await providerEvents();
  // One refresh token per device was revoked at the sign-in server.
  expect(after.refreshTokenRevoked - before.refreshTokenRevoked).toBeGreaterThanOrEqual(2);
  await laptop.context.close();
  await phone.context.close();
});
