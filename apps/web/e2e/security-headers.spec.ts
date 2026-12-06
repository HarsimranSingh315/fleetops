import type { APIResponse } from "@playwright/test";

import { expect, test } from "./fixtures";

// FND-17 (#21, SEC-14): the header scan for the website, on the production build. Every kind of answer:
// pages, redirects (sign-in), the 404 page, static files, and form endpoints refusing a request. Expected
// values are written by hand.
test.beforeEach(({}, testInfo) => {
  test.skip(testInfo.project.name !== "desktop", "Headers are the same for every browser; checked once");
});

const STATIC = {
  "x-content-type-options": "nosniff",
  "x-frame-options": "DENY",
  "permissions-policy": "camera=(), microphone=(), geolocation=(), payment=(), usb=()",
  "cross-origin-opener-policy": "same-origin",
};

function expectStaticHeaders(response: APIResponse, label: string, referrer = "strict-origin-when-cross-origin") {
  const headers = response.headers();
  for (const [name, value] of Object.entries(STATIC)) {
    expect(headers[name], `${label}: ${name}`).toBe(value);
  }
  expect(headers["referrer-policy"], `${label}: referrer-policy`).toBe(referrer);
}

function expectPolicy(response: APIResponse, label: string) {
  const csp = response.headers()["content-security-policy"] ?? "";
  expect(csp, `${label}: content-security-policy`).toMatch(/script-src 'self' 'nonce-[A-Za-z0-9+/=]+' 'strict-dynamic'/);
  for (const directive of ["object-src 'none'", "base-uri 'none'", "frame-ancestors 'none'", "form-action 'self'"]) {
    expect(csp, `${label}: ${directive}`).toContain(directive);
  }
  expect(csp, `${label}: no unsafe sources in production`).not.toMatch(/unsafe-inline|unsafe-eval/);
}

test("SEC14_everyWebsiteAnswerCarriesTheSecurityHeaders", async ({ request }) => {
  const nonces = new Set<string>();
  const pages: [string, number[], string?][] = [
    ["/", [200]],
    ["/account", [200, 302, 303, 307]],
    ["/invitations/accept", [200], "same-origin"],
    ["/no-such-page", [404]],
  ];
  for (const [path, statuses, referrer] of pages) {
    const response = await request.get(path, { maxRedirects: 0 });
    expect(statuses, `${path} status`).toContain(response.status());
    expectStaticHeaders(response, path, referrer);
    expectPolicy(response, path);
    nonces.add((response.headers()["content-security-policy"] ?? "").match(/'nonce-([^']+)'/)?.[1] ?? "");
  }
  expect(nonces.size, "a new nonce for every answer").toBe(pages.length);

  // Starting sign-in is a redirect to the identity provider: it carries the headers too.
  const signIn = await request.get("/auth/login", { maxRedirects: 0 });
  expect([302, 307, 503]).toContain(signIn.status());
  expectStaticHeaders(signIn, "/auth/login");
  expectPolicy(signIn, "/auth/login");

  // A form endpoint refusing a cross-site request.
  const refused = await request.post("/api/session/invitations/open", { headers: { Origin: "https://evil.example" }, data: {} });
  expect(refused.status()).toBe(403);
  expectStaticHeaders(refused, "refused form post");
  expectPolicy(refused, "refused form post");

  // Static files: the static headers (no CSP needed: they are not documents).
  const home = await (await request.get("/")).text();
  const asset = home.match(/\/_next\/static\/[^"']+\.(?:js|css)/)?.[0];
  expect(asset, "a static file on the home page").toBeTruthy();
  const file = await request.get(asset!);
  expect(file.status()).toBe(200);
  expectStaticHeaders(file, asset!);
});

test("SEC14_pagesRunUnderTheNonceCspInARealBrowser", async ({ page }) => {
  // Every script on the page carries this answer's nonce; the CSP guard fails the test on any violation.
  const response = await page.goto("/");
  const nonce = (response!.headers()["content-security-policy"] ?? "").match(/'nonce-([^']+)'/)?.[1];
  expect(nonce).toBeTruthy();
  const scripts = await page.locator("script").evaluateAll((all) => all.map((s) => (s as HTMLScriptElement).nonce));
  expect(scripts.length).toBeGreaterThan(0);
  expect(scripts.every((value) => value === nonce), "every script has this answer's nonce").toBe(true);
  // Hydrated: React attached to the page (Next.js marks the root once its client code has run).
  await expect.poll(() => page.evaluate(() => typeof (window as unknown as { next?: unknown }).next !== "undefined")).toBe(true);
});
