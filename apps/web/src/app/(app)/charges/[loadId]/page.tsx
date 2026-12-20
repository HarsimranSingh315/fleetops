import { cookies } from "next/headers";
import Link from "next/link";
import { notFound, redirect } from "next/navigation";

import { fleetopsOf, getAuth } from "@/lib/auth";
import {
  CHARGE_FORM_COOKIE,
  CHARGE_PAGE,
  chargesShown,
  type LoadDocument,
  NEW_CHARGE_COOKIE,
  keptCookieName,
  readKeptChargeForm,
  readKeptNewCharge,
} from "@/lib/charges";
import { callApi, NotSignedIn } from "@/lib/fleetops-api";
import { getMe } from "@/lib/me";
import type { PersonName } from "@/lib/work";

import { ChargeSection } from "../../work/charge-section";
import { loadChargeData } from "../../work/charge-data";
import { ALL_TYPES, type StoredDocument } from "@/lib/documents";

import { DocumentsSection } from "../../documents/documents-section";
import { NewCharge } from "./new-charge";
import type { StopChoice } from "./new-charge-fields";

type LoadStops = {
  loadId: string;
  orderId: string;
  orderReference: string;
  stops: { stopId: string; sequence: number; type: string; locationLabel: string; arrived: string | null; departed: string | null }[];
};

export const dynamic = "force-dynamic";
export const metadata = { title: "Charges · FleetOps" };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const DONE: Record<string, string> = {
  "charge-approved": "Charge approved.",
  "charge-rejected": "Charge rejected. The reason is kept with it.",
  "charge-withdrawn": "Charge withdrawn.",
  "charge-voided": "Charge voided.",
  "charge-revised": "Revised charge entered. It now waits for approval; the rejected one stays as it was.",
  "charge-updated": "Charge changed. It waits for approval again.",
  "charge-proposed": "Charge entered. It waits for approval.",
};

/**
 * PB-02b.1: every charge on one load, independent of Action Required, so a rejected charge stays reachable after the
 * load has no charge blocker left (e.g. a rejected detention once the line haul is approved). Pending charges first,
 * then rejected ones nobody has revised, then the rest; ten at a time. Only for people with charges.read; the API
 * checks every read and decision again (another organization's load is a 404).
 */
