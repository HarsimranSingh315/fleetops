import type { Browser, Page } from "@playwright/test";

import { expect, test } from "./fixtures";

// ID-3b (#17) invitation flow end to end: owner invites → email (Mailpit) → invitee sets up a login (fake
// Auth0 management in the test sign-in server) → signs in → accepts → is a member. Synthetic data only.
// Uses the second test organization's owner, so it can't collide with the sign-in tests.
const enabled = process.env.E2E_SIGN_IN === "1" && Boolean(process.env.E2E_MAILPIT_URL);
const MAILPIT = process.env.E2E_MAILPIT_URL ?? "";
const OWNER = "auth0|e2e-owner-b";
const ORGANIZATION = "E2E Carrier B";
const SIGN_IN_HOST = "oidc.fleetops.test";

test.describe.configure({ mode: "serial" });
test.beforeEach(({}, testInfo) => {
  test.skip(!enabled, "Needs the test sign-in server, the API and Mailpit (E2E_SIGN_IN=1, E2E_MAILPIT_URL)");
  test.skip(testInfo.project.name !== "desktop", "Invitation flows run once, on desktop");
});

function baseUrl(): string {
  return test.info().project.use.baseURL!;
}

async function newPage(browser: Browser): Promise<Page> {
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  return context.newPage();
}

/** On the test sign-in server's login form: the login name becomes the subject. */
async function signInAt(page: Page, login: string) {
  await expect.poll(() => new URL(page.url()).hostname).toBe(SIGN_IN_HOST);
  await page.fill('input[name="login"]', login);
  await page.fill('input[name="password"]', "synthetic-test-only");
  await page.click('button[type="submit"]');
  await page.waitForURL((url) => url.host === new URL(baseUrl()).host);
}

async function ownerInvites(browser: Browser, email: string): Promise<Page> {
  const page = await newPage(browser);
  await page.goto("/account");
  await signInAt(page, OWNER);
  await page.goto("/account");
  const switchButton = page.getByRole("button", { name: `Switch to ${ORGANIZATION}` });
  if (await switchButton.isVisible()) {
    await switchButton.click();
  }
  await page.getByLabel("Email").fill(email);
  await page.getByLabel("Role").selectOption("dispatcher");
  await page.getByRole("button", { name: "Send invitation" }).click();
  await expect(page.getByTestId("account-notice")).toContainText("Invitation sent");
  await expect(page.getByTestId("open-invitations")).toContainText(email);
  return page;
}

/** The invitation email as Mailpit received it. */
async function invitationEmail(email: string): Promise<{ subject: string; text: string }> {
  let id = "";
  await expect
    .poll(async () => {
      const search = await fetch(`${MAILPIT}/api/v1/search?query=${encodeURIComponent(`to:"${email}"`)}`);
      const found = (await search.json()) as { messages?: { ID: string }[] };
      id = found.messages?.[0]?.ID ?? "";
      return id;
    }, { timeout: 15_000 })
    .not.toBe("");
  const message = (await (await fetch(`${MAILPIT}/api/v1/message/${id}`)).json()) as { Subject: string; Text: string };
  return { subject: message.Subject, text: message.Text };
}

