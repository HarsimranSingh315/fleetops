import { cookies } from "next/headers";
import Link from "next/link";
import { redirect } from "next/navigation";

import { fleetopsOf, getAuth } from "@/lib/auth";
import { type ApiResult, callApi, NotSignedIn } from "@/lib/fleetops-api";
import {
  CHARGE_FORM_COOKIE,
  CHARGE_PAGE,
  chargeErrorMessage,
  chargesShown,
  keptCookieName,
  readKeptChargeForm,
} from "@/lib/charges";
import { getMe } from "@/lib/me";
import {
  ageText,
  apiQuery,
  blockerName,
  type Eligible,
  isItemId,
  KINDS,
  moneyText,
  type Ownership,
  PAGE_SIZE,
  type PersonName,
  PRIORITIES,
  readState,
  REASON_COOKIE,
  rolesText,
  SORTS,
  VIEWS,
  type WorkItem,
  type WorkPage,
  type WorkState,
  workErrorMessage,
  workHref,
  isZero,
} from "@/lib/work";

import type { LoadDocument } from "@/lib/charges";
import { problemCookieName, problemErrorMessage, readKeptProblemForm } from "@/lib/problems";

import { loadProblemData } from "../problems/problem-data";
import { loadChargeData } from "./charge-data";
import { FilterDrawer, OfflineNotice } from "./client";
import { WorkPanel } from "./panel";

// Personal data: never cached.
export const dynamic = "force-dynamic";

export const metadata = { title: "Action required · FleetOps" };

const DONE: Record<string, string> = {
  "charge-approved": "Charge approved. Totals and blockers below are up to date.",
  "charge-rejected": "Charge rejected. The reason is kept with it.",
  "charge-withdrawn": "Charge withdrawn.",
  "charge-voided": "Charge voided.",
  "charge-revised": "Revised charge entered. It now waits for approval.",
  "charge-updated": "Charge changed. It waits for approval again.",
  "problem-opened": "Problem reported.",
  "problem-updated": "Problem changed.",
  "problem-resolved": "Problem resolved. A billing hold, if any, stays until it is released.",
  "problem-cancelled": "Problem cancelled. A billing hold, if any, stays until it is released.",
  "hold-released": "Billing hold released. The reason is kept in the problem's history.",
  claimed: "You have this item now.",
  released: "You gave this item back to the team.",
  assigned: "Assigned. The person now sees it in their work.",
};

/**
 * PB-02: the Action Required workspace. Every delivered load that can't be billed yet, why, how long, who fixes it,
 * and the money waiting per currency. Server-rendered from the real API (#153, G-1, G-5, G-6, G-7); works without
 * JavaScript. The page state (view, search, filters, sort, page, selected item) lives in the URL, so it survives
 * opening an item and every action. Financial details appear only when the API includes them (billing.read).
 */
