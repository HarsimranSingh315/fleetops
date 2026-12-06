import Link from "next/link";

import { getAuth } from "@/lib/auth";

/** Pages anyone can open: system status and invitation acceptance. Unchanged from before FND-18. */
export default async function PublicLayout({ children }: Readonly<{ children: React.ReactNode }>) {
  const auth = getAuth();
  const session = auth ? await auth.client.getSession() : null;
  return (
    <>
      <header className="border-b border-rule bg-surface">
        <div className="mx-auto flex max-w-5xl items-center justify-between px-4 py-3 sm:px-8">
          <span className="text-lg font-semibold tracking-tight text-brand">FleetOps</span>
          <nav aria-label="Main">
            <ul className="flex gap-6 text-sm">
              <li>
                <Link href="/" className="font-medium text-ink underline underline-offset-4">
                  System status
                </Link>
              </li>
              {auth ? (
                session ? (
                  <>
                    <li>
                      <Link href="/dispatch" className="font-medium text-ink underline underline-offset-4">
                        Open FleetOps
                      </Link>
                    </li>
                    <li>
                      <a href="/auth/logout" className="font-medium text-ink underline underline-offset-4">
                        Sign out
                      </a>
                    </li>
                  </>
                ) : (
                  <li>
                    <a href="/auth/login?returnTo=/account" className="font-medium text-ink underline underline-offset-4">
                      Sign in
                    </a>
                  </li>
                )
              ) : null}
            </ul>
          </nav>
        </div>
      </header>
      <main id="main" tabIndex={-1} className="mx-auto max-w-5xl px-4 py-10 sm:px-8">
        {children}
      </main>
      <footer className="mx-auto max-w-5xl px-4 pb-10 text-xs text-muted sm:px-8">
        FleetOps is a working name. Synthetic data only, no customer data.
      </footer>
    </>
  );
}
