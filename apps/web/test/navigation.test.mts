// PB-01 (#94): the main navigation follows the selected membership's permissions from /me. It only hides links;
// the server still authorizes every page and call.
import assert from "node:assert/strict";
import { describe, it } from "node:test";

import { landingAfterSwitch, mainNavigation } from "../src/lib/navigation.ts";

const labels = (permissions: string[] | null) => mainNavigation(permissions).map((item) => item.label);

describe("main navigation", () => {
  it("UX04_navigationListsOnlyPagesTheMembershipCanOpen", () => {
    assert.deepEqual(labels(["profile.read", "loads.view"]), ["Action required", "Dispatch", "Account"]);
    // A driver (profile and leave only) and a suspended organization without loads.view get no Dispatch link.
    assert.deepEqual(labels(["profile.read", "membership.leave"]), ["Account"]);
    assert.deepEqual(labels([]), ["Account"]);
  });

  it("UX04_withoutASelectedOrganizationEveryPageIsListed", () => {
    // Each page shows its own "choose an organization" state, so nothing is hidden before the choice.
    assert.deepEqual(labels(null), ["Action required", "Dispatch", "Account"]);
  });

  it("UX04_navigationLinksStayOnThisSite", () => {
    for (const item of mainNavigation(null)) assert.match(item.href, /^\/[a-z]/);
  });
});

describe("landing after an organization switch", () => {
  it("UX04_switchingToAMembershipWithoutDispatchLandsOnAccount", () => {
    assert.equal(landingAfterSwitch("/dispatch", ["profile.read", "membership.leave"]), "/account");
    assert.equal(landingAfterSwitch("/dispatch", ["profile.read", "loads.view"]), "/dispatch");
    assert.equal(landingAfterSwitch("/work", ["profile.read", "loads.view"]), "/work");
    assert.equal(landingAfterSwitch("/work", ["profile.read"]), "/account");
    assert.equal(landingAfterSwitch("/account", []), "/account");
  });

  it("UX04_switchLandingIsAlwaysANavigationPage", () => {
    assert.equal(landingAfterSwitch("https://attacker.example/", ["loads.view"]), "/account");
    assert.equal(landingAfterSwitch("/dispatch/../admin", ["loads.view"]), "/account");
  });
});