export default async function WorkPageRoute({
  searchParams,
}: {
  searchParams: Promise<Record<string, string | string[] | undefined>>;
}) {
  const auth = getAuth();
  if (!auth) {
    return (
      <>
        <h1 className="page-title">Action required</h1>
        <p className="mt-2 text-muted">
          Sign-in isn&apos;t set up in this environment yet.
        </p>
      </>
    );
  }
  const session = await auth.client.getSession();
  if (!session) {
    redirect("/auth/login?returnTo=/work");
  }
  const params = await searchParams;
  const state = readState(params);
  const selectedId = isItemId(params.item) ? params.item : null;
  const error =
    typeof params.error === "string" && /^[a-z0-9-]{2,40}$/.test(params.error)
      ? params.error
      : null;
  const done = typeof params.done === "string" ? DONE[params.done] : undefined;

  let me;
  try {
    me = await getMe();
  } catch (e) {
    if (e instanceof NotSignedIn) redirect("/auth/login?returnTo=/work");
    throw e;
  }
  const organizationId = fleetopsOf(session).organizationId ?? null;
  const membership =
    me.kind === "ok"
      ? me.data.memberships.find((m) => m.organizationId === organizationId)
      : undefined;

  if (!membership) {
    return (
      <>
        <h1 className="page-title">Action required</h1>
        <div className="empty-state mt-6" data-testid="work-no-organization">
          {me.kind === "ok"
            ? "Choose an organization at the top of the page to see its work."
            : "FleetOps can't load your account right now. Try again in a moment."}
        </div>
      </>
    );
  }
  if (!membership.permissions.includes("loads.view")) {
    return (
      <>
        <h1 className="page-title">Action required</h1>
        <p
          className="mt-4 max-w-prose"
          role="status"
          data-testid="work-not-allowed"
        >
          Your role in {membership.organizationName} doesn&apos;t include the
          work list. Ask an owner if you need it.
        </p>
      </>
    );
  }

  let list: ApiResult<WorkPage>;
  let people: ApiResult<PersonName[]>;
  try {
    [list, people] = await Promise.all([
      callApi<WorkPage>(apiQuery(state)),
      callApi<PersonName[]>("/api/v1/work/people"),
    ]);
  } catch (e) {
    if (e instanceof NotSignedIn) redirect("/auth/login?returnTo=/work");
    throw e;
  }
  const names = new Map(
    (people.kind === "ok" ? people.data : []).map((p) => [p.membershipId, p]),
  );
  const nameOf = (id: string | null) => {
    if (!id) return null;
    if (id === membership.membershipId) return "You";
    const person = names.get(id);
    return person?.displayName
      ? `${person.displayName}${person.active ? "" : " (left)"}`
      : "A former member";
  };

  // The selected item: from this page, or (when filters hide it) from its load's own list, so an action never
  // loses the item the person was working on.
  let selected: WorkItem | null = null;
  let selectedHidden = false;
  if (selectedId && list.kind === "ok") {
    selected = list.data.items.find((i) => i.id === selectedId) ?? null;
    if (!selected) {
      const uuid = selectedId.slice(selectedId.indexOf(":") + 1);
      const byLoad = await callApi<WorkPage>(
        `/api/v1/work/action-required?view=ALL&size=200&loadId=${uuid}`,
      ).catch(() => null);
      selected =
        byLoad?.kind === "ok"
          ? (byLoad.data.items.find((i) => i.id === selectedId) ?? null)
          : null;
      selectedHidden = selected !== null;
    }
  }
  let ownership: Ownership | null = null;
  let eligible: ApiResult<Eligible> | null = null;
  const wantsAssign = params.assign === "1";
  if (selected) {
    const history = await callApi<Ownership>(
      `/api/v1/work/items/${encodeURIComponent(selected.id)}/assignment`,
    ).catch(() => null);
    ownership = history?.kind === "ok" ? history.data : null;
    if (
      wantsAssign &&
      membership.permissions.includes("work.assign") &&
      membership.organizationStatus === "active"
    ) {
      eligible = await callApi<Eligible>(
        `/api/v1/work/items/${encodeURIComponent(selected.id)}/eligible-assignees`,
      ).catch(() => null);
    }
  }
  // PB-02b.1: the charges behind a charge item, only for people who may read charges (the API checks again).
  const CHARGE_CODES = ["CHARGES_PENDING", "CHARGE_EVIDENCE_MISSING", "LINE_HAUL_MISSING", "CURRENCY_MISMATCH"];
  const shown = chargesShown(params.charges);
  const chargeData =
    selected && membership.permissions.includes("charges.read") && (selected.kind === "CHARGE" || CHARGE_CODES.includes(selected.code))
      ? await loadChargeData(selected.loadId, selected.references.chargeIds ?? [], false, shown, membership.permissions.includes("customers.view"))
      : null;
  // The next charge decision this person can make, after the selected item, in the same filtered and sorted list
  // (this page, then the next page). Never decided automatically: it is only opened.
  const DECIDE = ["approve_charge", "reject_charge"];
  const decidable = (i: WorkItem) => i.id !== selected?.id && i.permittedActions.some((a) => DECIDE.includes(a));
  const labelOf = (i: WorkItem) => `${i.loadReference}, ${blockerName(i.code)}`;
  let next: { item: string; page: number; label: string } | null = null;
  if (chargeData && list.kind === "ok") {
    const here = list.data.items;
    const at = here.findIndex((i) => i.id === selected!.id);
    const after = here.slice(at + 1).find(decidable);
    if (after) {
      next = { item: after.id, page: state.page, label: labelOf(after) };
    } else if ((state.page + 1) * PAGE_SIZE < list.data.total) {
      const following = await callApi<WorkPage>(apiQuery({ ...state, page: state.page + 1 })).catch(() => null);
      const first = following?.kind === "ok" ? following.data.items.find(decidable) : undefined;
      if (first) next = { item: first.id, page: state.page + 1, label: labelOf(first) };
    }
  }
  const charges = chargeData
    ? {
        list: chargeData.list,
        total: chargeData.total,
        showMoreHref:
          chargeData.total > chargeData.list.length
            ? `${workHref(state, { item: selected!.id, charges: String(shown + CHARGE_PAGE) })}#charges-title`
            : null,
        history: chargeData.history,
        totals: chargeData.totals,
        common: { shown, next, termsVersion: chargeData.termsVersion },
      }
    : null;
  const chargeParam = typeof params.charge === "string" && /^[0-9a-f-]{36}$/.test(params.charge) ? params.charge : null;
  const formParam = typeof params.form === "string" && /^[a-z]{4,10}$/.test(params.form) ? params.form : null;
  const chargeError = error && chargeParam && formParam ? { chargeId: chargeParam, form: formParam, code: error } : null;
  const keptName = keptCookieName(CHARGE_FORM_COOKIE, params.kept);
  const keptCharge =
    chargeError && keptName && selected ? readKeptChargeForm((await cookies()).get(keptName)?.value, selected.loadId) : null;
  // PB-02b.2: the problem behind a problem item (open problems and billing holds), with its forms.
  const problemId = selected?.references.problemId ?? null;
  const problemForm = typeof params.form === "string" && /^problem-[a-z]{4,7}$/.test(params.form) ? params.form : null;
  const problemError = error && problemForm ? { problemId: typeof params.problem === "string" ? params.problem : "", form: problemForm, code: error } : null;
  const canManageProblems = membership.organizationStatus === "active" && membership.permissions.includes("problems.manage");
  const [problemData, problemDocuments] =
    selected && problemId
      ? await Promise.all([
          loadProblemData(selected.loadId, [problemId]),
          canManageProblems ? callApi<LoadDocument[]>(`/api/v1/loads/${selected.loadId}/documents`).catch(() => null) : Promise.resolve(null),
        ])
      : [null, null];
  const keptProblemName = problemCookieName(params.kept);
  const keptProblem =
    problemError && keptProblemName && selected ? readKeptProblemForm((await cookies()).get(keptProblemName)?.value, selected.loadId) : null;
  const keptReason = error && !chargeError && !problemError ? ((await cookies()).get(REASON_COOKIE)?.value ?? "") : "";
  const page = list.kind === "ok" ? list.data : null;

  return (
    <>
      <div className="work-heading">
        <div>
          <h1 className="page-title">Action required</h1>
          <p className="text-muted text-sm">
            Open problems on any load, and delivered loads that can&apos;t be
            billed yet: why, for how long, and who fixes it.
          </p>
        </div>
        <Link
          href={workHref(state, { item: selected?.id })}
          className="button-secondary"
          data-testid="work-refresh"
        >
          Refresh
        </Link>
      </div>
      <OfflineNotice />
      {done && selected ? (
        <p
          role="status"
          className="work-banner"
          data-tone="good"
          data-testid="work-done"
        >
          {done}
        </p>
      ) : null}

      <div
        className={`work-layout${selected || selectedId ? " has-panel" : ""}${charges ? " wide" : ""}`}
      >
        <section
          className="sheet"
          aria-labelledby="work-list-title"
          data-testid="work-list"
        >
          <h2 id="work-list-title" className="sr-only">
            Work list
          </h2>
          <nav className="pills" aria-label="Work views">
            {VIEWS.map((v) => (
              <Link
                key={v.key}
                href={workHref({ ...state, view: v.key, page: 0 })}
                aria-current={state.view === v.key ? "page" : undefined}
                data-testid={`view-${v.key}`}
              >
                {v.label}
                {page ? (
                  <span className="count">{page.views[v.key] ?? 0}</span>
                ) : null}
              </Link>
            ))}
          </nav>
          {page?.financialDetails && page.blocked ? (
            <AtRisk blocked={page.blocked} />
          ) : null}
          <Filters state={state} page={page} />
          {list.kind !== "ok" ? (
            <div role="alert" className="work-empty" data-testid="work-error">
              <p className="font-semibold">
                The work list couldn&apos;t be loaded.
              </p>
              <p className="text-muted">
                {list.kind === "no-access"
                  ? "Your access to this organization changed. Choose an organization again at the top of the page."
                  : "FleetOps didn't answer, or a filter wasn't accepted. Your search and filters are kept."}
              </p>
              <p className="mt-3 flex flex-wrap justify-center gap-2">
                <Link href={workHref(state)} className="button-secondary">
                  Try again
                </Link>
                <Link href="/work" className="button-secondary">
                  Clear filters
                </Link>
              </p>
            </div>
          ) : page && page.items.length === 0 ? (
            <Empty state={state} />
          ) : page ? (
            <WorkTable
              page={page}
              state={state}
              selectedId={selected?.id ?? selectedId}
              nameOf={nameOf}
            />
          ) : null}
          {page && page.total > 0 ? <Pager page={page} state={state} /> : null}
        </section>

        {selected ? (
          <WorkPanel
            item={selected}
            state={state}
            me={{
              membershipId: membership.membershipId,
              permissions: membership.permissions,
              active: membership.organizationStatus === "active",
            }}
            nameOf={nameOf}
            ownership={ownership}
            eligible={eligible}
            wantsAssign={wantsAssign}
            error={error}
            keptReason={keptReason}
            hiddenByFilters={selectedHidden}
            financial={page?.financialDetails ?? false}
            charges={charges}
            chargeError={chargeError}
            keptCharge={keptCharge}
            canPropose={membership.permissions.includes("charges.propose")}
            problems={
              problemData
                ? {
                    data: problemData,
                    people: people.kind === "ok" ? people.data : [],
                    documents: problemDocuments?.kind === "ok" ? problemDocuments.data : [],
                    error: problemError,
                    kept: keptProblem,
                  }
                : null
            }
          />
        ) : selectedId ? (
          <aside
            className="work-panel"
            aria-labelledby="work-panel-title"
            data-testid="work-panel-gone"
          >
            <div className="work-panel-head">
              <h2 id="work-panel-title" tabIndex={-1}>
                {done ? "Done" : "Item no longer listed"}
              </h2>
              <Link href={workHref(state)} className="button-secondary">
                Close
              </Link>
            </div>
            {done ? (
              <p role="status" className="p-4 text-sm" data-testid="work-done">
                {done} This item is resolved, so it has left the work list.
              </p>
            ) : (
              <p role={error ? "alert" : undefined} className="p-4 text-sm" data-testid="work-gone-message">
                {chargeError
                  ? `${chargeErrorMessage(chargeError.code)} `
                  : problemError
                    ? `${problemErrorMessage(problemError.code)} `
                    : error && error !== "not-found"
                    ? `${workErrorMessage(error)} `
                    : ""}
                This item isn&apos;t in the work list any more. It may have been resolved.
              </p>
            )}
          </aside>
        ) : null}
      </div>
    </>
  );
}

