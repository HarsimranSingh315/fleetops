// WF-01 (#81): the new-order form's checks and who sees the "New order" button. The API checks both again.
import assert from "node:assert/strict";
import { describe, it } from "node:test";

import {
  assignmentErrorMessage,
  assignmentStatusName,
  deliveryErrorMessage,
  describeDocument,
  documentErrorMessage,
  mayAssign,
  mayCreateOrders,
  mayDispatch,
  nextEventLabel,
  orderErrorMessage,
  orderFromForm,
  podsByLoad,
  recordedOutsideWindow,
} from "../src/lib/dispatch.ts";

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

describe("WF-03 dispatch and delivery", () => {
  it("DSP10_theNextStepIsLabelledByEventAndStop", () => {
    assert.equal(nextEventLabel({ stopId: "s1", sequence: 1, stopType: "pickup", eventType: "arrived" }), "Record arrival at stop 1 (pickup)");
    assert.equal(
      nextEventLabel({ stopId: "s2", sequence: 2, stopType: "delivery", eventType: "departed" }),
      "Record departure from stop 2 (delivery)",
    );
  });

  it("DSP05_onlyOwnerAdminAndDispatcherSeeDispatchActions", () => {
    for (const role of ["owner", "admin", "dispatcher"]) assert.equal(mayDispatch([role]), true, role);
    for (const role of ["manager", "support", "accounting", "driver"]) assert.equal(mayDispatch([role]), false, role);
  });

  it("DSP10_refusalCodesBecomePlainMessages", () => {
    assert.match(deliveryErrorMessage("not-assigned"), /Assign a driver/);
    assert.match(deliveryErrorMessage("time-in-future"), /in the future/);
    assert.match(deliveryErrorMessage("http-500"), /couldn't be saved/);
  });
});

describe("WF-03 slice B proof of delivery", () => {
  const pod = (loadId: string, version: number) => ({
    documentId: `d-${loadId}-${version}`,
    loadId,
    documentType: "pod" as const,
    version,
    fileName: "pod.pdf",
    contentType: "application/pdf" as const,
    sizeBytes: 1000,
    uploaded: "Dec 10, 2026, 09:00 (UTC-06:00)",
  });

  it("DOC05_eachLoadShowsItsLatestPod", () => {
    const byLoad = podsByLoad([pod("a", 1), pod("a", 3), pod("b", 1), pod("a", 2)]);
    assert.equal(byLoad.get("a")?.version, 3);
    assert.equal(byLoad.get("b")?.version, 1);
    assert.equal(byLoad.get("c"), undefined);
  });

  it("DOC01_theSizeAndTypeAreShownInPlainWords", () => {
    assert.equal(describeDocument({ contentType: "application/pdf", sizeBytes: 245_760 }), "PDF, 240 KB");
    assert.equal(describeDocument({ contentType: "image/jpeg", sizeBytes: 3 * 1024 * 1024 + 300_000 }), "JPEG, 3.3 MB");
    assert.equal(describeDocument({ contentType: "image/png", sizeBytes: 10 }), "PNG, 1 KB");
  });

  it("DOC02_refusalCodesBecomePlainMessages", () => {
    assert.match(documentErrorMessage("blocked-by-scan"), /virus scan blocked/);
    assert.match(documentErrorMessage("scanner-unavailable"), /nothing was saved/);
    assert.match(documentErrorMessage("file-type"), /PDF, JPEG or PNG/);
    assert.match(documentErrorMessage("http-500"), /couldn't be saved/);
  });
});

describe("#95 event times and the held booking", () => {
  const stop = (stopId: string, arrivedOutsideWindow: boolean, departedOutsideWindow: boolean) => ({
    stopId,
    sequence: 1,
    type: "pickup" as const,
    locationLabel: "Synthetic yard",
    arrivedAt: null,
    arrived: null,
    departedAt: null,
    departed: null,
    arrivedOutsideWindow,
    departedOutsideWindow,
  });

  it("DSP05_afterDeliveryTheBadgeSaysTheBookingIsHeldNotDispatched", () => {
    assert.equal(assignmentStatusName("active", "delivered"), "Booking held");
    assert.equal(assignmentStatusName("active", "in_transit"), "Dispatched");
    assert.equal(assignmentStatusName("reserved", "planned"), "Assigned");
  });

  it("DSP10_anEventOutsideTheWindowIsFlaggedForThatEventOnly", () => {
    const load = { stops: [stop("s1", true, false), stop("s2", false, true)] };
    assert.equal(recordedOutsideWindow(load, "s1", "arrived"), true);
    assert.equal(recordedOutsideWindow(load, "s1", "departed"), false);
    assert.equal(recordedOutsideWindow(load, "s2", "departed"), true);
    assert.equal(recordedOutsideWindow(load, "missing", "arrived"), false);
  });
});
