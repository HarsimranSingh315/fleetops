import { randomUUID } from "node:crypto";

import Link from "next/link";

import type { ApiResult } from "@/lib/fleetops-api";
import {
  ageText,
  blockerName,
  type Eligible,
  ELIGIBILITY_REASONS,
  isZero,
  KINDS,
  moneyText,
  nextStep,
  type Ownership,
  ownershipChoices,
  PRIORITIES,
  rolesText,
  stateQuery,
  type WorkItem,
  type WorkState,
  workErrorMessage,
  workHref,
} from "@/lib/work";

import type { ChargeHistoryEntry, ChargeTotal, ChargeView, KeptChargeForm } from "@/lib/charges";

import type { LoadDocument } from "@/lib/charges";
import type { KeptProblemForm } from "@/lib/problems";
import type { PersonName } from "@/lib/work";

import type { ProblemData } from "../problems/problem-data";
import { ProblemSection } from "../problems/problem-section";
import { type ChargeCommon, ChargeSection } from "./charge-section";
import { FocusOnMount, SubmitButton } from "./client";

const TONE: Record<string, string> = { critical: "bad", high: "warn", normal: "neutral" };
const CHANGES: Record<string, string> = { claimed: "Claimed", released: "Given back", assigned: "Assigned", reassigned: "Reassigned" };

/**
 * PB-02: the selected item beside the list (a slide-over at 1050 px and below). What blocks the load, since when,
 * who fixes it, the money waiting (only when the API sends it), the next steps the person may take, and claim, give
 * back and assign. Every button here posts to a real API command; steps the website can't do yet are named, not
 * faked.
 */
