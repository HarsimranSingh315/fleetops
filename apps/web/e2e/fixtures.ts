import { expect, test as base, type Browser, type BrowserContext } from "@playwright/test";

/**
 * FND-17 (#21, SEC-14): every browser test fails on a Content Security Policy violation. The nonce CSP is
 * only proven if the real pages (sign-in, sign-out, invitation acceptance) run under it without being
 * blocked. Watches every browser context a test opens, including ones made with browser.newContext().
 */
export const test = base.extend<{ cspGuard: void }>({
  cspGuard: [
    async ({ browser, context }, use) => {
      const violations: string[] = [];
      const watch = async (watched: BrowserContext) => {
        await watched.addInitScript(() => {
          document.addEventListener("securitypolicyviolation", (event) => {
            console.error(`CSP violation: ${event.violatedDirective} blocked ${event.blockedURI || "inline"}`);
          });
        });
        watched.on("console", (message) => {
          const text = message.text();
          if (/CSP violation|Content Security Policy/i.test(text)) {
            violations.push(`${message.location().url}: ${text}`);
          }
        });
      };
      await watch(context);
      const target = browser as Browser & { newContext: Browser["newContext"] };
      const original = target.newContext.bind(browser);
      target.newContext = async (options) => {
        const created = await original(options);
        await watch(created);
        return created;
      };
      await use();
      target.newContext = original;
      expect(violations, "Content Security Policy violations").toEqual([]);
    },
    { auto: true },
  ],
});

export { expect };
