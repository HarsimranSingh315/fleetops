import { randomUUID } from "node:crypto";

import {
  holdsBilling,
  missingEvidence,
  type KeptProblemForm,
  PROBLEM_PRIORITIES,
  PROBLEM_TYPES,
  problemActions,
  problemErrorMessage,
  type ProblemHistoryEntry,
  problemStatus,
  problemTypeName,
  type ProblemView,
} from "@/lib/problems";
import { DOCUMENT_TYPES, type LoadDocument } from "@/lib/charges";
import type { PersonName } from "@/lib/work";

import { ChooseOnArrival } from "../documents/choose-on-arrival";
import { SubmitButton } from "../work/client";

export type ProblemCommon = {
  loadId: string;
  /** "work": the Action Required panel; "load": the load's problems page. */
  origin: "work" | "load";
  itemId: string | null;
  back: string | null;
};
type Me = { membershipId: string; permissions: string[]; active: boolean };
type Refusal = { problemId: string; form: string; code: string } | null;

const TONE: Record<string, string> = { critical: "bad", high: "warn", normal: "neutral" };
const when = (iso: string) => `${new Date(iso).toISOString().slice(0, 16).replace("T", " ")} UTC`;
const docLabel = (d: LoadDocument) => `${DOCUMENT_TYPES[d.documentType] ?? d.documentType}, version ${d.version}${d.fileName ? ` (${d.fileName})` : ""}`;

/**
 * PB-02b.2: problems on a load, each with its billing impact, responsible person, evidence, history and only the
 * forms this person may use (the API decides again). Open problems first, then closed ones still holding billing.
 * A billing hold is released with its own action and a reason, by someone other than the person who set it.
 */
export function ProblemSection({
  problems,
  history,
  nameOf,
  me,
  people,
  documents,
  common,
  error,
  kept,
  allProblemsHref = null,
  canOpen,
  preselectDocumentId = null,
}: {
  problems: ProblemView[];
  history: Map<string, ProblemHistoryEntry[]>;
  nameOf: (id: string | null) => string | null;
  me: Me;
  people: PersonName[];
  documents: LoadDocument[];
  common: ProblemCommon;
  error: Refusal;
  kept: KeptProblemForm | null;
  allProblemsHref?: string | null;
  canOpen: boolean;
  /** A document just uploaded on this page: chosen as the new problem's evidence. */
  preselectDocumentId?: string | null;
}) {
  const holds = problems.filter(holdsBilling).length;
  return (
    <section aria-labelledby="problems-title" className="panel-section" data-testid="problem-section">
      <h3 id="problems-title">
        Problems{" "}
        <span className="text-muted font-normal" data-testid="problem-count">
          ({problems.filter((p) => p.status === "open").length} open{holds ? `, ${holds} holding billing` : ""})
        </span>
      </h3>
      {problems.length === 0 ? (
        <p className="text-sm text-muted" data-testid="problems-empty">
          No problems are recorded on this load.
        </p>
      ) : (
        <ol className="charges">
          {problems.map((p) => (
            <ProblemCard
              key={p.problemId}
              problem={p}
              history={history.get(p.problemId) ?? []}
              nameOf={nameOf}
              me={me}
              people={people}
              documents={documents}
              common={common}
              error={error?.problemId === p.problemId ? error : null}
              kept={kept?.problemId === p.problemId ? kept : null}
            />
          ))}
        </ol>
      )}
      {allProblemsHref ? (
        <p className="mt-3 text-sm">
          <a href={allProblemsHref} data-testid="problem-all-link">
            All problems on this load, including closed ones
          </a>
        </p>
      ) : null}
      {canOpen ? (
        <NewProblem
          people={people}
          documents={documents}
          me={me}
          common={common}
          error={error?.form === "problem-open" ? error.code : null}
          kept={kept?.action === "open" ? kept : null}
          preselectDocumentId={preselectDocumentId}
        />
      ) : null}
    </section>
  );
}

