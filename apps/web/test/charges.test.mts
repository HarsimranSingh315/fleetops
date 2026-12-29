// PB-02b.1 (#94): charge decisions. The API owns the rules and amounts; these tests cover the website's own parts:
// which charges a work item shows, what a form may send, and how refusals are explained.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { describe, it } from "node:test";

import {
  chargeErrorMessage,
  type ChargeForm,
  chargesForItem,
  chargesShown,
  type ChargeView,
  checkChargeForm,
  checkEvidenceChoice,
  checkNewCharge,
  evidenceChoices,
  evidenceFits,
  keptCookieName,
  type LoadDocument,
  type NewChargeForm,
  newerTerms,
  orderCharges,
  readKeptChargeForm,
  readKeptNewCharge,
  reasonText,
} from "../src/lib/charges.ts";

const charge = (id: string, status: string, changedAt: string, revisesChargeId: string | null = null) =>
  ({ id, status, changedAt, revisesChargeId }) as ChargeView;
const form = (over: Partial<ChargeForm> = {}): ChargeForm => ({
  termsVersion: 1,
  loadId: "0d4f6c1e-2b7a-4c55-9a51-3f7e8b9c0a12",
  chargeId: "1d4f6c1e-2b7a-4c55-9a51-3f7e8b9c0a12",
  expectedVersion: 1,
  // Built at run time: a literal UUID next to "idempotencyKey" looks like a key to the secret scan (SEC-09).
  idempotencyKey: randomUUID(),
  reason: "",
  explanation: "",
  selfApprovalReason: "",
  quantity: "1",
  unitAmount: "1950.00",
  description: "",
  ...over,
});

describe("charges on a work item", () => {
  it("FIN01_itemShowsItsChargesAndRejectedOnesNobodyRevisedYet", () => {
    const all = [
      charge("pending", "proposed", "2026-12-17T10:00:00Z"),
      charge("old-rejected", "rejected", "2026-12-16T10:00:00Z"),
      charge("revision", "proposed", "2026-12-17T11:00:00Z", "old-rejected"),
      charge("open-rejected", "rejected", "2026-12-17T09:00:00Z"),
      charge("approved", "approved", "2026-12-15T10:00:00Z"),
    ];
    assert.deepEqual(
      chargesForItem(all, ["pending"]).map((c) => c.id),
      ["pending", "open-rejected"],
    );
  });
});

describe("charge lists stay complete and bounded", () => {
  it("FIN01_noChargeIsDroppedTheBlockersOwnComeFirstAndTheLoadPageListsEverything", () => {
    const all = [
      ...Array.from({ length: 50 }, (_, i) => charge(`toll-${i}`, "proposed", `2026-12-17T10:${String(i).padStart(2, "0")}:00Z`)),
      charge("rejected-detention", "rejected", "2026-12-18T09:00:00Z"),
      charge("approved-line-haul", "approved", "2026-12-16T10:00:00Z"),
    ];
    const named = all.slice(0, 50).map((c) => c.id);
    const forItem = orderCharges(all, named);
    assert.equal(forItem.length, 51, "every named charge plus the unrevised rejection");
    assert.equal(forItem.at(-1)!.id, "rejected-detention", "the blocker's own charges come before old rejections");
    const forLoad = orderCharges(all, [], true);
    assert.equal(forLoad.length, 52);
    assert.deepEqual(forLoad.slice(0, 2).map((c) => c.id), ["toll-49", "toll-48"], "pending first, newest first");
    assert.equal(forLoad[50]!.id, "rejected-detention");
    assert.equal(forLoad[51]!.id, "approved-line-haul");
  });

  it("FIN01_chargesAreShownTenAtATimeAndNeverMoreThan200", () => {
    assert.equal(chargesShown(undefined), 10);
    assert.equal(chargesShown("20"), 20);
    assert.equal(chargesShown("15"), 20);
    assert.equal(chargesShown("0"), 10);
    assert.equal(chargesShown("999"), 200);
    assert.equal(chargesShown("abc"), 10);
  });

  it("FIN04_revisionsAndChangesCarryTheTermsVersionThePersonSaw", () => {
    assert.equal(checkChargeForm("revise", form({ termsVersion: 2 }), false), null);
    assert.equal(checkChargeForm("revise", form({ termsVersion: -1 }), false), "invalid-request");
    assert.equal(checkChargeForm("update", form({ termsVersion: 0 }), false), "invalid-request");
  });

  it("FIN04_onlyNewerTermsThanTheFormWasOpenedWithAreReported", () => {
    const opened = { termsVersion: 2, currency: "CAD" };
    assert.deepEqual(newerTerms(opened, { termsVersion: 3, currency: "USD" }), { termsVersion: 3, currency: "USD" });
    assert.equal(newerTerms(opened, { termsVersion: 2, currency: "CAD" }), null);
    // Going back can show a page kept from before the change: the older terms never replace the ones in the form.
    assert.equal(newerTerms(opened, { termsVersion: 1, currency: "USD" }), null);
  });
});

