// PB-02b.1 (#94): charge decisions. The API owns the rules and amounts; these tests cover the website's own parts:
// which charges a work item shows, what a form may send, and how refusals are explained.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { describe, it } from "node:test";

import { chargeErrorMessage, type ChargeForm, chargesForItem, type ChargeView, checkChargeForm, reasonText } from "../src/lib/charges.ts";

const charge = (id: string, status: string, changedAt: string, revisesChargeId: string | null = null) =>
  ({ id, status, changedAt, revisesChargeId }) as ChargeView;
const form = (over: Partial<ChargeForm> = {}): ChargeForm => ({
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
