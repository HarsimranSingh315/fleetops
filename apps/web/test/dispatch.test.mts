// WF-01 (#81): the new-order form's checks and who sees the "New order" button. The API checks both again.
import assert from "node:assert/strict";
import { describe, it } from "node:test";

import { assignmentErrorMessage, formatWindow, mayAssign, mayCreateOrders, orderErrorMessage, orderFromForm } from "../src/lib/dispatch.ts";

describe("WF-01 new-order form", () => {
  it("DSP02_formBecomesOneOrderWithAPickupThenADelivery", () => {
    const result = orderFromForm({ reference: "  SYN-1001 ", pickup: " Calgary yard", delivery: "Red Deer DC " });
    assert.deepEqual(result, {
      ok: true,
      body: {
        reference: "SYN-1001",
        stops: [
          { type: "pickup", locationLabel: "Calgary yard" },
          { type: "delivery", locationLabel: "Red Deer DC" },
        ],
      },
    });
  });

  it("DSP02_formRefusesEmptyLongOrControlCharacterValues", () => {
    for (const reference of ["", "   ", "x".repeat(41), "SYN\u00071"]) {
      assert.deepEqual(orderFromForm({ reference, pickup: "A", delivery: "B" }), { ok: false, code: "invalid-reference" });
    }
    for (const label of ["", "x".repeat(81), "line\nbreak"]) {
      assert.deepEqual(orderFromForm({ reference: "SYN-1", pickup: label, delivery: "B" }), { ok: false, code: "invalid-location" });
      assert.deepEqual(orderFromForm({ reference: "SYN-1", pickup: "A", delivery: label }), { ok: false, code: "invalid-location" });
    }
  });

  it("DSP02_onlyOwnerAdminAndDispatcherSeeTheNewOrderButton", () => {
    for (const role of ["owner", "admin", "dispatcher"]) assert.equal(mayCreateOrders([role]), true, role);
    for (const role of ["manager", "support", "accounting", "driver"]) assert.equal(mayCreateOrders([role]), false, role);
    assert.equal(mayCreateOrders(["support", "dispatcher"]), true);
  });

  it("DSP02_errorCodesBecomePlainMessagesAndUnknownCodesAGeneralOne", () => {
    assert.match(orderErrorMessage("reference-taken"), /already exists/);
    assert.match(orderErrorMessage("http-500"), /couldn't be saved/);
  });
});

describe("WF-02 assignment", () => {
  it("UX06_windowsShowTheTimeZoneAndTheClockChange", () => {
    assert.equal(formatWindow("2027-05-04T14:00:00Z", "2027-05-04T18:00:00Z", "America/Toronto"), "May 4, 10:00–14:00 EDT");
    assert.equal(
      formatWindow("2027-05-05T02:00:00Z", "2027-05-05T10:00:00Z", "America/Toronto"),
      "May 4, 22:00 EDT – May 5, 06:00 EDT",
    );
    // Across the fall clock change the two times carry different zone names.
    assert.equal(
      formatWindow("2027-11-07T05:30:00Z", "2027-11-07T10:00:00Z", "America/Toronto"),
      "Nov 7, 01:30 EDT – Nov 7, 05:00 EST",
    );
  });

  it("DSP04_onlyOwnerAdminAndDispatcherSeeTheAssignAction", () => {
    for (const role of ["owner", "admin", "dispatcher"]) assert.equal(mayAssign([role]), true, role);
    for (const role of ["manager", "support", "accounting", "driver"]) assert.equal(mayAssign([role]), false, role);
  });

  it("DSP04_refusalCodesBecomePlainMessages", () => {
    assert.match(assignmentErrorMessage("time-skipped"), /clocks change/);
    assert.match(assignmentErrorMessage("resource-unavailable"), /Check availability again/);
    assert.match(assignmentErrorMessage("http-500"), /couldn't be saved/);
  });
});
