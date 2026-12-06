import { fleetopsOf, getAuth } from "@/lib/auth";
import { NotSignedIn } from "@/lib/fleetops-api";
import { getMe } from "@/lib/me";

import { NavLink } from "./nav-link";

// Personal data: never cached.
export const dynamic = "force-dynamic";

/**
 * The signed-in app shell (FND-18, UX-03, UX-09): a top bar with the selected organization and the person,
 * a left navigation, and the page in <main>. Desktop first; below 1024 px the navigation sits above the page.
 * Each page still checks sign-in itself and redirects; when nobody is signed in the shell shows no bar.
 */
export default async function AppLayout({ children }: Readonly<{ children: React.ReactNode }>) {
  const auth = getAuth();
  const session = auth ? await auth.client.getSession() : null;
  let me = null;
  if (auth && session) {
    try {
      const result = await getMe();
      me = result.kind === "ok" ? result.data : null;
    } catch (error) {
      if (!(error instanceof NotSignedIn)) throw error;
    }
  }
  const selectedId = session ? (fleetopsOf(session).organizationId ?? null) : null;
  const memberships = me?.memberships ?? [];
  const selected = memberships.find((m) => m.organizationId === selectedId);

  return (
    <div className="flex min-h-screen flex-col">
      <header className="border-b border-rule bg-surface">
        <div className="flex flex-wrap items-center gap-x-6 gap-y-2 px-4 py-2 lg:px-6">
          <span className="text-lg font-semibold tracking-tight text-brand">FleetOps</span>
          {session ? (
            <>
              <div className="flex items-center gap-2 text-sm" data-testid="shell-organization">
                {memberships.length > 1 || (memberships.length === 1 && !selected) ? (
                  <form method="post" action="/api/session/organization" className="flex items-center gap-2">
                    <label htmlFor="shell-organization-select" className="text-muted">
                      Organization
                    </label>
                    <select
                      id="shell-organization-select"
                      name="organizationId"
                      defaultValue={selected?.organizationId ?? ""}
                      required
                      className="rounded border border-rule bg-surface px-2 py-1"
                    >
                      {!selected ? (
                        <option value="" disabled>
                          Choose one
                        </option>
                      ) : null}
                      {memberships.map((m) => (
                        <option key={m.organizationId} value={m.organizationId}>
                          {m.organizationName}
                          {m.organizationStatus === "suspended" ? " (suspended)" : ""}
                        </option>
                      ))}
                    </select>
                    <input type="hidden" name="returnTo" value="/dispatch" />
                    <button type="submit" className="button-secondary">
                      Change organization
                    </button>
                  </form>
                ) : selected ? (
                  <>
                    <span className="text-muted">Organization</span>
                    <span className="font-medium">{selected.organizationName}</span>
                  </>
                ) : null}
              </div>
              <div className="ml-auto flex items-center gap-4 text-sm">
                {me ? (
                  <span data-testid="shell-person" className="text-muted">
                    {me.displayName}
                  </span>
                ) : null}
                <a href="/auth/logout" className="font-medium underline underline-offset-4">
                  Sign out
                </a>
              </div>
            </>
          ) : null}
        </div>
      </header>
      <div className="flex flex-1 flex-col lg:flex-row">
        {session ? (
          <nav aria-label="Main" className="border-b border-rule bg-paper lg:w-56 lg:shrink-0 lg:border-b-0 lg:border-r">
            <ul className="flex gap-1 p-2 lg:flex-col lg:p-3">
              <li>
                <NavLink href="/dispatch">Dispatch board</NavLink>
              </li>
              <li>
                <NavLink href="/account">Account</NavLink>
              </li>
            </ul>
          </nav>
        ) : null}
        <main id="main" tabIndex={-1} className="min-w-0 flex-1 px-4 py-6 lg:px-8">
          {children}
        </main>
      </div>
    </div>
  );
}
