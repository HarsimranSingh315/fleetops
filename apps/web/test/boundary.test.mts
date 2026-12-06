// FND-17 (#21, SEC-13): which client address the website trusts (boundary.mjs). Expected results by hand.
import assert from "node:assert/strict";
import { describe, it } from "node:test";

import { clientAddress, trustedProxiesFrom } from "../boundary.mjs";

describe("client address boundary", () => {
  it("SEC13_withoutAProxyForwardingHeadersAreIgnored", () => {
    assert.equal(clientAddress("127.0.0.1", "9.9.9.9", 0), "127.0.0.1");
    assert.equal(clientAddress("::ffff:203.0.113.9", "9.9.9.9, 8.8.8.8", 0), "203.0.113.9");
    assert.equal(clientAddress("2001:db8::1", undefined, 0), "2001:db8::1");
  });

  it("SEC13_behindTrustedProxiesTheOutermostTrustedViewWins", () => {
    // The caller wrote 9.9.9.9; the one trusted proxy saw 203.0.113.7.
    assert.equal(clientAddress("10.0.0.5", "9.9.9.9, 203.0.113.7", 1), "203.0.113.7");
    // Two trusted proxies: the outer one saw 203.0.113.7 and the inner one added the outer one's address.
    assert.equal(clientAddress("10.0.0.5", "9.9.9.9, 203.0.113.7, 10.0.0.4", 2), "203.0.113.7");
    assert.equal(clientAddress("10.0.0.5", ["9.9.9.9", "203.0.113.7"], 1), "203.0.113.7");
  });

  it("SEC13_missingOrBrokenEntriesFallBackToTheConnection", () => {
    assert.equal(clientAddress("10.0.0.5", undefined, 1), "10.0.0.5");
    assert.equal(clientAddress("10.0.0.5", "not-an-address", 1), "10.0.0.5");
    assert.equal(clientAddress("10.0.0.5", "203.0.113.7", 3), "10.0.0.5");
    assert.equal(clientAddress(undefined, "garbage", 1), "unknown");
  });

  it("SEC13_theTrustedProxySettingMustBeAWholeNumber", () => {
    assert.equal(trustedProxiesFrom(undefined), 0);
    assert.equal(trustedProxiesFrom("2"), 2);
    for (const bad of ["-1", "two", "1.5", "999"]) {
      assert.throws(() => trustedProxiesFrom(bad), /whole number/, bad);
    }
  });
});