function ProblemCard({
  problem,
  history,
  nameOf,
  me,
  people,
  documents,
  common,
  error,
  kept,
}: {
  problem: ProblemView;
  history: ProblemHistoryEntry[];
  nameOf: (id: string | null) => string | null;
  me: Me;
  people: PersonName[];
  documents: LoadDocument[];
  common: ProblemCommon;
  error: Refusal;
  kept: KeptProblemForm | null;
}) {
  const status = problemStatus(problem.status);
  const may = problemActions(problem, me);
  const open = error?.form ?? null;
  const title = `${problemTypeName(problem.type)}, ${status.label.toLowerCase()}`;
  return (
    <li className="charge" id={`problem-${problem.problemId}`} data-testid="problem" data-problem={problem.problemId} aria-label={title}>
      <div className="charge-head">
        <b>{problemTypeName(problem.type)}</b>
        <span className="tag" data-tone={status.tone}>
          {status.label}
        </span>
        <span className="tag" data-tone={TONE[problem.priority] ?? "neutral"}>
          {PROBLEM_PRIORITIES[problem.priority] ?? problem.priority}
        </span>
        {holdsBilling(problem) ? (
          <span className="tag" data-tone="bad" data-testid="problem-hold">
            Billing on hold
          </span>
        ) : null}
      </div>
      <p className="text-sm">{problem.summary}</p>
      <dl className="facts">
        <dt>Responsible</dt>
        <dd data-testid="problem-responsible">{nameOf(problem.responsibleMembershipId) ?? "Not set"}</dd>
        <dt>Opened</dt>
        <dd>
          {when(problem.openedAt)} by {nameOf(problem.openedBy) ?? "someone"}
        </dd>
        {holdsBilling(problem) && problem.holdSetBy ? (
          <>
            <dt>Hold set by</dt>
            <dd>{nameOf(problem.holdSetBy) ?? "someone"}</dd>
          </>
        ) : null}
        {problem.resolution ? (
          <>
            <dt>Resolution</dt>
            <dd data-testid="problem-resolution">{problem.resolution}</dd>
          </>
        ) : null}
        {problem.reason ? (
          <>
            <dt>Reason</dt>
            <dd data-testid="problem-reason">{problem.reason}</dd>
          </>
        ) : null}
        {problem.evidenceDocumentId ? (
          <>
            <dt>Evidence</dt>
            <dd>
              <a href={`/api/session/documents/download?loadId=${problem.loadId}&documentId=${problem.evidenceDocumentId}`} download>
                Download the evidence document
              </a>
            </dd>
          </>
        ) : null}
      </dl>
      {problem.status !== "open" && holdsBilling(problem) ? (
        <p className="text-sm" data-testid="problem-closed-hold">
          The problem is closed, but billing stays on hold until an owner or manager releases it.
        </p>
      ) : null}
      {error ? (
        <p role="alert" className="work-banner" data-tone="bad" data-testid="problem-error">
          {problemErrorMessage(error.code)}
        </p>
      ) : null}

      <div className="charge-actions">
        {may.release ? (
          <Disclosure label="Release the billing hold…" open={open === "problem-release"}>
            <ProblemForm action="release" problem={problem} common={common} label="Release hold" pending="Releasing…" primary>
              <p className="text-sm">Billing can go on once the hold is released. The problem itself stays {status.label.toLowerCase()}.</p>
              <ReasonField id={`release-${problem.problemId}`} label="Reason" value={kept?.action === "release" ? kept.text : ""} />
            </ProblemForm>
          </Disclosure>
        ) : null}
        {may.releaseBlockedOwnHold ? (
          <p className="text-sm text-muted" data-testid="problem-own-hold">
            You set this billing hold, so another owner or manager must release it.
          </p>
        ) : null}
        {may.resolve ? (
          <Disclosure label="Resolve…" open={open === "problem-resolve"}>
            <ProblemForm action="resolve" problem={problem} common={common} label="Resolve problem" pending="Resolving…">
              {holdsBilling(problem) ? (
                <p className="text-sm">Resolving doesn&apos;t release the billing hold; that needs its own action.</p>
              ) : null}
              <ReasonField id={`resolve-${problem.problemId}`} label="How it was resolved" value={kept?.action === "resolve" ? kept.text : ""} />
            </ProblemForm>
          </Disclosure>
        ) : null}
        {may.change ? (
          <Disclosure label="Change…" open={open === "problem-update"}>
            <ProblemForm action="update" problem={problem} common={common} label="Save change" pending="Saving…">
              <ProblemFields
                idPrefix={`update-${problem.problemId}`}
                people={people}
                documents={documents}
                values={changeValues(problem, kept?.action === "update" ? kept : null, error?.code ?? null)}
                holdLocked={holdsBilling(problem)}
              />
            </ProblemForm>
          </Disclosure>
        ) : null}
        {may.cancel ? (
          <Disclosure label="Cancel…" open={open === "problem-cancel"}>
            <ProblemForm action="cancel" problem={problem} common={common} label="Cancel problem" pending="Cancelling…">
              <p className="text-sm">For a problem opened by mistake. {holdsBilling(problem) ? "The billing hold stays until it is released." : ""}</p>
              <ReasonField id={`cancel-${problem.problemId}`} label="Reason" value={kept?.action === "cancel" ? kept.text : ""} />
            </ProblemForm>
          </Disclosure>
        ) : null}
      </div>

      {history.length > 0 ? (
        <details className="charge-history">
          <summary>History ({history.length})</summary>
          <ol data-testid="problem-history">
            {history.map((h) => (
              <li key={h.version}>
                {when(h.changedAt)}: {problemStatus(h.status).label}, {PROBLEM_PRIORITIES[h.priority] ?? h.priority},{" "}
                {h.billingImpact === "hold" ? "billing on hold" : "billing not held"}, by {nameOf(h.changedBy) ?? "someone"}
                {h.resolution ? ` (resolution: ${h.resolution})` : ""}
                {h.reason ? ` (reason: ${h.reason})` : ""}
              </li>
            ))}
          </ol>
        </details>
      ) : null}
    </li>
  );
}

