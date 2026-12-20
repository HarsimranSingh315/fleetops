import { randomUUID } from "node:crypto";

import {
  type ChargeHistoryEntry,
  chargeErrorMessage,
  chargeStatus,
  chargeTypeName,
  type ChargeTotal,
  documentLabel,
  evidenceChoices,
  type LoadDocument,
  type ChargeView,
  type KeptChargeForm,
  reasonText,
  REJECT_REASONS,
} from "@/lib/charges";
import { moneyText } from "@/lib/work";

import { SubmitButton } from "./client";

export type ChargeCommon = {
  loadId: string;
  /** "work": the Action Required panel; "load": the load's own charge page. */
  origin: "work" | "load";
  itemId: string | null;
  back: string | null;
  /** How many charges are shown now (kept through decisions). */
  shown: number;
  /** The next charge decision in the person's list, when there is one. */
  next: { item: string; page: number; label: string } | null;
  /** The order terms version the person is shown; revisions and changes are entered against it. */
  termsVersion: number | null;
};
type Common = ChargeCommon;

const when = (iso: string) => `${new Date(iso).toISOString().slice(0, 16).replace("T", " ")} UTC`;

/**
 * PB-02b.1: the charges behind a work item, each with the API's exact calculation, evidence, history and only the
 * decisions the API permits for this person now (permittedActions). Rejected charges nobody has revised yet can be
 * revised into a new one (needs charges.propose; the API decides). Amounts and totals come from the API as decimal
 * strings and are never recalculated or added across currencies here.
 */
export function ChargeSection({
  charges,
  total,
  showMoreHref,
  allChargesHref,
  history,
  totals,
  nameOf,
  canPropose,
  active,
  common,
  error,
  kept,
  documents = null,
}: {
  charges: ChargeView[];
  /** All charges that belong in this list; more than `charges.length` means "Show more" is offered. */
  total: number;
  showMoreHref: string | null;
  allChargesHref: string | null;
  history: Map<string, ChargeHistoryEntry[]>;
  totals: ChargeTotal[];
  nameOf: (id: string | null) => string | null;
  canPropose: boolean;
  active: boolean;
  common: Common;
  error: { chargeId: string; form: string; code: string } | null;
  kept: KeptChargeForm | null;
  /** The load's documents, on the load page only: changes and revisions may then replace the evidence. */
  documents?: LoadDocument[] | null;
}) {
  return (
    <section aria-labelledby="charges-title" className="panel-section" data-testid="charge-section">
      <h3 id="charges-title">
        Charges{" "}
        <span className="text-muted font-normal" data-testid="charge-count">
          ({charges.length === total ? `${total}` : `showing ${charges.length} of ${total}`})
        </span>
      </h3>
      {totals.length > 0 ? (
        <dl className="charge-totals" aria-label="All charges on this load" data-testid="charge-totals">
          <p className="text-sm font-semibold">All charges on this load</p>
          {totals.map((t) => (
            <div key={t.currency}>
              <dt>{t.currency}</dt>
              <dd>
                <span className="charge-money">{moneyText(t.approved, t.currency)}</span> approved ·{" "}
                <span className="charge-money">{moneyText(t.proposed, t.currency)}</span> waiting
              </dd>
            </div>
          ))}
        </dl>
      ) : null}
      {charges.length === 0 ? (
        <p className="text-sm text-muted">No charges are entered on this load yet.</p>
      ) : (
        <ol className="charges">
          {charges.map((charge) => (
            <ChargeCard
              key={charge.id}
              charge={charge}
              history={history.get(charge.id) ?? []}
              nameOf={nameOf}
              canPropose={canPropose}
              active={active}
              common={common}
              error={error?.chargeId === charge.id ? error : null}
              kept={kept?.chargeId === charge.id ? kept : null}
              documents={documents}
            />
          ))}
        </ol>
      )}
      {showMoreHref ? (
        <p className="mt-3">
          <a href={showMoreHref} className="button-secondary" data-testid="charge-show-more">
            Show {Math.min(10, total - charges.length)} more of {total - charges.length}
          </a>
        </p>
      ) : null}
      {allChargesHref ? (
        <p className="mt-3 text-sm">
          <a href={allChargesHref} data-testid="charge-all-link">
            All charges on this load, including approved and rejected ones
          </a>
        </p>
      ) : null}
    </section>
  );
}