function linkIn(text: string): string {
  const match = text.match(/http:\/\/localhost:3000\/invitations\/accept#token=[A-Za-z0-9_-]{43}/);
  expect(match, "accept link in the email").not.toBeNull();
  return match![0];
}

function newEmail(): string {
  return `invitee-${Math.random().toString(36).slice(2, 10)}@example.test`;
}

test("PLT04_newPersonIsInvitedSetsUpALoginAndJoins", async ({ browser, request }) => {
  const email = newEmail();
  const owner = await ownerInvites(browser, email);

  const mail = await invitationEmail(email);
  expect(mail.subject).toBe(`You're invited to ${ORGANIZATION} on FleetOps`);
  expect(mail.text).not.toContain("?token=");
  expect(mail.text).not.toContain(SIGN_IN_HOST);
  const link = linkIn(mail.text);

  // An email scanner fetching the link sends no fragment, so it gets nothing and uses nothing up.
  const scanned = await request.get(link);
  expect(await scanned.text()).not.toContain(link.split("#token=")[1]);

  const invitee = await newPage(browser);
  await invitee.goto(link);
  await expect(invitee.getByTestId("invitation-organization")).toHaveText(ORGANIZATION);
  await expect(invitee.getByTestId("invitation-email")).toHaveText(email);
  expect(invitee.url(), "the token leaves the address bar").not.toContain("token=");

  // "Set up my login": only now is the login and its one-time set-password link created.
  await invitee.getByRole("button", { name: "Set up my login" }).click();
  await invitee.waitForLoadState();
  const problem = await invitee.getByTestId("invitation-problem").textContent({ timeout: 2000 }).catch(() => null);
  expect(problem, `set-up refused at ${invitee.url()}`).toBeNull();
  await expect.poll(() => new URL(invitee.url()).hostname).toBe(SIGN_IN_HOST);
  await invitee.getByLabel("New password").fill("synthetic-test-only");
  await invitee.getByRole("button", { name: "Reset password" }).click();
  await expect(invitee.getByRole("heading", { name: "Password changed" })).toBeVisible();

  // Back to FleetOps, sign in with the new login, accept.
  await invitee.goto("/invitations/accept");
  await invitee.getByRole("link", { name: "I have a login: sign in" }).click();
  await signInAt(invitee, email);
  await expect(invitee).toHaveURL(/\/invitations\/accept$/);
  await invitee.getByRole("button", { name: "Accept invitation" }).click();
  await expect(invitee).toHaveURL(/\/account\?joined=1$/);
  await expect(invitee.getByTestId("account-notice")).toContainText("You joined");
  // The top bar (FND-18) also names the organization: check the Account page itself.
  await expect(invitee.getByRole("main").getByText(ORGANIZATION, { exact: true })).toBeVisible();
  await expect(invitee.getByText("Dispatcher", { exact: true })).toBeVisible();
  await expect(invitee.getByTestId("selected-organization")).toBeVisible();

  // The link works once.
  const again = await newPage(browser);
  await again.goto(link);
  await expect(again.getByTestId("invitation-not-valid")).toBeVisible();

  // The owner no longer sees it as open.
  await owner.goto("/account");
  await expect(owner.getByText(email)).toHaveCount(0);
});

test("PLT04_revokedInvitationCannotBeUsed", async ({ browser }) => {
  const email = newEmail();
  const owner = await ownerInvites(browser, email);
  const link = linkIn((await invitationEmail(email)).text);
  await owner.getByTestId("open-invitations").locator("li", { hasText: email }).getByRole("button", { name: "Revoke" }).click();
  await expect(owner.getByTestId("account-notice")).toContainText("revoked");

  const invitee = await newPage(browser);
  await invitee.goto(link);
  await expect(invitee.getByTestId("invitation-not-valid")).toBeVisible();
  await expect(invitee.getByRole("button", { name: "Set up my login" })).toHaveCount(0);
});

test("PLT04_signedInAsSomeoneElseCannotAccept", async ({ browser }) => {
  const email = newEmail();
  await ownerInvites(browser, email);
  const link = linkIn((await invitationEmail(email)).text);

  const stranger = await newPage(browser);
  await stranger.goto(link);
  await expect(stranger.getByTestId("invitation-organization")).toHaveText(ORGANIZATION);
  await stranger.getByRole("link", { name: "I have a login: sign in" }).click();
  await signInAt(stranger, newEmail());
  // Someone else is signed in: the page explains instead of offering Accept...
  await expect(stranger.getByTestId("invitation-other-person")).toContainText(email);
  await expect(stranger.getByRole("button", { name: "Accept invitation" })).toHaveCount(0);
  // ...and posting anyway is still refused by the API (verified-email check).
  const forced = await stranger.request.post("/api/session/invitations/accept", { headers: { Origin: new URL(baseUrl()).origin } });
  expect(forced.url()).toMatch(/\/invitations\/accept\?error=/);
});
