import { cookies } from "next/headers";
import Link from "next/link";
import { notFound, redirect } from "next/navigation";

import { fleetopsOf, getAuth } from "@/lib/auth";
import type { LoadDocument } from "@/lib/charges";
import { callApi, NotSignedIn } from "@/lib/fleetops-api";
import { getMe } from "@/lib/me";
import { problemCookieName, readKeptProblemForm } from "@/lib/problems";
import type { PersonName } from "@/lib/work";

import { ALL_TYPES, type StoredDocument } from "@/lib/documents";

import { DocumentsSection } from "../../documents/documents-section";
import { loadProblemData } from "../problem-data";
import { ProblemSection } from "../problem-section";

export const dynamic = "force-dynamic";
export const metadata = { title: "Problems · FleetOps" };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const DONE: Record<string, string> = {
  "problem-opened": "Problem reported.",
  "problem-updated": "Problem changed.",
  "problem-resolved": "Problem resolved. A billing hold, if any, stays until it is released.",
  "problem-cancelled": "Problem cancelled. A billing hold, if any, stays until it is released.",
  "hold-released": "Billing hold released. The reason is kept in the problem's history.",
};

/**
 * PB-02b.2: every problem on one load (open, closed, and closed ones still holding billing), independent of Action
 * Required. Anyone who sees the board can read them; reporting and changing need problems.manage, releasing a hold
 * billing.hold_release. The API checks every read and command again (another organization's load is a 404).
 */
export default async function LoadProblemsPage({
  params,
  searchParams,
}: {
  params: Promise<{ loadId: string }>;
  searchParams: Promise<Record<string, string | string[] | undefined>>;
}) {
  const { loadId: raw } = await params;
  const loadId = raw.toLowerCase();
  if (!UUID.test(loadId)) notFound();
  const query = await searchParams;
  const auth = getAuth();
  if (!auth) return <h1 className="page-title">Problems</h1>;
  const session = await auth.client.getSession();
  if (!session) redirect(`/auth/login?returnTo=/problems/${loadId}`);

  let me;
  try {
    me = await getMe();
  } catch (e) {
    if (e instanceof NotSignedIn) redirect(`/auth/login?returnTo=/problems/${loadId}`);
    throw e;
  }
  const organizationId = fleetopsOf(session).organizationId ?? null;
  const membership = me.kind === "ok" ? me.data.memberships.find((m) => m.organizationId === organizationId) : undefined;
  if (!membership) {
    return (
      <>
        <h1 className="page-title">Problems</h1>
        <p className="mt-4">Choose an organization at the top of the page first.</p>
      </>
    );
  }
  if (!membership.permissions.includes("loads.view")) {
    return (
      <>
        <h1 className="page-title">Problems</h1>
        <p className="mt-4 max-w-prose" role="status" data-testid="problems-not-allowed">
          Your role in {membership.organizationName} doesn&apos;t include the dispatch board. Ask an owner if you need it.
        </p>
      </>
    );
  }

  const active = membership.organizationStatus === "active";
  const canManage = active && membership.permissions.includes("problems.manage");
  let load;
  let data;
  let people;
  let documents;
  try {
    load = await callApi<{ orderReference: string }>(`/api/v1/loads/${loadId}`);
    if (load.kind === "not-found") notFound();
    [data, people, documents] = await Promise.all([
      loadProblemData(loadId),
      callApi<PersonName[]>("/api/v1/work/people"),
      // PB-02b.3: the load's documents (list, versions, evidence choices); anyone on this page has loads.view.
      callApi<StoredDocument[]>(`/api/v1/loads/${loadId}/documents`).catch(() => null),
    ]);
  } catch (e) {
    if (e instanceof NotSignedIn) redirect(`/auth/login?returnTo=/problems/${loadId}`);
    throw e;
  }
  const everyone = people.kind === "ok" ? people.data : [];
  const names = new Map(everyone.map((p) => [p.membershipId, p]));
  const nameOf = (id: string | null) => {
    if (!id) return null;
    if (id === membership.membershipId) return "You";
    const person = names.get(id);
    return person?.displayName ? `${person.displayName}${person.active ? "" : " (left)"}` : "A former member";
  };
  const error = typeof query.error === "string" && /^[a-z0-9-]{2,40}$/.test(query.error) ? query.error : null;
  const form = typeof query.form === "string" && /^problem-[a-z]{4,7}$/.test(query.form) ? query.form : null;
  const problemId = typeof query.problem === "string" && UUID.test(query.problem) ? query.problem : "";
  const refusal = error && form ? { problemId, form, code: error } : null;
  const keptName = problemCookieName(query.kept);
  const kept = refusal && keptName ? readKeptProblemForm((await cookies()).get(keptName)?.value, loadId) : null;
  const done = typeof query.done === "string" ? DONE[query.done] : undefined;
  const replaceType = typeof query.replace === "string" && ALL_TYPES.includes(query.replace) ? query.replace : null;
  const uploadedId = typeof query.uploaded === "string" && /^([0-9a-f-]{36}|yes)$/.test(query.uploaded) ? query.uploaded : null;
  const uploadError = typeof query.uploadError === "string" && /^[A-Za-z_-]{2,40}$/.test(query.uploadError) ? query.uploadError : null;
  const reference = load.kind === "ok" ? load.data.orderReference : "this load";

  return (
    <>
      <div className="work-heading">
        <div>
          <h1 className="page-title">Problems · {reference}</h1>
          <p className="text-muted text-sm">Every problem on this load, and whether it holds billing.</p>
        </div>
        <div className="flex flex-wrap gap-2">
          <Link href={`/charges/${loadId}`} className="button-secondary">
            Charges
          </Link>
          <Link href="/work" className="button-secondary">
            Back to Action required
          </Link>
        </div>
      </div>
      {done ? (
        <p role="status" className="work-banner" data-tone="good" data-testid="problems-done">
          {done}
        </p>
      ) : null}
      <DocumentsSection
        loadId={loadId}
        origin="problems"
        documents={documents?.kind === "ok" ? documents.data : null}
        permissions={membership.permissions}
        active={active}
        replaceType={replaceType}
        uploadedId={uploadedId}
        uploadError={uploadError}
      />
      <section className="sheet charges-page" aria-label={`Problems on ${reference}`} data-testid="problems-page">
        {data ? (
          <ProblemSection
            problems={data.list}
            history={data.history}
            nameOf={nameOf}
            me={{ membershipId: membership.membershipId, permissions: membership.permissions, active }}
            people={everyone}
            documents={canManage && documents?.kind === "ok" ? (documents.data as LoadDocument[]) : []}
            common={{ loadId, origin: "load", itemId: null, back: null }}
            error={refusal}
            kept={kept}
            canOpen={canManage}
            preselectDocumentId={uploadedId && uploadedId !== "yes" ? uploadedId : null}
          />
        ) : (
          <p role="alert" className="p-4" data-testid="problems-error">
            The problems couldn&apos;t be loaded. Nothing was changed. <Link href={`/problems/${loadId}`}>Try again</Link>
          </p>
        )}
      </section>
    </>
  );
}
