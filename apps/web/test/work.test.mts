// PB-02 (#94): the Action Required workspace's pure rules. The API decides access, amounts and actions; these tests
// cover how the website reads the URL, writes money and explains what a person can and can't do.
import assert from "node:assert/strict";
import { describe, it } from "node:test";

import {
  ageText,
  apiQuery,
  backQuery,
  DEFAULT_STATE,
  isItemId,
  moneyText,
  nextStep,
  ownershipChoices,
  readState,
  workErrorMessage,
  workHref,
} from "../src/lib/work.ts";

const ITEM = "CHARGES_PENDING:0d4f6c1e-2b7a-4c55-9a51-3f7e8b9c0a12";

describe("work list state in the URL", () => {
  it("UX08_viewsSearchFiltersSortAndPageSurviveTheRoundTripThroughTheUrl", () => {
    const state = readState({ view: "mine", q: "SYN-W", kind: "CHARGE", priority: "high", currency: "USD", code: "POD_MISSING", actionable: "1", sort: "age", page: "2" });
    assert.deepEqual(state, { view: "mine", q: "SYN-W", kind: "CHARGE", priority: "high", currency: "USD", code: "POD_MISSING", actionable: true, sort: "age", page: 2 });
    const href = workHref(state, { item: ITEM });
    assert.deepEqual(readState(Object.fromEntries(new URL(href, "https://x.test").searchParams)), state);
    assert.match(href, /item=CHARGES_PENDING%3A0d4f6c1e/);
    // Opening an item and acting on it keeps everything: the form's "back" field carries the same state.
    assert.deepEqual(backQuery(new URL(href, "https://x.test").search), state);
  });

  it("UX08_unexpectedUrlValuesFallBackToDefaultsAndAreNeverPassedOn", () => {
    assert.deepEqual(readState({ view: "admin", kind: "<script>", priority: "urgent", currency: "usd", code: "x", sort: "name", page: "-1" }), DEFAULT_STATE);
    assert.equal(readState({ q: "a" }).q, "");
    assert.equal(readState({ q: "x".repeat(101) }).q, "");
    assert.equal(readState({ q: "ab\u0007" }).q, "");
    assert.equal(readState({ q: "ab\u0085" }).q, "", "C1 controls are refused like the API does");
    assert.equal(readState({ q: ["a", "b"] }).q, "");
    assert.equal(backQuery("returnTo=https://attacker.example/&view=team").view, "team");
    assert.equal(workHref(DEFAULT_STATE), "/work");
  });

  it("DSP08_searchAndFiltersGoToTheApiAsCheckedValues", () => {
    const query = new URL(apiQuery(readState({ view: "waiting", q: "Prairie", currency: "CAD", actionable: "1" })), "https://api.test").searchParams;
    assert.equal(query.get("view"), "WAITING");
    assert.equal(query.get("q"), "Prairie");
    assert.equal(query.get("currency"), "CAD");
    assert.equal(query.get("actionable"), "true");
    assert.equal(query.get("size"), "25");
    assert.equal(query.get("page"), "0");
  });

  it("UX08_onlyWellFormedItemIdsAreAccepted", () => {
    assert.ok(isItemId(ITEM));
    assert.ok(!isItemId("CHARGES_PENDING:../../admin"));
    assert.ok(!isItemId("x:0d4f6c1e-2b7a-4c55-9a51-3f7e8b9c0a12"));
    assert.ok(!isItemId(undefined));
  });
});

describe("money and time", () => {
  it("UX06_moneyAlwaysShowsItsCurrencyAndIsNeverRoundedThroughFloatingPoint", () => {
    assert.equal(moneyText("2620.00", "CAD"), "CAD 2,620.00");
    assert.equal(moneyText("1234567.5", "USD"), "USD 1,234,567.50");
    assert.equal(moneyText("0.1", "USD"), "USD 0.10");
    assert.equal(moneyText("90071992547409.99", "CAD"), "CAD 90,071,992,547,409.99");
    assert.equal(moneyText("-15.25", "CAD"), "CAD -15.25");
  });

  it("FIN02_blockerAgeIsShownInHoursOrDays", () => {
    assert.equal(ageText(0.4), "under 1 h");
    assert.equal(ageText(5), "5 h");
    assert.equal(ageText(48), "2 d");
    assert.equal(ageText(76), "3 d 4 h");
  });
});

describe("what a person can do, and why not", () => {
  const me = { membershipId: "m-me", permissions: ["loads.view", "work.claim"], active: true };
  const open = { assignedMembershipId: null, permittedActions: ["approve_charge"], responsibleBasis: null };

  it("FIN02_claimIsOfferedOnlyWhenThePersonCanFixTheBlockerAndNobodyHasIt", () => {
    assert.deepEqual(ownershipChoices(open, me, null).claim, { allowed: true });
    assert.match((ownershipChoices({ ...open, permittedActions: [] }, me, null).claim as { why: string }).why, /can't resolve/);
    assert.match((ownershipChoices({ ...open, assignedMembershipId: "m-2" }, me, "Ana").claim as { why: string }).why, /^Ana has this item/);
    assert.match((ownershipChoices(open, { ...me, permissions: ["loads.view"] }, null).claim as { why: string }).why, /can't claim/);
  });

  it("FIN02_giveBackIsOnlyForThePersonWhoHasTheItem", () => {
    assert.deepEqual(ownershipChoices({ ...open, assignedMembershipId: "m-me" }, me, "You").giveBack, { allowed: true });
    assert.equal(ownershipChoices({ ...open, assignedMembershipId: "m-2" }, me, "Ana").giveBack.allowed, false);
    assert.match(
      (ownershipChoices({ ...open, assignedMembershipId: "m-me", responsibleBasis: "problem_responsible" }, me, "You").giveBack as { why: string }).why,
      /through the problem/,
    );
  });

  it("FIN02_explanationsNeverNameARoleThatMightNotSeeTheItem", () => {
    // Owners, admins and managers assign work, but financial items need billing.read too: no role is named.
    const taken = ownershipChoices({ ...open, assignedMembershipId: "m-2" }, me, "Ana").claim as { why: string };
    const noAssign = ownershipChoices(open, me, null).assign as { why: string };
    for (const why of [taken.why, noAssign.why]) assert.doesNotMatch(why, /manager|owner|admin/i);
  });

  it("FIN02_assignNeedsWorkAssignAndASuspendedOrganizationChangesNothing", () => {
    assert.equal(ownershipChoices(open, me, null).assign.allowed, false);
    assert.equal(ownershipChoices(open, { ...me, permissions: ["work.assign"] }, null).assign.allowed, true);
    const suspended = ownershipChoices(open, { ...me, permissions: ["work.claim", "work.assign"], active: false }, null);
    assert.equal(suspended.claim.allowed || suspended.giveBack.allowed || suspended.assign.allowed, false);
  });

  it("UX05_refusalsSayWhatHappenedAndWhatToDo", () => {
    assert.match(workErrorMessage("stale-version"), /changed this item.*try again/);
    assert.match(workErrorMessage("already-assigned"), /took this item/);
    assert.match(workErrorMessage("something-new"), /refused/);
  });

  it("FIN02_onlyStepsTheWebsiteCanDoGetALink", () => {
    assert.deepEqual(nextStep("upload_pod", { loadId: "L1" }), { label: "Upload the POD", href: "/dispatch?pod=L1#pod-panel" });
    assert.equal(nextStep("approve_charge", { loadId: "L1" }).href, null);
    assert.equal(nextStep("release_hold", { loadId: "L1" }).href, null);
  });
});