export function WorkPanel({
  item,
  state,
  me,
  nameOf,
  ownership,
  eligible,
  wantsAssign,
  error,
  keptReason,
  hiddenByFilters,
  financial,
  charges,
  chargeError,
  keptCharge,
  canPropose,
  problems = null,
}: {
  item: WorkItem;
  state: WorkState;
  me: { membershipId: string; permissions: string[]; active: boolean };
  nameOf: (id: string | null) => string | null;
  ownership: Ownership | null;
  eligible: ApiResult<Eligible> | null;
  wantsAssign: boolean;
  error: string | null;
  keptReason: string;
  hiddenByFilters: boolean;
  financial: boolean;
  charges: {
    list: ChargeView[];
    total: number;
    showMoreHref: string | null;
    history: Map<string, ChargeHistoryEntry[]>;
    totals: ChargeTotal[];
    common: Omit<ChargeCommon, "loadId" | "itemId" | "back" | "origin">;
  } | null;
  chargeError: { chargeId: string; form: string; code: string } | null;
  keptCharge: KeptChargeForm | null;
  canPropose: boolean;
  /** PB-02b.2: the problem behind a problem item, with its forms (null when the item names no problem). */
  problems?: {
    data: ProblemData;
    people: PersonName[];
    documents: LoadDocument[];
    error: { problemId: string; form: string; code: string } | null;
    kept: KeptProblemForm | null;
  } | null;
}) {
  const assignee = nameOf(item.assignedMembershipId);
  const responsible = nameOf(item.responsibleMembershipId);
  const choices = ownershipChoices(item, me, assignee);
  const back = stateQuery(state);
  const close = workHref(state);
  // PB-02b.1: charge decisions are made in the charge section below, when it is shown (charges.read).
  const CHARGE_STEPS = new Set(["approve_charge", "reject_charge", "withdraw_charge", "void_charge", "update_charge"]);
  // PB-02b.2: problem steps are taken in the problem section below.
  const PROBLEM_STEPS = new Set(["resolve_problem", "cancel_problem", "release_hold"]);
  const steps = item.permittedActions.map((a) => {
    const step = nextStep(a, item);
    if (charges && CHARGE_STEPS.has(a)) return { ...step, href: "#charges-title" };
    return problems && PROBLEM_STEPS.has(a) ? { ...step, href: "#problems-title" } : step;
  });
  const showAssign = wantsAssign && choices.assign.allowed;

  return (
    <aside className="work-panel" aria-labelledby="work-panel-title" data-testid="work-panel">
      <FocusOnMount targetId={showAssign ? "assign-title" : "work-panel-title"} />
      <div className="work-panel-head">
        <div>
          <div className="flex flex-wrap items-center gap-2">
            <h2 id="work-panel-title" tabIndex={-1}>
              {item.loadReference}
            </h2>
            <span className="tag" data-tone={TONE[item.priority] ?? "neutral"}>
              {PRIORITIES[item.priority] ?? item.priority}
            </span>
          </div>
          {item.customerName ? <small className="text-muted">{item.customerName}</small> : null}
        </div>
        <Link href={close} className="button-secondary" aria-label={`Close ${item.loadReference}`}>
          Close
        </Link>
      </div>

      <div className="work-panel-body">
        {error && !chargeError && !problems?.error ? (
          <p role="alert" className="work-banner" data-tone="bad" data-testid="work-error-message">
            {workErrorMessage(error)}
          </p>
        ) : null}
        {hiddenByFilters ? (
          <p className="text-sm text-muted" data-testid="work-hidden-by-filters">
            Your filters hide this item in the list; it is shown here so you don&apos;t lose your place.
          </p>
        ) : null}

        <div className="notice-box" data-tone={item.priority === "critical" ? "bad" : "warn"}>
          <b>{blockerName(item.code)}</b>
          <span className="text-sm">{item.explanation}</span>
          <small>
            {KINDS[item.kind] ?? item.kind} · {ageText(item.ageHours)} {item.ageBasis === "delivery" ? "since delivery" : "since it began"}
          </small>
        </div>

        <dl className="facts">
          <dt>Responsible</dt>
          <dd data-testid="work-responsible">
            {responsible ? (
              <>
                {responsible}
                {item.namedPersonInactive ? <span className="warn-text"> · no longer active; reassign it</span> : null}
                {item.namedPersonCannotAct ? <span className="warn-text"> · their role can&apos;t fix this; reassign it</span> : null}
              </>
            ) : (
              <>Unassigned · {rolesText(item.responsibleRoles)} can fix it</>
            )}
          </dd>
          {financial && item.amounts && item.amounts.length > 0 ? (
            <>
              <dt>Waiting to bill</dt>
              <dd data-testid="work-amounts">
                {item.amounts.map((a) => (
                  <dl key={a.currency} className="amounts" aria-label={`${a.currency} amounts`}>
                    <div>
                      <dt>Approved</dt>
                      <dd className="amount">{moneyText(a.approved, a.currency)}</dd>
                    </div>
                    {!isZero(a.pending) ? (
                      <div>
                        <dt>Pending</dt>
                        <dd className="amount">{moneyText(a.pending, a.currency)}</dd>
                      </div>
                    ) : null}
                  </dl>
                ))}
              </dd>
            </>
          ) : null}
        </dl>

        <section aria-labelledby="next-title" className="panel-section">
          <h3 id="next-title">Next step</h3>
          {steps.length === 0 ? (
            <p className="text-sm text-muted" data-testid="work-no-steps">
              Your role can&apos;t fix this blocker. {rolesText(item.responsibleRoles)} can.
            </p>
          ) : (
            <ul className="steps" data-testid="work-steps">
              {steps.map((s) => (
                <li key={s.label}>
                  {s.href && me.active ? (
                    <Link href={s.href} className="button-primary">
                      {s.label}
                    </Link>
                  ) : (
                    <>
                      <span>{s.label}</span>
                      <small className="text-muted">Not in the website yet</small>
                    </>
                  )}
                </li>
              ))}
            </ul>
          )}
        </section>

        {charges ? (
          <ChargeSection
            charges={charges.list}
            total={charges.total}
            showMoreHref={charges.showMoreHref}
            allChargesHref={`/charges/${item.loadId}`}
            history={charges.history}
            totals={charges.totals}
            nameOf={nameOf}
            canPropose={canPropose}
            active={me.active}
            common={{ ...charges.common, loadId: item.loadId, itemId: item.id, back, origin: "work" }}
            error={chargeError}
            kept={keptCharge}
          />
        ) : null}

        {problems ? (
          <ProblemSection
            problems={problems.data.list}
            history={problems.data.history}
            nameOf={nameOf}
            me={me}
            people={problems.people}
            documents={problems.documents}
            common={{ loadId: item.loadId, origin: "work", itemId: item.id, back }}
            error={problems.error}
            kept={problems.kept}
            allProblemsHref={`/problems/${item.loadId}`}
            canOpen={false}
          />
        ) : null}

        <section aria-labelledby="owner-title" className="panel-section" data-testid="work-ownership">
          <h3 id="owner-title">Who has it</h3>
          <p className="text-sm">{assignee ? `${assignee} ${assignee === "You" ? "have" : "has"} this item.` : "Nobody has claimed this item."}</p>
          <div className="actions">
            {choices.claim.allowed ? (
              <OwnershipForm action="claim" item={item} back={back} label="Claim" pending="Claiming…" primary />
            ) : null}
            {choices.giveBack.allowed ? <OwnershipForm action="release" item={item} back={back} label="Give back" pending="Giving back…" /> : null}
            {choices.assign.allowed && !showAssign ? (
              <Link href={workHref(state, { item: item.id, assign: "1" })} className="button-secondary" data-testid="work-open-assign">
                {item.assignedMembershipId ? "Reassign" : "Assign"}
              </Link>
            ) : null}
          </div>
          <ul className="why-not" data-testid="work-why-not">
            {!choices.claim.allowed && choices.claim.why !== "You already have this item." ? <li>Claim: {choices.claim.why}</li> : null}
            {!choices.assign.allowed ? <li>Assign: {choices.assign.why}</li> : null}
          </ul>
        </section>

        {showAssign ? (
          <AssignForm item={item} back={back} eligible={eligible} keptReason={keptReason} close={workHref(state, { item: item.id })} />
        ) : null}

        {ownership && ownership.history.length > 0 ? (
          <section aria-labelledby="history-title" className="panel-section">
            <h3 id="history-title">History</h3>
            <ol className="history" data-testid="work-history">
              {[...ownership.history]
                .reverse()
                .slice(0, 6)
                .map((h) => (
                  <li key={h.version}>
                    <b>{CHANGES[h.change] ?? h.change}</b>
                    {h.person ? ` to ${nameOf(h.person)}` : ""} by {nameOf(h.changedBy) ?? "someone"}
                    <small>
                      {new Date(h.changedAt).toISOString().slice(0, 16).replace("T", " ")} UTC
                      {h.reason ? ` · ${h.reason}` : ""}
                    </small>
                  </li>
                ))}
            </ol>
          </section>
        ) : null}
      </div>
    </aside>
  );
}