/**
 * What the change form shows: the problem as it is now, or what the person typed before a refusal. When someone else
 * changed the problem first (stale-version), only the person's summary text is kept; priority, billing impact,
 * responsible person and evidence show the latest version, so saving again never quietly undoes the other change.
 */
function changeValues(problem: ProblemView, kept: KeptProblemForm | null, code: string | null): Partial<KeptProblemForm> {
  const latest = {
    priority: problem.priority,
    billingImpact: problem.billingImpact,
    responsibleMembershipId: problem.responsibleMembershipId,
    summary: problem.summary,
    evidenceDocumentId: problem.evidenceDocumentId ?? "",
  };
  if (!kept) return latest;
  return code === "stale-version" ? { ...latest, summary: kept.summary ?? latest.summary } : kept;
}

function NewProblem({
  people,
  documents,
  me,
  common,
  error,
  kept,
  preselectDocumentId,
}: {
  people: PersonName[];
  documents: LoadDocument[];
  me: Me;
  common: ProblemCommon;
  error: string | null;
  kept: KeptProblemForm | null;
  preselectDocumentId: string | null;
}) {
  return (
    <details id="new-problem" className="charge-form mt-3" open={error !== null || preselectDocumentId !== null} data-testid="new-problem">
      <summary>Report a problem</summary>
      <form method="post" action="/api/session/problems/open" className="charge-form-body">
        <Hidden common={common} />
        <input type="hidden" name="idempotencyKey" value={randomUUID()} />
        {error ? (
          <p role="alert" className="work-banner" data-tone="bad" data-testid="new-problem-error">
            {problemErrorMessage(error)}
          </p>
        ) : null}
        <label className="field-label" htmlFor="new-problem-type">
          Type
        </label>
        <select id="new-problem-type" name="type" required className="field" defaultValue={kept?.type ?? ""}>
          <option value="">Choose…</option>
          {Object.entries(PROBLEM_TYPES).map(([value, label]) => (
            <option key={value} value={value}>
              {label}
            </option>
          ))}
        </select>
        <ProblemFields
          idPrefix="new-problem"
          people={people}
          documents={documents}
          values={kept ?? { priority: "normal", responsibleMembershipId: me.membershipId, evidenceDocumentId: preselectDocumentId ?? "" }}
          holdLocked={false}
        />
        {/* The page updates in place after an upload: what was typed stays; the new document is chosen if none is. */}
        <ChooseOnArrival selectId="new-problem-evidence" documentId={preselectDocumentId} />
        <div className="actions">
          <SubmitButton className="button-primary" pending="Reporting…">
            Report problem
          </SubmitButton>
        </div>
      </form>
    </details>
  );
}

/**
 * Priority, billing impact (chosen explicitly: no default), responsible person, summary and optional evidence. On a
 * problem that holds billing the impact can't be switched back here: that is the release, with its own reason.
 */