function ChargeCard({
  charge,
  history,
  nameOf,
  canPropose,
  active,
  common,
  error,
  kept,
  documents,
}: {
  charge: ChargeView;
  history: ChargeHistoryEntry[];
  nameOf: (id: string | null) => string | null;
  canPropose: boolean;
  active: boolean;
  common: Common;
  error: { form: string; code: string } | null;
  kept: KeptChargeForm | null;
  documents: LoadDocument[] | null;
}) {
  const status = chargeStatus(charge.status);
  const may = (action: string) => active && charge.permittedActions.includes(action);
  const canRevise = active && canPropose && charge.status === "rejected";
  const openForm = error?.form ?? null;
  const proposer = nameOf(charge.proposedBy) ?? "someone";
  const title = `${chargeTypeName(charge.type)}, ${moneyText(charge.amount, charge.currency)}`;
  return (
    <li className="charge" data-testid="charge" data-charge={charge.id} aria-label={title}>
      <div className="charge-head">
        <b>{chargeTypeName(charge.type)}</b>
        <span className="tag" data-tone={status.tone}>
          {status.label}
        </span>
      </div>
      <p className="charge-amount">
        <span className="text-sm font-normal text-muted">This charge </span>
        <span className="charge-money">{moneyText(charge.amount, charge.currency)}</span>
      </p>
      <div className="evidence-box" data-testid="charge-evidence">
        <b>Evidence</b>
        {charge.evidenceId || charge.externalReference || charge.periodStart ? (
          <ul className="evidence">
            {charge.evidenceId ? (
              <li>
                <a href={`/api/session/documents/download?loadId=${charge.loadId}&documentId=${charge.evidenceId}`} download>
                  Download the evidence document
                </a>
              </li>
            ) : null}
            {charge.externalReference ? <li>Reference {charge.externalReference}</li> : null}
            {charge.periodStart ? (
              <li>
                {when(charge.periodStart)}
                {charge.periodEnd ? ` to ${when(charge.periodEnd)}` : ""}
              </li>
            ) : null}
          </ul>
        ) : (
          <p className="text-sm">None attached.</p>
        )}
      </div>
      {error ? (
        <p role="alert" className="work-banner" data-tone="bad" data-testid="charge-error">
          {chargeErrorMessage(error.code)}
        </p>
      ) : null}

      <div className="charge-actions">
        {may("approve_charge") ? (
          <ChargeForm action="approve" charge={charge} common={common} label="Approve" pending="Approving…" primary allowNext>
            {charge.selfApproval ? (
              <>
                <p className="text-sm">
                  You entered this charge and you are the organization&apos;s sole approver. Your approval is recorded as
                  approving your own charge.
                </p>
                <label className="field-label" htmlFor={`self-${charge.id}`}>
                  Why approve it yourself? <span className="text-muted">(required, up to 200 characters)</span>
                </label>
                <textarea
                  id={`self-${charge.id}`}
                  name="selfApprovalReason"
                  required
                  maxLength={200}
                  rows={2}
                  className="field"
                  defaultValue={kept?.action === "approve" ? kept.selfApprovalReason : ""}
                />
              </>
            ) : null}
          </ChargeForm>
        ) : null}
        {may("reject_charge") ? (
          <Disclosure label="Reject…" open={openForm === "reject"}>
            <ChargeForm action="reject" charge={charge} common={common} label="Reject charge" pending="Rejecting…" allowNext>
              <label className="field-label" htmlFor={`reject-${charge.id}`}>
                Reason
              </label>
              <select id={`reject-${charge.id}`} name="reason" required className="field" defaultValue={kept?.action === "reject" ? kept.reason : ""}>
                <option value="" disabled>
                  Choose a reason
                </option>
                {Object.entries(REJECT_REASONS).map(([key, label]) => (
                  <option key={key} value={key}>
                    {label}
                  </option>
                ))}
              </select>
              <label className="field-label" htmlFor={`explain-${charge.id}`}>
                Explanation <span className="text-muted">(required for Other, up to 300 characters)</span>
              </label>
              <textarea
                id={`explain-${charge.id}`}
                name="explanation"
                maxLength={300}
                rows={2}
                className="field"
                defaultValue={kept?.action === "reject" ? kept.explanation : ""}
              />
            </ChargeForm>
          </Disclosure>
        ) : null}
        {may("update_charge") ? (
          <Disclosure label="Change amount…" open={openForm === "update"}>
            <AmountFields charge={charge} kept={kept?.action === "update" ? kept : null} />
            {documents ? <EvidenceFields charge={charge} documents={documents} /> : null}
            <ChargeForm action="update" charge={charge} common={common} label="Save change" pending="Saving…" fieldsFromAbove withTerms />
          </Disclosure>
        ) : null}
        {may("withdraw_charge") ? (
          <Disclosure label="Withdraw…" open={openForm === "withdraw"}>
            <ChargeForm action="withdraw" charge={charge} common={common} label="Withdraw charge" pending="Withdrawing…">
              <label className="field-label" htmlFor={`withdraw-${charge.id}`}>
                Reason <span className="text-muted">(optional, up to 300 characters)</span>
              </label>
              <textarea id={`withdraw-${charge.id}`} name="reason" maxLength={300} rows={2} className="field" defaultValue={kept?.action === "withdraw" ? kept.reason : ""} />
            </ChargeForm>
          </Disclosure>
        ) : null}
        {may("void_charge") ? (
          <Disclosure label="Void…" open={openForm === "void"}>
            <ChargeForm action="void" charge={charge} common={common} label="Void charge" pending="Voiding…">
              <label className="field-label" htmlFor={`void-${charge.id}`}>
                Reason <span className="text-muted">(required, up to 300 characters)</span>
              </label>
              <textarea id={`void-${charge.id}`} name="reason" required maxLength={300} rows={2} className="field" defaultValue={kept?.action === "void" ? kept.reason : ""} />
            </ChargeForm>
          </Disclosure>
        ) : null}
        {canRevise ? (
          <Disclosure label="Revise into a new charge…" open={openForm === "revise"}>
            <p className="text-sm">The rejected charge stays as it is; the revision is a new charge waiting for approval.</p>
            <AmountFields charge={charge} kept={kept?.action === "revise" ? kept : null} />
            {documents ? <EvidenceFields charge={charge} documents={documents} /> : null}
            <ChargeForm action="revise" charge={charge} common={common} label="Enter revised charge" pending="Saving…" fieldsFromAbove withTerms />
          </Disclosure>
        ) : null}
      </div>
      {charge.permittedActions.length === 0 && charge.status === "proposed" ? (
        <p className="text-sm text-muted" data-testid="charge-why-not">
          {active
            ? "Waiting for an approver. Charges are approved by someone other than the person who entered them."
            : "This organization is suspended: charges can't be changed."}
        </p>
      ) : null}

      <div className="charge-details">
        <p className="text-sm" data-testid="charge-calculation">
          <span className="charge-money">{charge.quantity}</span> × <span className="charge-money">{moneyText(charge.unitAmount, charge.currency)}</span> ={" "}
          <span className="charge-money">{moneyText(charge.amount, charge.currency)}</span>
          <small>
            {charge.taxable ? "Taxable" : "Not taxable"} · order terms version {charge.termsVersion} · calculated by FleetOps
          </small>
        </p>
        <p className="text-sm text-muted">No agreed rate is recorded for this charge.</p>
        {charge.description ? <p className="text-sm">{charge.description}</p> : null}
        <p className="text-sm">
          Entered by {proposer}
          {charge.revisesChargeId ? " · revises an earlier rejected charge" : ""}
        </p>
        {charge.status === "rejected" && charge.reason ? (
          <p className="text-sm warn-text" data-testid="charge-reason">
            Rejected: {reasonText(charge.reason)}
          </p>
        ) : null}
        {(charge.status === "withdrawn" || charge.status === "voided") && charge.reason ? (
          <p className="text-sm" data-testid="charge-reason">
            Reason: {charge.reason}
          </p>
        ) : null}
        {charge.selfApproved ? (
          <p className="text-sm warn-text">Approved by the sole approver on their own charge: {charge.selfApprovalReason}</p>
        ) : null}
      </div>
      {history.length > 0 ? (
        <details className="charge-history">
          <summary>History ({history.length})</summary>
          <ol data-testid="charge-history">
            {[...history].reverse().map((h) => (
              <li key={h.version}>
                <b>{chargeStatus(h.status).label}</b> by {nameOf(h.changedBy) ?? "someone"}
                {h.selfApproved ? " (own charge, sole approver)" : ""}
                <small>
                  Version {h.version} · {when(h.changedAt)}
                </small>
              </li>
            ))}
          </ol>
        </details>
      ) : null}
    </li>
  );
}