function OwnershipForm({
  action,
  item,
  back,
  label,
  pending,
  primary = false,
}: {
  action: "claim" | "release";
  item: WorkItem;
  back: string;
  label: string;
  pending: string;
  primary?: boolean;
}) {
  return (
    <form method="post" action={`/api/session/work/${action}`}>
      <input type="hidden" name="itemId" value={item.id} />
      <input type="hidden" name="expectedVersion" value={item.assignmentVersion} />
      <input type="hidden" name="idempotencyKey" value={randomUUID()} />
      <input type="hidden" name="back" value={back} />
      <SubmitButton className={primary ? "button-primary" : "button-secondary"} pending={pending}>
        {label}
      </SubmitButton>
    </form>
  );
}

function AssignForm({
  item,
  back,
  eligible,
  keptReason,
  close,
}: {
  item: WorkItem;
  back: string;
  eligible: ApiResult<Eligible> | null;
  keptReason: string;
  close: string;
}) {
  return (
    <section className="assign-form" role="region" aria-labelledby="assign-title" data-testid="work-assign">
      <h3 id="assign-title" tabIndex={-1}>
        {item.assignedMembershipId ? "Reassign" : "Assign"} {item.loadReference}
      </h3>
      {eligible?.kind !== "ok" ? (
        <p role="alert" className="text-sm">
          The list of people couldn&apos;t be loaded. <Link href={close}>Try again</Link>
        </p>
      ) : (
        <form method="post" action="/api/session/work/assign">
          <input type="hidden" name="itemId" value={item.id} />
          <input type="hidden" name="expectedVersion" value={eligible.data.assignmentVersion} />
          <input type="hidden" name="idempotencyKey" value={randomUUID()} />
          <input type="hidden" name="back" value={back} />
          <fieldset>
            <legend className="text-sm font-semibold">Person</legend>
            <ul className="people">
              {eligible.data.people.map((p) => {
                const id = `assignee-${p.membershipId}`;
                return (
                  <li key={p.membershipId}>
                    <input
                      type="radio"
                      id={id}
                      name="assigneeMembershipId"
                      value={p.membershipId}
                      required
                      disabled={!p.eligible || p.current}
                      aria-describedby={`${id}-why`}
                    />
                    <label htmlFor={id} className={p.eligible && !p.current ? "" : "text-muted"}>
                      {p.displayName}
                    </label>
                    <small id={`${id}-why`} className="text-muted">
                      {p.current ? "has it now" : p.eligible ? p.roles.map((r) => r).join(", ") : ELIGIBILITY_REASONS[p.reason ?? ""] ?? "can't take it"}
                    </small>
                  </li>
                );
              })}
            </ul>
          </fieldset>
          <label htmlFor="assign-reason" className="mt-3 block text-sm font-semibold">
            Reason <span className="font-normal text-muted">(optional, up to 300 characters; others in the team can read it)</span>
          </label>
          <textarea id="assign-reason" name="reason" maxLength={300} rows={3} defaultValue={keptReason} className="field" />
          <div className="actions">
            <SubmitButton className="button-primary" pending="Saving…">
              Save assignment
            </SubmitButton>
            <Link href={close} className="button-secondary">
              Cancel
            </Link>
          </div>
        </form>
      )}
    </section>
  );
}
