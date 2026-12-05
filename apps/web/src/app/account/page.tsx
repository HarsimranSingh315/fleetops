import { redirect } from "next/navigation";

import { getAuth, fleetopsOf } from "@/lib/auth";
import { callApi, NotSignedIn, type Me } from "@/lib/fleetops-api";

// Personal data: never cached.
export const dynamic = "force-dynamic";

const ROLE_NAMES: Record<string, string> = {
  owner: "Owner",
  admin: "Administrator",
  manager: "Manager",
  dispatcher: "Dispatcher",
  support: "Customer support",
  accounting: "Accounting",
  driver: "Driver",
};

const ERRORS: Record<string, string> = {
  organization: "That organization isn't available to you. Pick one from the list.",
};

export default async function AccountPage({ searchParams }: { searchParams: Promise<{ error?: string }> }) {
  const auth = getAuth();
  if (!auth) {
    return (
      <>
        <h1 className="text-2xl font-semibold tracking-tight">Account</h1>
        <p className="mt-2 text-muted">Sign-in isn&apos;t set up in this environment yet.</p>
      </>
    );
  }
  const session = await auth.client.getSession();
  if (!session) {
    redirect("/auth/login?returnTo=/account");
  }
  const { error } = await searchParams;
  const selected = fleetopsOf(session).organizationId ?? null;

  let result;
  try {
    result = await callApi<Me>("/api/v1/me", { organizationId: null });
  } catch (e) {
    if (e instanceof NotSignedIn) redirect("/auth/login?returnTo=/account");
    throw e;
  }

  return (
    <>
      <h1 className="text-2xl font-semibold tracking-tight">Account</h1>
      {error && ERRORS[error] ? (
        <p role="alert" className="mt-4 rounded border border-bad px-3 py-2 text-bad">
          {ERRORS[error]}
        </p>
      ) : null}

      {result.kind === "no-access" ? (
        <p className="mt-4 max-w-prose" data-testid="no-access">
          You&apos;re signed in, but you don&apos;t have a FleetOps account yet. Ask your company&apos;s administrator for an
          invitation.
        </p>
      ) : result.kind === "refused" ? (
        <div className="mt-4 max-w-prose" role="alert" data-testid="sign-in-refused">
          <p>FleetOps couldn&apos;t confirm your sign-in, so your account can&apos;t be shown.</p>
          <p className="mt-2">
            Check that your computer&apos;s date and time are set automatically, then sign out and sign in again. If it
            keeps happening, tell your FleetOps administrator.
          </p>
        </div>
      ) : result.kind !== "ok" ? (
        <p className="mt-4 max-w-prose" role="status">
          FleetOps can&apos;t load your account right now. Try again in a minute.
        </p>
      ) : (
        <>
          <p className="mt-2 text-muted">
            Signed in as <span data-testid="display-name">{result.data.displayName}</span> ({result.data.email})
          </p>
          <h2 className="mt-8 text-lg font-semibold">Your organizations</h2>
          {result.data.memberships.length === 0 ? (
            <p className="mt-2" data-testid="no-organizations">
              You aren&apos;t a member of any organization right now.
            </p>
          ) : (
            <ul className="mt-3 max-w-xl divide-y divide-rule rounded-md border border-rule bg-surface">
              {result.data.memberships.map((m) => (
                <li key={m.organizationId} className="flex items-center justify-between px-4 py-3">
                  <div>
                    <p className="font-medium">{m.organizationName}</p>
                    <p className="text-sm text-muted">{m.roles.map((r) => ROLE_NAMES[r] ?? r).join(", ")}</p>
                  </div>
                  {selected === m.organizationId ? (
                    <span className="text-sm font-semibold" data-testid="selected-organization">
                      Selected
                    </span>
                  ) : (
                    <form method="post" action="/api/session/organization">
                      <input type="hidden" name="organizationId" value={m.organizationId} />
                      <button type="submit" className="rounded border border-rule px-3 py-1 text-sm font-medium">
                        Switch to {m.organizationName}
                      </button>
                    </form>
                  )}
                </li>
              ))}
            </ul>
          )}
        </>
      )}

      <h2 className="mt-10 text-lg font-semibold">Sign out</h2>
      <div className="mt-3 flex flex-wrap gap-3">
        <a href="/auth/logout" className="rounded border border-rule px-3 py-1 text-sm font-medium">
          Sign out
        </a>
        <form method="post" action="/api/session/sign-out-everywhere">
          <button type="submit" className="rounded border border-rule px-3 py-1 text-sm font-medium">
            Sign out on every device
          </button>
        </form>
      </div>
    </>
  );
}
