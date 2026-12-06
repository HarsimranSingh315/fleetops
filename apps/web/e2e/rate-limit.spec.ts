import type { Browser, Page } from "@playwright/test";

import { expect, test } from "./fixtures";

// FND-17 (#21, SEC-13): the limits proven on requests that would otherwise SUCCEED, in a real browser,
// against a website with the real thresholds and a short test window (FLEETOPS_TEST_RATE_LIMIT_WINDOW_SECONDS,
// refused in staging and production). Runs only in its own CI step (E2E_RATE_LIMITS=1), never with the
// test multiplier the main suite uses. Synthetic data only.
const enabled = process.env.E2E_RATE_LIMITS === "1" && Boolean(process.env.E2E_MAILPIT_URL);
const MAILPIT = process.env.E2E_MAILPIT_URL ?? "";
const EVENTS = "http://localhost:4000/__test/events";
const WINDOW_SECONDS = Number(process.env.FLEETOPS_TEST_RATE_LIMIT_WINDOW_SECONDS ?? "0");
const OWNER = "auth0|e2e-owner-b";
const ORGANIZATION = "E2E Carrier B";
const SIGN_IN_HOST = "oidc.fleetops.test";

test.describe.configure({ mode: "serial" });
test.beforeEach(({}, testInfo) => {
  test.skip(!enabled, "Runs in the rate-limit CI step only (E2E_RATE_LIMITS=1)");
  test.skip(testInfo.project.name !== "desktop", "Runs once, on desktop");
});

function baseUrl(): string {
  return test.info().project.use.baseURL!;
}

async function signInAt(page: Page, login: string) {
  await expect.poll(() => new URL(page.url()).hostname).toBe(SIGN_IN_HOST);
  await page.fill('input[name="login"]', login);
  await page.fill('input[name="password"]', "synthetic-test-only");
  await page.click('button[type="submit"]');
}

async function passwordTickets(): Promise<number> {
  return ((await (await fetch(EVENTS)).json()) as { passwordTickets: number }).passwordTickets;
}