function Disclosure({ label, open, children }: { label: string; open: boolean; children: React.ReactNode }) {
  return (
    <details className="charge-form" open={open}>
      <summary>{label}</summary>
      {children}
    </details>
  );
}

/**
 * On the load page: keep the charge's evidence document, remove it, or choose another document of the load that
 * fits the charge type (the API checks again), and change the reference. The stop and period stay as they are.
 */
function EvidenceFields({ charge, documents }: { charge: ChargeView; documents: LoadDocument[] }) {
  const id = (name: string) => `${name}-${charge.id}`;
  const choices = evidenceChoices(charge.type, documents).filter((d) => d.documentId !== charge.evidenceId);
  return (
    <div className="amount-fields" data-testid="charge-evidence-fields">
      <label className="field-label" htmlFor={id("evidence-document")}>
        Evidence document
      </label>
      <select id={id("evidence-document")} name="evidenceDocument" form={`form-${charge.id}`} className="field" defaultValue="keep">
        <option value="keep">{charge.evidenceId ? "Keep the current document" : "No document (keep as is)"}</option>
        {charge.evidenceId ? <option value="">Remove the document</option> : null}
        {choices.map((d) => (
          <option key={d.documentId} value={d.documentId}>
            {documentLabel(d)}
          </option>
        ))}
      </select>
      <label className="field-label" htmlFor={id("evidence-reference")}>
        Reference <span className="text-muted">(optional)</span>
      </label>
      <input
        id={id("evidence-reference")}
        name="evidenceReference"
        form={`form-${charge.id}`}
        maxLength={120}
        className="field"
        defaultValue={charge.externalReference ?? ""}
      />
    </div>
  );
}