export default async function LoadChargesPage({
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
  if (!auth) return <h1 className="page-title">Charges</h1>;
  const session = await auth.client.getSession();
  if (!session) redirect(`/auth/login?returnTo=/charges/${loadId}`);

  let me;
  try {
    me = await getMe();
  } catch (e) {
    if (e instanceof NotSignedIn) redirect(`/auth/login?returnTo=/charges/${loadId}`);
    throw e;
  }
  const organizationId = fleetopsOf(session).organizationId ?? null;
  const membership = me.kind === "ok" ? me.data.memberships.find((m) => m.organizationId === organizationId) : undefined;
  if (!membership) {
    return (
      <>
        <h1 className="page-title">Charges</h1>
        <p className="mt-4">Choose an organization at the top of the page first.</p>
      </>
    );
  }
  if (!membership.permissions.includes("charges.read")) {
    return (
      <>
        <h1 className="page-title">Charges</h1>
        <p className="mt-4 max-w-prose" role="status" data-testid="charges-not-allowed">
          Your role in {membership.organizationName} doesn&apos;t include charges. Ask an owner if you need them.
        </p>
      </>
    );
  }

  const shown = chargesShown(query.charges);
  const canPropose = membership.permissions.includes("charges.propose") && membership.organizationStatus === "active";
  let load;
  let data;
  let people;
  let documents;
  try {
    load = await callApi<LoadStops>(`/api/v1/loads/${loadId}`);
    if (load.kind === "not-found") notFound();
    [data, people, documents] = await Promise.all([
      loadChargeData(
        loadId,
        [],
        true,
        shown,
        membership.permissions.includes("customers.view"),
        load.kind === "ok" ? load.data.orderId : undefined,
      ),
      callApi<PersonName[]>("/api/v1/work/people"),
      // PB-02b.3: the load's documents (list, versions, evidence choices); the list needs loads.view.
      membership.permissions.includes("loads.view")
        ? callApi<StoredDocument[]>(`/api/v1/loads/${loadId}/documents`).catch(() => null)
        : Promise.resolve(null),
    ]);
  } catch (e) {
    if (e instanceof NotSignedIn) redirect(`/auth/login?returnTo=/charges/${loadId}`);
    throw e;
  }
  const names = new Map((people.kind === "ok" ? people.data : []).map((p) => [p.membershipId, p]));
  const nameOf = (id: string | null) => {
    if (!id) return null;
    if (id === membership.membershipId) return "You";
    const person = names.get(id);
    return person?.displayName ? `${person.displayName}${person.active ? "" : " (left)"}` : "A former member";
  };
  const error = typeof query.error === "string" && /^[a-z0-9-]{2,40}$/.test(query.error) ? query.error : null;
  const chargeId = typeof query.charge === "string" && UUID.test(query.charge) ? query.charge : null;
  const form = typeof query.form === "string" && /^[a-z]{4,10}$/.test(query.form) ? query.form : null;
  const chargeError = error && chargeId && form ? { chargeId, form, code: error } : null;
  // Each refusal's typed values live in their own cookie named by the redirect's token, for this load only.
  const keptChargeName = keptCookieName(CHARGE_FORM_COOKIE, query.kept);
  const kept = chargeError && keptChargeName ? readKeptChargeForm((await cookies()).get(keptChargeName)?.value, loadId) : null;
  const done = typeof query.done === "string" ? DONE[query.done] : undefined;
  const newError = error && form === "propose" ? error : null;
  const replaceType = typeof query.replace === "string" && ALL_TYPES.includes(query.replace) ? query.replace : null;
  const uploadedId = typeof query.uploaded === "string" && /^([0-9a-f-]{36}|yes)$/.test(query.uploaded) ? query.uploaded : null;
  const uploadError = typeof query.uploadError === "string" && /^[A-Za-z_-]{2,40}$/.test(query.uploadError) ? query.uploadError : null;
  const loadDocuments: LoadDocument[] = documents?.kind === "ok" ? documents.data : [];
  const keptNewName = keptCookieName(NEW_CHARGE_COOKIE, query.kept);
  const keptNew = newError && keptNewName ? readKeptNewCharge((await cookies()).get(keptNewName)?.value, loadId) : null;
  const duplicateIds = typeof query.dup === "string" ? query.dup.split(",").filter((id) => UUID.test(id)).slice(0, 20) : [];
  const duplicates = newError === "possible-duplicate" && data ? data.all.filter((c) => duplicateIds.includes(c.id)) : [];
  const stops: StopChoice[] =
    load.kind === "ok"
      ? [...load.data.stops]
          .sort((a, b) => a.sequence - b.sequence)
          .map((s) => ({
            stopId: s.stopId,
            label: `${s.type === "pickup" ? "Pickup" : "Delivery"}: ${s.locationLabel}`,
            period: s.arrived && s.departed ? `${s.arrived} to ${s.departed}` : null,
          }))
      : [];
  const reference = load.kind === "ok" ? load.data.orderReference : "this load";

  return (
    <>
      <div className="work-heading">
        <div>
          <h1 className="page-title">Charges · {reference}</h1>
          <p className="text-muted text-sm">Every charge on this load, including approved, rejected, withdrawn and voided ones.</p>
        </div>
        <Link href="/work" className="button-secondary">
          Back to Action required
        </Link>
      </div>
      {done ? (
        <p role="status" className="work-banner" data-tone="good" data-testid="charges-done">
          {done}
        </p>
      ) : null}
      {membership.permissions.includes("loads.view") ? (
        <DocumentsSection
          loadId={loadId}
          origin="charges"
          documents={documents?.kind === "ok" ? documents.data : null}
          permissions={membership.permissions}
          active={membership.organizationStatus === "active"}
          replaceType={replaceType}
          uploadedId={uploadedId}
          uploadError={uploadError}
        />
      ) : null}
      {canPropose && data ? (
        <NewCharge
          // Rebuilt when a document was just uploaded (the page updates in place), so it starts with that evidence chosen.
          key={uploadedId ?? "new-charge"}
          preselectDocumentId={uploadedId}
          loadId={loadId}
          shown={shown}
          termsVersion={data.termsVersion}
          currency={data.termsCurrency}
          stops={stops}
          documents={loadDocuments}
          error={newError}
          duplicates={duplicates}
          kept={keptNew}
          keptToken={keptNew && typeof query.kept === "string" ? query.kept : null}
        />
      ) : null}
      <section className="sheet charges-page" aria-label={`Charges on ${reference}`} data-testid="charges-page">
        {data ? (
          <ChargeSection
            charges={data.list}
            total={data.total}
            showMoreHref={data.total > data.list.length ? `/charges/${loadId}?charges=${shown + CHARGE_PAGE}#charges-title` : null}
            allChargesHref={null}
            history={data.history}
            totals={data.totals}
            nameOf={nameOf}
            canPropose={membership.permissions.includes("charges.propose")}
            active={membership.organizationStatus === "active"}
            common={{ loadId, origin: "load", itemId: null, back: null, shown, next: null, termsVersion: data.termsVersion }}
            error={chargeError}
            kept={kept}
            documents={canPropose ? loadDocuments : null}
          />
        ) : (
          <p role="alert" className="p-4" data-testid="charges-error">
            The charges couldn&apos;t be loaded. <Link href={`/charges/${loadId}`}>Try again</Link>
          </p>
        )}
      </section>
    </>
  );
}