async function invitationLink(email: string): Promise<string> {
  let id = "";
  await expect.poll(async () => {
    const found = (await (await fetch(`${MAILPIT}/api/v1/search?query=${encodeURIComponent(`to:"${email}"`)}`)).json()) as { messages?: { ID: string }[] };
    id = found.messages?.[0]?.ID ?? "";
    return id;
  }, { timeout: 15_000 }).not.toBe("");
  const text = ((await (await fetch(`${MAILPIT}/api/v1/message/${id}`)).json()) as { Text: string }).Text;
  const link = text.match(/http:\/\/localhost:3000\/invitations\/accept#token=[A-Za-z0-9_-]{43}/)?.[0];
  expect(link, "accept link").toBeTruthy();
  return link!;
}

/** The invitee's browser holding this invitation (the accept page reads the token from the link). */
async function holder(browser: Browser, link: string): Promise<Page> {
  const page = await (await browser.newContext({ ignoreHTTPSErrors: true })).newPage();
  await page.goto(link);
  await expect(page.getByRole("button", { name: "Set up my login" })).toBeVisible();
  return page;
}

async function setUp(page: Page) {
  return page.request.post("/api/session/invitations/setup", {
    headers: { Origin: new URL(baseUrl()).origin },
    maxRedirects: 0,
  });
}

test("SEC13_loginSetupStopsBeforeAuth0OnceALimitIsReached", async ({ browser }) => {
  test.setTimeout(180_000);
  // The owner invites four new people.
  const owner = await (await browser.newContext({ ignoreHTTPSErrors: true })).newPage();
  await owner.goto("/account");
  await signInAt(owner, OWNER);
  await owner.waitForURL((url) => url.host === new URL(baseUrl()).host);
  await owner.goto("/account");
  const switchButton = owner.getByRole("button", { name: `Switch to ${ORGANIZATION}` });
  if (await switchButton.isVisible()) {
    await switchButton.click();
  }
  const emails = [1, 2, 3, 4].map((n) => `limit-${n}-${Math.random().toString(36).slice(2, 8)}@example.test`);
  for (const email of emails) {
    await owner.getByLabel("Email").fill(email);
    await owner.getByLabel("Role").selectOption("dispatcher");
    await owner.getByRole("button", { name: "Send invitation" }).click();
    await expect(owner.getByTestId("account-notice")).toContainText("Invitation sent");
  }
  const holders: Page[] = [];
  for (const email of emails) {
    holders.push(await holder(browser, await invitationLink(email)));
  }
  const [first, second, third, fourth] = holders as [Page, Page, Page, Page];

  // Per invitation: 3 set-ups go through to Auth0 (one password ticket each); the 4th is refused first.
  const start = await passwordTickets();
  for (let i = 0; i < 3; i++) {
    expect((await setUp(first)).status(), `set-up ${i + 1} of invitation 1`).toBe(303);
  }
  expect(await passwordTickets()).toBe(start + 3);
  const perInvitation = await setUp(first);
  expect(perInvitation.status()).toBe(429);
  expect(Number(perInvitation.headers()["retry-after"])).toBeGreaterThan(0);
  expect(await passwordTickets(), "no Auth0 call once the invitation's limit is reached").toBe(start + 3);

  // Per address: 10 set-ups per window from one address, whatever the invitation (4 used so far).
  for (const page of [second, third]) {
    for (let i = 0; i < 3; i++) {
      expect((await setUp(page)).status()).toBe(303);
    }
  }
  expect(await passwordTickets()).toBe(start + 9);
  const perAddress = await setUp(fourth);
  expect(perAddress.status(), "the 11th set-up from this address").toBe(429);
  expect(Number(perAddress.headers()["retry-after"])).toBeGreaterThan(0);
  expect(await perAddress.text()).toContain("Too many attempts");
  expect(await passwordTickets(), "no Auth0 call once the address limit is reached").toBe(start + 9);
});

test("SEC13_aRealSignInIsRefusedOverTheCallbackLimitAndWorksInAFreshWindow", async ({ browser }) => {
  test.setTimeout(240_000);
  expect(WINDOW_SECONDS, "the CI step sets a short test window").toBeGreaterThan(0);
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  const page = await context.newPage();

  // Use up this address's callback allowance with made-up callbacks.
  let refusedAfter = 0;
  for (let i = 1; i <= 25; i++) {
    const forged = await page.request.get(`/auth/callback?code=forged-${i}&state=forged-${i}`, { maxRedirects: 0 });
    if (forged.status() === 429) {
      refusedAfter = i;
      break;
    }
  }
  expect(refusedAfter, "made-up callbacks are refused within the limit of 20").toBeGreaterThan(0);
  expect(refusedAfter).toBeLessThanOrEqual(21);

  // A real sign-in now: the identity provider accepts the password, but FleetOps refuses the callback.
  const callbacks: { status: number; retryAfter: string | undefined }[] = [];
  page.on("response", (response) => {
    if (new URL(response.url()).pathname === "/auth/callback") {
      callbacks.push({ status: response.status(), retryAfter: response.headers()["retry-after"] });
    }
  });
  await page.goto("/account");
  await signInAt(page, "auth0|e2e-owner");
  await expect(page.getByRole("heading", { name: "Too many attempts" })).toBeVisible();
  expect(callbacks.at(-1)?.status).toBe(429);
  const wait = Number(callbacks.at(-1)?.retryAfter);
  expect(wait).toBeGreaterThan(0);
  expect((await context.cookies()).some((c) => c.name === "__fleetops_session"), "no session").toBe(false);

  // In a fresh window the same sign-in works.
  await page.waitForTimeout((wait + 1) * 1000);
  await page.goto("/account");
  if (new URL(page.url()).hostname === SIGN_IN_HOST) {
    await signInAt(page, "auth0|e2e-owner");
  }
  await page.waitForURL((url) => url.host === new URL(baseUrl()).host && url.pathname === "/account");
  // The top bar (FND-18) also names the organization: check the Account page itself.
  await expect(page.getByRole("main").getByText("E2E Carrier A", { exact: true })).toBeVisible();
  expect((await context.cookies()).some((c) => c.name === "__fleetops_session")).toBe(true);
});
