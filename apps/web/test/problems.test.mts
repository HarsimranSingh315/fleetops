// PB-02b.2 problems and billing holds: the website's pure rules (the API decides every command again).

import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { describe, it } from "node:test";

import {
  checkProblemForm,
  orderProblems,
  missingEvidence,
  problemRows,
  problemActions,
  problemCookieName,
  problemErrorMessage,
  type ProblemForm,
  type ProblemView,
  readKeptProblemForm,
} from "../src/lib/problems.ts";

const LOAD = "0b1e2a3c-4d5e-4f60-8a71-b2c3d4e5f607";
const ME = "1c2d3e4f-5a6b-4c7d-8e9f-a0b1c2d3e4f5";
const OTHER = "2d3e4f5a-6b7c-4d8e-9fa0-b1c2d3e4f5a6";
const problem = (over: Partial<ProblemView> = {}): ProblemView => ({
  problemId: randomUUID(),
  loadId: LOAD,
  type: "delay",
  priority: "normal",
  billingImpact: "none",
  responsibleMembershipId: ME,
  summary: "Synthetic",
  evidenceDocumentId: null,
  status: "open",
  resolution: null,
  reason: null,
  openedBy: ME,
  openedAt: "2026-12-10T10:00:00Z",
  changedBy: ME,
  changedAt: "2026-12-10T10:00:00Z",
  closedAt: null,
  version: 0,
  holdSetBy: null,
  ...over,
});
const form = (over: Partial<ProblemForm> = {}): ProblemForm => ({
  loadId: LOAD,
  problemId: "",
  expectedVersion: 0,
  idempotencyKey: randomUUID(),
  type: "delay",
  priority: "high",
  billingImpact: "hold",
  responsibleMembershipId: ME,
  summary: "Truck stuck at the border",
  evidenceDocumentId: "",
  text: "",
  ...over,
});
const manager = { membershipId: ME, permissions: ["problems.manage", "billing.hold_release"], active: true };

describe("problems and billing holds", () => {
  it("FIN02_aProblemIsOnlyReportedWithAnExplicitBillingImpactAndAResponsiblePerson", () => {
    assert.equal(checkProblemForm("open", form()), null);
    assert.equal(checkProblemForm("open", form({ billingImpact: "" })), "billing-impact-required", "no default: hold or none");
    assert.equal(checkProblemForm("open", form({ type: "alien" })), "invalid-problem");
    assert.equal(checkProblemForm("open", form({ priority: "urgent" })), "invalid-problem");
    assert.equal(checkProblemForm("open", form({ responsibleMembershipId: "" })), "invalid-responsible");
    assert.equal(checkProblemForm("open", form({ summary: "   " })), "invalid-problem");
    assert.equal(checkProblemForm("open", form({ summary: "x".repeat(301) })), "invalid-problem");
    assert.equal(checkProblemForm("open", form({ summary: "Two\nlines" })), null, "a line break is fine");
  });

  it("FIN02_closingAndReleasingNeedTheProblemVersionAndAWrittenReason", () => {
    const id = randomUUID();
    assert.equal(checkProblemForm("resolve", form({ problemId: id, text: "" })), "invalid-resolution");
    assert.equal(checkProblemForm("resolve", form({ problemId: id, text: "Customer accepted" })), null);
    assert.equal(checkProblemForm("cancel", form({ problemId: id, text: "" })), "invalid-reason");
    assert.equal(checkProblemForm("release", form({ problemId: id, text: "Rate confirmed" })), null);
    assert.equal(checkProblemForm("release", form({ problemId: "", text: "Rate confirmed" })), "invalid-request");
    assert.equal(checkProblemForm("release", form({ problemId: id, expectedVersion: -1, text: "x" })), "invalid-request");
  });

  it("FIN02_nobodyIsOfferedTheReleaseOfABillingHoldTheySetThemselves", () => {
    const ownHold = problem({ billingImpact: "hold", holdSetBy: ME });
    assert.equal(problemActions(ownHold, manager).release, false);
    assert.equal(problemActions(ownHold, manager).releaseBlockedOwnHold, true);
    const othersHold = problem({ billingImpact: "hold", holdSetBy: OTHER });
    assert.equal(problemActions(othersHold, manager).release, true);
    assert.equal(problemActions(othersHold, { ...manager, permissions: ["problems.manage"] }).release, false, "needs billing.hold_release");
  });

  it("FIN02_aClosedProblemCanNoLongerChangeButItsHoldCanStillBeReleased", () => {
    const resolved = problem({ status: "resolved", billingImpact: "hold", holdSetBy: OTHER });
    const may = problemActions(resolved, manager);
    assert.deepEqual([may.change, may.resolve, may.cancel, may.release], [false, false, false, true]);
    assert.equal(problemActions(problem(), { ...manager, active: false }).change, false, "suspended organization");
  });

  it("retains billing holds beyond the history request limit", () => {
    const held = problem({ status: "resolved", billingImpact: "hold" });
    const rows = problemRows([held, ...Array.from({ length: 50 }, () => problem())]);
    assert.equal(rows.forHistory.length, 50);
    assert.equal(rows.list.length, 51);
    assert.equal(rows.list[50].problemId, held.problemId);
  });

  it("keeps the selected evidence option when documents are unavailable", () => {
    const id = randomUUID();
    assert.equal(missingEvidence(id, []), true);
    assert.equal(missingEvidence(id, [{ documentId: randomUUID() }]), true);
    assert.equal(missingEvidence(id, [{ documentId: id }]), false);
    assert.equal(missingEvidence("", []), false);
    assert.equal(missingEvidence(undefined, []), false);
  });

  it("FIN02_openProblemsComeFirstThenClosedOnesStillHoldingBilling", () => {
    const list = [
      problem({ problemId: "closed", status: "resolved", openedAt: "2026-12-12T00:00:00Z" }),
      problem({ problemId: "held", status: "resolved", billingImpact: "hold", openedAt: "2026-12-09T00:00:00Z" }),
      problem({ problemId: "open-old", openedAt: "2026-12-01T00:00:00Z" }),
      problem({ problemId: "open-new", openedAt: "2026-12-11T00:00:00Z" }),
    ];
    assert.deepEqual(orderProblems(list).map((p) => p.problemId), ["open-new", "open-old", "held", "closed"]);
  });

  it("UX05_aRefusedProblemFormIsOnlyRestoredOnItsOwnLoadAndExplainedPlainly", () => {
    const kept = JSON.stringify({ loadId: LOAD, problemId: "", action: "open", summary: "Kept", injected: "x" });
    assert.deepEqual(readKeptProblemForm(kept, LOAD), { loadId: LOAD, problemId: "", action: "open", summary: "Kept" });
    assert.equal(readKeptProblemForm(kept, OTHER), null);
    assert.equal(problemCookieName("0123456789ab"), "fo_problem_form_0123456789ab");
    assert.equal(problemCookieName("../x"), null);
    assert.match(problemErrorMessage("independent-release-required"), /another owner or manager/);
    assert.match(problemErrorMessage("stale-version"), /Someone else changed/);
  });
});
