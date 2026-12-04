import { expect, test, type Browser, type BrowserContext, type Page } from "@playwright/test";

// ID-2 (#65) website sign-in tests. They need the test sign-in server (e2e/oidc/test-provider.mjs), the API
// trusting it, and two provisioned test organizations, as set up in the CI "e2e-smoke" job. Synthetic data only.
const enabled = process.env.E2E_SIGN_IN === "1";
const OWNER = "auth0|e2e-owner";
const STRANGER = "auth0|e2e-stranger";
const ORGANIZATION = "E2E Carrier A";
const foreignOrganizationId = process.env.E2E_FOREIGN_ORG_ID ?? "";
const SIGN_IN_HOST = "oidc.fleetops.test";
const COOKIE = "__fleetops_session";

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
  await expect(page.getByText(ORGANIZATION, { exact: true })).toBeVisible();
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

test("SEC13_signOutEverywhereEndsSessionsOnOtherDevices", async ({ browser }) => {
  const laptop = await newSignedInContext(browser, OWNER);
  const phone = await newSignedInContext(browser, OWNER);
  await laptop.page.getByRole("button", { name: "Sign out on every device" }).click();
  await phone.page.goto("/account");
  await expect.poll(() => new URL(phone.page.url()).hostname).toBe(SIGN_IN_HOST);
  await laptop.context.close();
  await phone.context.close();
});