function AtRisk({ blocked }: { blocked: NonNullable<WorkPage["blocked"]> }) {
  const shown = blocked.filter(
    (b) => !isZero(b.approved) || !isZero(b.pending),
  );
  return (
    <div className="summary" data-testid="work-at-risk">
      <span className="text-muted">Waiting to be billed in this list</span>
      {shown.length === 0 ? (
        <span>No charges entered yet</span>
      ) : (
        shown.map((b) => (
          <span
            key={b.currency}
            className="at-risk"
            data-testid={`at-risk-${b.currency}`}
          >
            <span>
              <strong className="amount">
                {moneyText(b.approved, b.currency)}
              </strong>{" "}
              approved
            </span>
            <span>
              <span className="amount">
                {moneyText(b.pending, b.currency)}
              </span>{" "}
              pending
            </span>
          </span>
        ))
      )}
      <span className="text-muted">
        Each currency on its own; never added together.
      </span>
    </div>
  );
}

function Filters({ state, page }: { state: WorkState; page: WorkPage | null }) {
  const codes = Object.keys(page?.counts ?? {}).sort();
  if (state.code && !codes.includes(state.code)) codes.push(state.code);
  return (
    <form
      method="get"
      action="/work"
      role="search"
      aria-label="Search and filter work"
      className="tools"
    >
      {state.view !== "team" ? (
        <input type="hidden" name="view" value={state.view} />
      ) : null}
      <div className="search">
        <label htmlFor="work-q" className="sr-only">
          Search loads, blockers or customers
        </label>
        <input
          id="work-q"
          name="q"
          type="search"
          minLength={2}
          maxLength={100}
          defaultValue={state.q}
          placeholder="Load, blocker or customer"
        />
      </div>
      <button type="submit" className="button-secondary">
        Apply
      </button>
      <FilterDrawer
        active={
          [
            state.code,
            state.kind,
            state.priority,
            state.currency,
            state.actionable,
          ].filter(Boolean).length
        }
      >
        <label className="tool">
          <span className="sr-only">Blocker</span>
          <select name="code" defaultValue={state.code}>
            <option value="">All blockers</option>
            {codes.map((c) => (
              <option key={c} value={c}>
                {blockerName(c)}
              </option>
            ))}
          </select>
        </label>
        <label className="tool">
          <span className="sr-only">Kind</span>
          <select name="kind" defaultValue={state.kind}>
            <option value="">All kinds</option>
            {Object.entries(KINDS).map(([k, label]) => (
              <option key={k} value={k}>
                {label}
              </option>
            ))}
          </select>
        </label>
        <label className="tool">
          <span className="sr-only">Priority</span>
          <select name="priority" defaultValue={state.priority}>
            <option value="">All priorities</option>
            {Object.entries(PRIORITIES).map(([k, label]) => (
              <option key={k} value={k}>
                {label}
              </option>
            ))}
          </select>
        </label>
        {page?.financialDetails ? (
          <label className="tool">
            <span className="sr-only">Currency</span>
            <select name="currency" defaultValue={state.currency}>
              <option value="">Both currencies</option>
              <option value="CAD">CAD</option>
              <option value="USD">USD</option>
            </select>
          </label>
        ) : null}
        <label className="tool">
          <span className="sr-only">Sort</span>
          <select name="sort" defaultValue={state.sort}>
            {Object.entries(SORTS).map(([k, label]) => (
              <option key={k} value={k}>
                Sort: {label}
              </option>
            ))}
          </select>
        </label>
        <label className="tool check">
          <input
            type="checkbox"
            name="actionable"
            value="1"
            defaultChecked={state.actionable}
          />{" "}
          Only what I can fix
        </label>
        {state.q ||
        state.code ||
        state.kind ||
        state.priority ||
        state.currency ||
        state.actionable ||
        state.sort !== "priority" ? (
          <Link
            href={workHref({
              ...state,
              q: "",
              code: "",
              kind: "",
              priority: "",
              currency: "",
              actionable: false,
              sort: "priority",
              page: 0,
            })}
          >
            Clear
          </Link>
        ) : null}
      </FilterDrawer>
    </form>
  );
}