/** Quantity, unit amount and description, filled from the charge (or what the person typed before a refusal). */
function AmountFields({ charge, kept }: { charge: ChargeView; kept: KeptChargeForm | null }) {
  const id = (name: string) => `${name}-${charge.id}`;
  return (
    <div className="amount-fields">
      <label className="field-label" htmlFor={id("quantity")}>
        Quantity
      </label>
      <input
        id={id("quantity")}
        name="quantity"
        form={`form-${charge.id}`}
        inputMode="decimal"
        required
        pattern="\d{1,9}(\.\d{1,3})?"
        className="field"
        defaultValue={kept?.quantity ?? charge.quantity}
      />
      <label className="field-label" htmlFor={id("unit")}>
        Unit amount ({charge.currency}, dot for decimals)
      </label>
      <input
        id={id("unit")}
        name="unitAmount"
        form={`form-${charge.id}`}
        inputMode="decimal"
        required
        pattern="\d{1,12}(\.\d{1,2})?"
        className="field"
        defaultValue={kept?.unitAmount ?? charge.unitAmount}
      />
      <label className="field-label" htmlFor={id("description")}>
        Description <span className="text-muted">(optional)</span>
      </label>
      <input
        id={id("description")}
        name="description"
        form={`form-${charge.id}`}
        maxLength={300}
        className="field"
        defaultValue={kept?.description ?? charge.description ?? ""}
      />
      <p className="text-sm text-muted">FleetOps calculates the amount from these; it isn&apos;t typed.</p>
    </div>
  );
}

function ChargeForm({
  action,
  charge,
  common,
  label,
  pending,
  primary = false,
  fieldsFromAbove = false,
  withTerms = false,
  allowNext = false,
  children,
}: {
  action: string;
  charge: ChargeView;
  common: Common;
  label: string;
  pending: string;
  primary?: boolean;
  fieldsFromAbove?: boolean;
  withTerms?: boolean;
  /** Only decisions (approve, reject) move on to the next charge. */
  allowNext?: boolean;
  children?: React.ReactNode;
}) {
  return (
    <form method="post" action={`/api/session/charges/${action}`} id={fieldsFromAbove ? `form-${charge.id}` : undefined} className="charge-form-body">
      <input type="hidden" name="loadId" value={common.loadId} />
      <input type="hidden" name="chargeId" value={charge.id} />
      <input type="hidden" name="expectedVersion" value={charge.version} />
      <input type="hidden" name="idempotencyKey" value={randomUUID()} />
      <input type="hidden" name="origin" value={common.origin} />
      <input type="hidden" name="shown" value={common.shown} />
      {common.itemId ? <input type="hidden" name="itemId" value={common.itemId} /> : null}
      {common.back !== null ? <input type="hidden" name="back" value={common.back} /> : null}
      {withTerms ? <input type="hidden" name="termsVersion" value={common.termsVersion ?? charge.termsVersion} /> : null}
      {common.next && allowNext ? (
        <>
          <input type="hidden" name="nextItem" value={common.next.item} />
          <input type="hidden" name="nextPage" value={common.next.page} />
        </>
      ) : null}
      {children}
      {withTerms ? (
        <p className="text-sm text-muted" data-testid="charge-terms-version">
          Entered against the order&apos;s commercial terms version {common.termsVersion ?? charge.termsVersion}. If the terms change
          before you save, FleetOps asks you to review them first.
        </p>
      ) : null}
      {common.next && allowNext ? (
        <label className="check-line">
          <input type="checkbox" name="then" value="next" defaultChecked /> Then open the next charge to decide ({common.next.label})
        </label>
      ) : null}
      <div className="actions">
        <SubmitButton className={primary ? "button-primary" : "button-secondary"} pending={pending}>
          {label}
        </SubmitButton>
      </div>
    </form>
  );
}
