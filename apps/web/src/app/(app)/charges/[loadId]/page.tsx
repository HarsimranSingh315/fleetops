import { cookies } from "next/headers";
import Link from "next/link";
import { notFound, redirect } from "next/navigation";

import { fleetopsOf, getAuth } from "@/lib/auth";
import { CHARGE_FORM_COOKIE, CHARGE_PAGE, chargesShown, readKeptChargeForm } from "@/lib/charges";
import { callApi, NotSignedIn } from "@/lib/fleetops-api";
import { getMe } from "@/lib/me";
import type { PersonName } from "@/lib/work";

import { ChargeSection } from "../../work/charge-section";
import { loadChargeData } from "../../work/charge-data";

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
  let load;
  let data;
  let people;
  try {
    [load, data, people] = await Promise.all([
      callApi<{ loadId: string; orderReference: string }>(`/api/v1/loads/${loadId}`),
      loadChargeData(loadId, [], true, shown, membership.permissions.includes("customers.view")),
      callApi<PersonName[]>("/api/v1/work/people"),
    ]);
  } catch (e) {
    if (e instanceof NotSignedIn) redirect(`/auth/login?returnTo=/charges/${loadId}`);
    throw e;
  }
  if (load.kind === "not-found") notFound();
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
  const kept = chargeError ? readKeptChargeForm((await cookies()).get(CHARGE_FORM_COOKIE)?.value) : null;
  const done = typeof query.done === "string" ? DONE[query.done] : undefined;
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
