import Link from "next/link";
import { redirect } from "next/navigation";

import { fleetopsOf, getAuth } from "@/lib/auth";
import { NotSignedIn } from "@/lib/fleetops-api";
import { getMe } from "@/lib/me";

// Personal data: never cached.
export const dynamic = "force-dynamic";

export const metadata = { title: "Dispatch board · FleetOps" };

/**
 * The dispatch board (FND-18): empty until the first workflow (WF-01, #81) adds orders and loads. It shows
 * the states a person can be in today: no FleetOps account, sign-in refused, API down, no organization
 * selected, or no loads yet.
 */
export default async function DispatchBoardPage() {
  const auth = getAuth();
  if (!auth) {
    return (
      <>
        <h1 className="page-title">Dispatch board</h1>
        <p className="mt-2 text-muted">Sign-in isn&apos;t set up in this environment yet.</p>
      </>
    );
  }
  const session = await auth.client.getSession();
  if (!session) {
    redirect("/auth/login?returnTo=/dispatch");
  }
  let result;
  try {
    result = await getMe();
  } catch (e) {
    if (e instanceof NotSignedIn) redirect("/auth/login?returnTo=/dispatch");
    throw e;
  }
  const selectedId = fleetopsOf(session).organizationId ?? null;

  let body: React.ReactNode;
  if (result.kind === "no-access") {
    body = (
      <p className="mt-4 max-w-prose" data-testid="no-access">
        You&apos;re signed in, but you don&apos;t have a FleetOps account yet. Ask your company&apos;s administrator for an
        invitation.
      </p>
    );
  } else if (result.kind === "refused") {
    body = (
      <p className="mt-4 max-w-prose" role="alert">
        FleetOps couldn&apos;t confirm your sign-in. Sign out and sign in again.
      </p>
    );
  } else if (result.kind !== "ok") {
    body = (
      <p className="mt-4 max-w-prose" role="status">
        FleetOps can&apos;t load the board right now. Try again in a minute.
      </p>
    );
  } else if (!result.data.memberships.some((m) => m.organizationId === selectedId)) {
    body = (
      <div className="empty-state mt-6" data-testid="board-no-organization">
        <h2 className="text-lg font-semibold">Choose an organization</h2>
        <p className="mt-1 text-muted">
          The board shows one organization&apos;s loads. Choose it at the top of the page, or on your{" "}
          <Link href="/account" className="underline underline-offset-4">
            Account
          </Link>{" "}
          page.
        </p>
      </div>
    );
  } else {
    body = (
      <div className="empty-state mt-6" data-testid="board-empty">
        <h2 className="text-lg font-semibold">No loads yet</h2>
        <p className="mt-1 text-muted">Loads for this organization will show here, with their pickup and delivery stops.</p>
      </div>
    );
  }

  return (
    <>
      <h1 className="page-title">Dispatch board</h1>
      {body}
    </>
  );
}
