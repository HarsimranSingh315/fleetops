import { getAuth } from "@/lib/auth";
import { invitationTokenAction } from "@/lib/fleetops-api";
import { messageFor, pendingInvitationToken, type OpenInvitation } from "@/lib/invitations";

import { TokenFromLink } from "./token-from-link";

// Personal data and a secret in a cookie: never cached.
export const dynamic = "force-dynamic";

const button = "rounded border border-rule px-3 py-1.5 text-sm font-medium";

/**
 * Accepting an invitation (ID-3b, PLT-04). Works before the person has a login: they can sign in with an
 * existing one, or set one up. Setting up creates the Auth0 login and a one-time password link only on
 * that click (#17, step 0).
 */
export default async function AcceptInvitationPage({
  searchParams,
}: {
  searchParams: Promise<{ error?: string; existing?: string }>;
}) {
  const { error, existing } = await searchParams;
  const token = await pendingInvitationToken();
  if (!token) {
    return (
      <>
        <h1 className="text-2xl font-semibold tracking-tight">Invitation</h1>
        <div className="mt-4 max-w-prose">
          {error ? (
            <p role="alert" data-testid="invitation-problem">{messageFor(error)}</p>
          ) : (
            <TokenFromLink />
          )}
        </div>
      </>
    );
  }

  const lookup = await invitationTokenAction<OpenInvitation>("lookup", token);
  const auth = getAuth();
  const session = auth ? await auth.client.getSession() : null;

  return (
    <>
      <h1 className="text-2xl font-semibold tracking-tight">Invitation</h1>
      {error ? (
        <p role="alert" data-testid="invitation-problem" className="mt-4 max-w-prose rounded border border-bad px-3 py-2 text-bad">
          {messageFor(error)}
        </p>
      ) : null}
      {!lookup.ok || !lookup.data ? (
        <div className="mt-4 max-w-prose">
          <p role="alert" data-testid="invitation-not-valid">
            {messageFor(lookup.ok ? "unavailable" : lookup.code)}
          </p>
          <form method="post" action="/api/session/invitations/dismiss" className="mt-4">
            <button type="submit" className={button}>
              Close
            </button>
          </form>
        </div>
      ) : (
        <div className="mt-4 max-w-prose">
          <p>
            You&apos;re invited to join <strong data-testid="invitation-organization">{lookup.data.organizationName}</strong>{" "}
            on FleetOps as <span data-testid="invitation-email">{lookup.data.email}</span>.
          </p>
          {session && session.user.email && session.user.email.toLowerCase() !== lookup.data.email.toLowerCase() ? (
            // Signed in as someone else: accepting would be refused anyway, so don't offer it (#17 follow-up).
            <div className="mt-4" data-testid="invitation-other-person">
              <p>
                You&apos;re signed in as {session.user.email}. This invitation is for {lookup.data.email}, so only they
                can accept it.
              </p>
              <p className="mt-3">
                Sign out, then open this page again and sign in as {lookup.data.email}. The invitation stays remembered on
                this browser for one hour.
              </p>
              <a href="/auth/logout" className={`${button} mt-4 inline-block`}>
                Sign out
              </a>
            </div>
          ) : session ? (
            <form method="post" action="/api/session/invitations/accept" className="mt-4">
              <button type="submit" className={button}>
                Accept invitation
              </button>
            </form>
          ) : (
            <>
              {existing ? (
                <p className="mt-3" role="status">
                  {lookup.data.email} already has a login. Sign in with it to accept.
                </p>
              ) : null}
              <div className="mt-4 flex flex-wrap gap-3">
                <a href="/auth/login?returnTo=/invitations/accept" className={button}>
                  I have a login: sign in
                </a>
                {existing ? null : (
                  <form method="post" action="/api/session/invitations/setup">
                    <button type="submit" className={button}>
                      Set up my login
                    </button>
                  </form>
                )}
              </div>
              <p className="mt-4 text-sm text-muted">
                &ldquo;Set up my login&rdquo; takes you to a page where you choose a password. Then come back here and
                sign in. This invitation is remembered on this browser for one hour.
              </p>
            </>
          )}
        </div>
      )}
    </>
  );
}