describe("charge forms", () => {
  it("FIN04_rejectNeedsAReasonTheApiAcceptsAndOtherNeedsAnExplanation", () => {
    assert.equal(checkChargeForm("reject", form({ reason: "wrong_amount" }), false), null);
    assert.equal(checkChargeForm("reject", form({ reason: "too_expensive" }), false), "invalid-reason");
    assert.equal(checkChargeForm("reject", form({ reason: "other" }), false), "invalid-reason");
    assert.equal(checkChargeForm("reject", form({ reason: "other", explanation: "Customer disputes the hours" }), false), null);
    assert.equal(checkChargeForm("reject", form({ reason: "other", explanation: "x".repeat(301) }), false), "invalid-reason");
  });

  it("FIN04_voidNeedsAReasonAndWithdrawMayHaveOne", () => {
    assert.equal(checkChargeForm("void", form(), false), "invalid-reason");
    assert.equal(checkChargeForm("void", form({ reason: "Billed twice" }), false), null);
    assert.equal(checkChargeForm("withdraw", form(), false), null);
    assert.equal(checkChargeForm("withdraw", form({ reason: "bad\u0007" }), false), "invalid-reason");
  });

  it("FIN04_approvingOnesOwnChargeAsSoleApproverNeedsAReasonOfUpTo200Characters", () => {
    assert.equal(checkChargeForm("approve", form(), false), null);
    assert.equal(checkChargeForm("approve", form(), true), "invalid-reason");
    assert.equal(checkChargeForm("approve", form({ selfApprovalReason: "Only approver this week" }), true), null);
    assert.equal(checkChargeForm("approve", form({ selfApprovalReason: "x".repeat(201) }), true), "invalid-reason");
  });

  it("FIN01_revisedAmountsUseTheApisDecimalShapesAndAreNeverTypedAsATotal", () => {
    assert.equal(checkChargeForm("revise", form({ quantity: "2.5", unitAmount: "120.00" }), false), null);
    assert.equal(checkChargeForm("revise", form({ unitAmount: "1,950.00" }), false), "invalid-charge");
    assert.equal(checkChargeForm("revise", form({ unitAmount: "9999999999999.00" }), false), "invalid-charge");
    assert.equal(checkChargeForm("update", form({ quantity: "1.2345" }), false), "invalid-charge");
    assert.equal(checkChargeForm("revise", form({ quantity: "-1" }), false), "invalid-charge");
  });

  it("FIN04_aFormWithoutValidIdsOrIdempotencyKeyIsRefusedBeforeTheApi", () => {
    assert.equal(checkChargeForm("approve", form({ loadId: "../../x" }), false), "invalid-request");
    assert.equal(checkChargeForm("approve", form({ idempotencyKey: "not-a-uuid" }), false), "invalid-request");
    assert.equal(checkChargeForm("approve", form({ expectedVersion: -1 }), false), "invalid-request");
  });

  it("UX05_chargeRefusalsSayWhatHappenedAndWhatToDo", () => {
    assert.match(chargeErrorMessage("independent-approval-required"), /someone other than/i);
    assert.match(chargeErrorMessage("stale-version"), /changed this charge/);
    assert.match(chargeErrorMessage("unknown-code"), /refused/);
    assert.equal(reasonText("other: Customer disputes the hours"), "Customer disputes the hours");
    assert.equal(reasonText("wrong_amount"), "Wrong amount");
  });
});

