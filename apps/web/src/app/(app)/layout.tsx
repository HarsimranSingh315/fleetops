import { fleetopsOf, getAuth } from "@/lib/auth";
import { NotSignedIn } from "@/lib/fleetops-api";
import { getMe } from "@/lib/me";
import { mainNavigation } from "@/lib/navigation";

import { AccountMenu } from "./account-menu";
import { NavLink } from "./nav-link";

// Personal data: never cached.
export const dynamic = "force-dynamic";

/**
 * The signed-in app shell (FND-18, UX-03, UX-09, PB-01): the Dispatch Desk's navy header with the main navigation,
 * the selected organization and the person, and the page in <main>. At 760 px and below the navigation moves to
 * its own scrolling row. Links follow the membership's permissions (hidden, never authorized, here). Each page
 * still checks sign-in itself and redirects; when nobody is signed in the shell shows no navigation.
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
  const navigation = mainNavigation(selected ? selected.permissions : null);

  return (
    <div className="flex min-h-screen flex-col">
      <header className="app-header">
        <span className="app-logo">
          <svg viewBox="0 0 36 34" aria-hidden="true" focusable="false">
            <path fill="#69e5ba" d="M9 3h27l-4 7H6zm-4 11h22l-4 7H2zM2 25h12l-4 7H0z" />
          </svg>
          FleetOps
        </span>
        {session ? (
          <nav aria-label="Main" className="app-nav">
            <ul>
              {navigation.map((item) => (
                <li key={item.href}>
                  <NavLink href={item.href}>{item.label}</NavLink>
                </li>
              ))}
            </ul>
          </nav>
        ) : null}
        {session ? (
          <AccountMenu organization={selected?.organizationName ?? null}>
            <div className="flex flex-wrap items-center gap-2" data-testid="shell-organization">
              {memberships.length > 1 || (memberships.length === 1 && !selected) ? (
                <form method="post" action="/api/session/organization" className="flex flex-wrap items-center gap-2">
                  <label htmlFor="shell-organization-select">Organization</label>
                  <select
                    id="shell-organization-select"
                    name="organizationId"
                    defaultValue={selected?.organizationId ?? ""}
                    required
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
                  <span>Organization</span>
                  <span className="org-name font-semibold">{selected.organizationName}</span>
                </>
              ) : null}
            </div>
            {me ? (
              <span data-testid="shell-person" className="person">
                {me.displayName}
              </span>
            ) : null}
            <a href="/auth/logout" className="font-medium underline underline-offset-4">
              Sign out
            </a>
          </AccountMenu>
        ) : null}
      </header>
      <main id="main" tabIndex={-1} className="app-main w-full min-w-0 flex-1">
        {children}
      </main>
    </div>
  );
}