function ProblemFields({
  idPrefix,
  people,
  documents,
  values,
  holdLocked,
}: {
  idPrefix: string;
  people: PersonName[];
  documents: LoadDocument[];
  values: Partial<KeptProblemForm>;
  holdLocked: boolean;
}) {
  const id = (name: string) => `${idPrefix}-${name}`;
  return (
    <div className="amount-fields">
      <label className="field-label" htmlFor={id("priority")}>
        Priority
      </label>
      <select id={id("priority")} name="priority" required className="field" defaultValue={values.priority ?? "normal"}>
        {Object.entries(PROBLEM_PRIORITIES).map(([value, label]) => (
          <option key={value} value={value}>
            {label}
          </option>
        ))}
      </select>
      <fieldset className="mt-2">
        <legend className="field-label">Billing</legend>
        {holdLocked ? (
          <>
            <input type="hidden" name="billingImpact" value="hold" />
            <p className="text-sm">Billing is on hold. Release the hold with its own action and a reason.</p>
          </>
        ) : (
          <>
            <label className="check-line">
              <input type="radio" name="billingImpact" value="hold" required defaultChecked={values.billingImpact === "hold"} /> Hold
              billing until this is sorted out
            </label>
            <label className="check-line">
              <input type="radio" name="billingImpact" value="none" required defaultChecked={values.billingImpact === "none"} />{" "}
              Doesn&apos;t affect billing
            </label>
          </>
        )}
      </fieldset>
      <label className="field-label" htmlFor={id("responsible")}>
        Responsible
      </label>
      <select id={id("responsible")} name="responsibleMembershipId" required className="field" defaultValue={values.responsibleMembershipId ?? ""}>
        <option value="">Choose…</option>
        {people
          .filter((p) => p.active || p.membershipId === values.responsibleMembershipId)
          .map((p) => (
            <option key={p.membershipId} value={p.membershipId}>
              {p.displayName ?? "A member"}
              {p.active ? "" : " (left)"}
            </option>
          ))}
      </select>
      <label className="field-label" htmlFor={id("summary")}>
        Summary <span className="text-muted">(up to 300 characters)</span>
      </label>
      <textarea id={id("summary")} name="summary" required maxLength={300} rows={2} className="field" defaultValue={values.summary ?? ""} />
      <label className="field-label" htmlFor={id("evidence")}>
        Evidence document <span className="text-muted">(optional)</span>
      </label>
      <select id={id("evidence")} name="evidenceDocumentId" className="field" defaultValue={values.evidenceDocumentId ?? ""}>
        {missingEvidence(values.evidenceDocumentId, documents) ? (
          <option value={values.evidenceDocumentId}>Keep selected document (details unavailable)</option>
        ) : null}
        <option value="">No document</option>
        {documents.map((d) => (
          <option key={d.documentId} value={d.documentId}>
            {docLabel(d)}
          </option>
        ))}
      </select>
    </div>
  );
}

function ReasonField({ id, label, value }: { id: string; label: string; value: string | undefined }) {
  return (
    <>
      <label className="field-label" htmlFor={id}>
        {label} <span className="text-muted">(required, up to 300 characters)</span>
      </label>
      <textarea id={id} name="text" required maxLength={300} rows={2} className="field" defaultValue={value ?? ""} />
    </>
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

function Hidden({ common }: { common: ProblemCommon }) {
  return (
    <>
      <input type="hidden" name="loadId" value={common.loadId} />
      <input type="hidden" name="origin" value={common.origin} />
      {common.itemId ? <input type="hidden" name="itemId" value={common.itemId} /> : null}
      {common.back !== null ? <input type="hidden" name="back" value={common.back} /> : null}
    </>
  );
}

function ProblemForm({
  action,
  problem,
  common,
  label,
  pending,
  primary = false,
  children,
}: {
  action: string;
  problem: ProblemView;
  common: ProblemCommon;
  label: string;
  pending: string;
  primary?: boolean;
  children?: React.ReactNode;
}) {
  return (
    <form method="post" action={`/api/session/problems/${action}`} className="charge-form-body">
      <Hidden common={common} />
      <input type="hidden" name="problemId" value={problem.problemId} />
      <input type="hidden" name="expectedVersion" value={problem.version} />
      <input type="hidden" name="idempotencyKey" value={randomUUID()} />
      {children}
      <div className="actions">
        <SubmitButton className={primary ? "button-primary" : "button-secondary"} pending={pending}>
          {label}
        </SubmitButton>
      </div>
    </form>
  );
}