const LOAD = "0b1e2a3c-4d5e-4f60-8a71-b2c3d4e5f607";
const STOP = "1c2d3e4f-5a6b-4c7d-8e9f-a0b1c2d3e4f5";
const DOC = "2d3e4f5a-6b7c-4d8e-9fa0-b1c2d3e4f5a6";
const newCharge = (over: Partial<NewChargeForm> = {}): NewChargeForm => ({
  loadId: LOAD,
  idempotencyKey: randomUUID(),
  termsVersion: 1,
  type: "toll",
  quantity: "1",
  unitAmount: "42.50",
  currency: "USD",
  taxable: false,
  description: "",
  stopId: "",
  stopPeriod: false,
  reference: "",
  documentId: "",
  confirmDuplicate: false,
  duplicateReason: "",
  ...over,
});
const doc = (documentType: string, uploadedAt: string, documentId = randomUUID()): LoadDocument => ({
  documentId,
  documentType,
  version: 1,
  fileName: null,
  uploadedAt,
});

describe("entering a new charge", () => {
  it("FIN01_aNewChargeIsCheckedForTheShapesTheApiWouldRefuse", () => {
    assert.equal(checkNewCharge(newCharge()), null);
    assert.equal(checkNewCharge(newCharge({ termsVersion: -1 })), "terms-required");
    assert.equal(checkNewCharge(newCharge({ type: "bonus" })), "invalid-charge");
    assert.equal(checkNewCharge(newCharge({ unitAmount: "1,000.00" })), "invalid-charge", "no thousands separators");
    assert.equal(checkNewCharge(newCharge({ quantity: "1.2345" })), "invalid-charge");
    assert.equal(checkNewCharge(newCharge({ currency: "EUR" })), "currency-mismatch");
    assert.equal(checkNewCharge(newCharge({ idempotencyKey: "not-a-key" })), "invalid-request");
    assert.equal(checkNewCharge(newCharge({ type: "other", description: "", documentId: DOC })), "invalid-charge");
    assert.equal(checkNewCharge(newCharge({ type: "other", description: "Scale fee" })), "evidence-required");
    assert.equal(checkNewCharge(newCharge({ type: "other", description: "Scale fee", documentId: DOC })), null);
    assert.equal(checkNewCharge(newCharge({ reference: "x".repeat(121) })), "invalid-evidence");
  });

  it("FIN01_aStopAndItsRecordedPeriodOnlyGoWithChargesThatHaveThem", () => {
    assert.equal(checkNewCharge(newCharge({ type: "detention", stopId: STOP, stopPeriod: true })), null);
    assert.equal(checkNewCharge(newCharge({ type: "lumper", stopId: STOP })), null);
    assert.equal(checkNewCharge(newCharge({ type: "toll", stopId: STOP })), "invalid-evidence", "a toll has no stop");
    assert.equal(checkNewCharge(newCharge({ type: "lumper", stopId: STOP, stopPeriod: true })), "invalid-evidence", "a lumper has no period");
    assert.equal(checkNewCharge(newCharge({ type: "detention", stopPeriod: true })), "invalid-evidence", "a period needs its stop");
  });

  it("FIN01_aPossibleDuplicateIsOnlyConfirmedWithAReason", () => {
    assert.equal(checkNewCharge(newCharge({ confirmDuplicate: true })), "duplicate-reason-required");
    assert.equal(checkNewCharge(newCharge({ confirmDuplicate: true, duplicateReason: "   " })), "duplicate-reason-required");
    assert.equal(checkNewCharge(newCharge({ confirmDuplicate: true, duplicateReason: "Second toll on the return trip" })), null);
    assert.match(chargeErrorMessage("possible-duplicate"), /Nothing was saved/);
  });

  it("FIN01_onlyDocumentsThatFitTheChargeTypeAreOfferedAsEvidence", () => {
    const docs = [doc("pod", "2026-12-10T10:00:00Z"), doc("lumper_receipt", "2026-12-11T10:00:00Z"), doc("scale_ticket", "2026-12-12T10:00:00Z")];
    assert.equal(evidenceFits("lumper", "pod"), false, "a POD is never a lumper receipt");
    assert.equal(evidenceFits("lumper", "lumper_receipt"), true);
    assert.equal(evidenceFits("detention", "pod"), true);
    assert.deepEqual(evidenceChoices("lumper", docs).map((d) => d.documentType), ["lumper_receipt"]);
    assert.deepEqual(evidenceChoices("other", docs).map((d) => d.documentType), ["scale_ticket"]);
    assert.deepEqual(evidenceChoices("detention", docs).map((d) => d.documentType), ["scale_ticket", "lumper_receipt", "pod"], "newest first");
  });

  it("FIN01_replacedEvidenceOnAChangeOrRevisionIsCheckedToo", () => {
    assert.equal(checkEvidenceChoice("keep", ""), null);
    assert.equal(checkEvidenceChoice("", "INV-22"), null);
    assert.equal(checkEvidenceChoice(DOC, ""), null);
    assert.equal(checkEvidenceChoice("../etc", ""), "invalid-evidence");
    assert.equal(checkEvidenceChoice("keep", "a\u0007b"), "invalid-evidence");
  });

  it("FIN01_whatWasTypedIntoARefusedNewChargeComesBackOnlyInItsOwnShape", () => {
    assert.deepEqual(readKeptNewCharge(JSON.stringify({ loadId: LOAD, type: "toll", taxable: true, unitAmount: "12.00", stopPeriod: "yes" }), LOAD), {
      loadId: LOAD,
      type: "toll",
      taxable: true,
      unitAmount: "12.00",
    });
    assert.equal(readKeptNewCharge("not json", LOAD), null);
    assert.equal(readKeptNewCharge(JSON.stringify(["toll"]), LOAD), null);
  });

  it("UX05_aRefusedFormIsOnlyRestoredOnItsOwnLoadFromItsOwnCookie", () => {
    const OTHER = "9f8e7d6c-5b4a-4c3d-8e2f-1a0b9c8d7e6f";
    // Typed on another load (another tab): never fills this load's form.
    assert.equal(readKeptNewCharge(JSON.stringify({ loadId: OTHER, unitAmount: "22.22" }), LOAD), null);
    assert.equal(readKeptNewCharge(JSON.stringify({ unitAmount: "22.22" }), LOAD), null, "no load recorded: not restored");
    assert.equal(readKeptChargeForm(JSON.stringify({ loadId: OTHER, chargeId: DOC, action: "reject" }), LOAD), null);
    assert.equal(readKeptChargeForm(JSON.stringify({ loadId: LOAD, chargeId: DOC, action: "reject" }), LOAD)?.action, "reject");
    // Each refusal has its own cookie; only our own tokens ever become a cookie name.
    assert.equal(keptCookieName("fo_new_charge", "0123456789ab"), "fo_new_charge_0123456789ab");
    assert.equal(keptCookieName("fo_new_charge", "../../etc"), null);
    assert.equal(keptCookieName("fo_new_charge", ["0123456789ab"]), null);
    assert.equal(keptCookieName("fo_new_charge", undefined), null);
  });
});