const TONE: Record<string, string> = {
  critical: "bad",
  high: "warn",
  normal: "neutral",
};

function WorkTable({
  page,
  state,
  selectedId,
  nameOf,
}: {
  page: WorkPage;
  state: WorkState;
  selectedId: string | null;
  nameOf: (id: string | null) => string | null;
}) {
  return (
    <div className="work-scroll">
      <table className="work-table" role="table" data-testid="work-table">
        <caption className="sr-only">
          {page.total} items, sorted by{" "}
          {(SORTS[state.sort] ?? "priority").toLowerCase()}
        </caption>
        <thead role="rowgroup">
          <tr role="row">
            <th scope="col" role="columnheader">
              Load
            </th>
            <th scope="col" role="columnheader">
              Blocker
            </th>
            <th scope="col" role="columnheader">
              Priority
            </th>
            <th scope="col" role="columnheader">
              Age
            </th>
            <th scope="col" role="columnheader">
              Responsible
            </th>
            {page.financialDetails ? (
              <th scope="col" role="columnheader">
                Waiting to bill
              </th>
            ) : null}
          </tr>
        </thead>
        <tbody role="rowgroup">
          {page.items.map((item) => {
            const selected = item.id === selectedId;
            const person = nameOf(item.responsibleMembershipId);
            return (
              <tr
                role="row"
                key={item.id}
                className={selected ? "sel" : undefined}
                data-testid="work-row"
                data-item={item.id}
              >
                <td role="cell">
                  <Link
                    href={workHref(state, { item: item.id })}
                    className="id"
                    aria-current={selected ? "true" : undefined}
                    aria-label={`${item.loadReference}: ${blockerName(item.code)}`}
                  >
                    {item.loadReference}
                  </Link>
                  {item.customerName ? (
                    <small>{item.customerName}</small>
                  ) : null}
                </td>
                <td role="cell">
                  {blockerName(item.code)}
                  <small>{KINDS[item.kind] ?? item.kind}</small>
                </td>
                <td role="cell">
                  <span
                    className="tag"
                    data-tone={TONE[item.priority] ?? "neutral"}
                  >
                    {PRIORITIES[item.priority] ?? item.priority}
                  </span>
                </td>
                <td role="cell">
                  {ageText(item.ageHours)}
                  <small>
                    {item.ageBasis === "delivery"
                      ? "since delivery"
                      : "since it began"}
                  </small>
                </td>
                <td role="cell">
                  {person ?? <span className="text-muted">Unassigned</span>}
                  <small>
                    {person
                      ? item.responsibleBasis === "load_owner"
                        ? "load owner"
                        : "has it"
                      : rolesText(item.responsibleRoles)}
                  </small>
                </td>
                {page.financialDetails ? (
                  <td role="cell" className="money-cell">
                    {(item.amounts ?? []).length === 0
                      ? "—"
                      : (item.amounts ?? []).map((a) => (
                          <span key={a.currency} className="block">
                            <span className="amount">
                              {moneyText(a.approved, a.currency)}
                            </span>
                            {!isZero(a.pending) ? (
                              <small>
                                <span className="amount">
                                  {moneyText(a.pending, a.currency)}
                                </span>{" "}
                                pending
                              </small>
                            ) : null}
                          </span>
                        ))}
                  </td>
                ) : null}
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
}

function Empty({ state }: { state: WorkState }) {
  const filtered =
    state.q ||
    state.code ||
    state.kind ||
    state.priority ||
    state.currency ||
    state.actionable;
  return (
    <div className="work-empty" data-testid="work-empty" role="status">
      <p className="font-semibold">
        {filtered
          ? "No work matches these filters."
          : state.view === "mine"
            ? "Nothing is waiting for you."
            : "Nothing is waiting here."}
      </p>
      <p className="text-muted">
        {filtered
          ? "Change the search or filters to see more."
          : state.view === "mine"
            ? "Items you claim or are given appear here. The team queue shows what your role can fix."
            : "No open problems, and every delivered load in this view can be billed, as far as FleetOps knows."}
      </p>
      <p className="mt-3 flex flex-wrap justify-center gap-2">
        {filtered ? (
          <Link
            href={workHref({
              ...state,
              q: "",
              code: "",
              kind: "",
              priority: "",
              currency: "",
              actionable: false,
              page: 0,
            })}
            className="button-secondary"
          >
            Clear filters
          </Link>
        ) : state.view !== "team" ? (
          <Link
            href={workHref({ ...state, view: "team", page: 0 })}
            className="button-secondary"
          >
            Open the team queue
          </Link>
        ) : null}
      </p>
    </div>
  );
}

function Pager({ page, state }: { page: WorkPage; state: WorkState }) {
  const first = page.page * PAGE_SIZE + 1;
  const last = Math.min(page.total, first + page.items.length - 1);
  const hasNext = last < page.total;
  return (
    <nav className="foot row" aria-label="Pages">
      <span data-testid="work-count">
        {first}–{last} of {page.total}
      </span>
      <span className="flex gap-2">
        {page.page > 0 ? (
          <Link
            href={workHref({ ...state, page: page.page - 1 })}
            className="button-secondary"
            rel="prev"
          >
            Previous
          </Link>
        ) : null}
        {hasNext ? (
          <Link
            href={workHref({ ...state, page: page.page + 1 })}
            className="button-secondary"
            rel="next"
          >
            Next
          </Link>
        ) : null}
      </span>
    </nav>
  );
}
