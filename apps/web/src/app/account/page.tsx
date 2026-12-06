import { randomUUID } from "node:crypto";

import { redirect } from "next/navigation";

import { getAuth, fleetopsOf } from "@/lib/auth";
import { callApi, NotSignedIn, type Me } from "@/lib/fleetops-api";
import { messageFor, pendingInvitationToken } from "@/lib/invitations";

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

const NOTICES: Record<string, string> = {
  invited: "Invitation sent. It works once and expires in 7 days.",
  revoked: "Invitation revoked.",
  joined: "You joined the organization. It's now selected.",
};

type Invitation = { id: string; email: string; roles: string[]; status: string; expiresAt: string; invitedBy: string | null };

const button = "rounded border border-rule px-3 py-1 text-sm font-medium";

export default async function AccountPage({
  searchParams,
}: {
  searchParams: Promise<{ error?: string; inviteError?: string; invited?: string; revoked?: string; joined?: string }>;
}) {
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
  const params = await searchParams;
  const { error } = params;
  const notice = (["invited", "revoked", "joined"] as const).find((key) => params[key] === "1");
  const selected = fleetopsOf(session).organizationId ?? null;
  const pendingInvitation = (await pendingInvitationToken()) !== null;

  let result;
  let invitations: Invitation[] | null = null;
  let mayGrantOwner = false;
  let selectedSuspended = false;
  try {
    result = await callApi<Me>("/api/v1/me", { organizationId: null });
    const current = result.kind === "ok" ? result.data.memberships.find((m) => m.organizationId === selected) : undefined;
    const roles = current?.roles ?? [];
    // A suspended organization is read only (PLT-05): no invite form there.
    selectedSuspended = current?.organizationStatus === "suspended";
    if (!selectedSuspended && (roles.includes("owner") || roles.includes("admin"))) {
      mayGrantOwner = roles.includes("owner");
      const list = await callApi<Invitation[]>("/api/v1/invitations");
      invitations = list.kind === "ok" ? list.data.filter((i) => i.status === "pending") : [];
    }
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

      {notice ? (
        <p role="status" data-testid="account-notice" className="mt-4 rounded border border-rule px-3 py-2">
          {NOTICES[notice]}
        </p>
      ) : null}
      {params.inviteError ? (
        <p role="alert" data-testid="invite-error" className="mt-4 rounded border border-bad px-3 py-2 text-bad">
          {messageFor(params.inviteError)}
        </p>
      ) : null}
      {pendingInvitation ? (
        <p className="mt-4 rounded border border-rule px-3 py-2" data-testid="pending-invitation">
          You have an invitation waiting.{" "}
          <a href="/invitations/accept" className="font-medium underline">
            Continue with your invitation
          </a>
        </p>
      ) : null}

      {selectedSuspended ? (
        <p role="status" data-testid="suspended-banner" className="mt-4 rounded border border-bad px-3 py-2 text-bad">
          This organization is suspended. You can sign in and view, but not change anything. Contact FleetOps.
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
                    {m.organizationStatus === "suspended" ? (
                      <p className="text-sm font-medium text-bad" data-testid="organization-suspended">
                        Suspended: you can view, but not change anything.
                      </p>
                    ) : null}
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

          {invitations !== null ? (
            <section className="mt-10 max-w-xl" aria-labelledby="invite-heading">
              <h2 id="invite-heading" className="text-lg font-semibold">
                Invite someone
              </h2>
              <form method="post" action="/api/session/invitations/create" className="mt-3 flex flex-wrap items-end gap-3">
                {/* FND-11 (CR-14): one key per form shown, so a double-click or a resubmitted form is one invitation. */}
                <input type="hidden" name="idempotencyKey" value={randomUUID()} />
                <label className="flex flex-col text-sm">
                  Email
                  <input name="email" type="email" required maxLength={320} autoComplete="off"
                    className="mt-1 rounded border border-rule bg-surface px-2 py-1" />
                </label>
                <label className="flex flex-col text-sm">
                  Role
                  <select name="role" defaultValue="dispatcher" className="mt-1 rounded border border-rule bg-surface px-2 py-1">
                    {["dispatcher", "support", "accounting", "manager", "admin", ...(mayGrantOwner ? ["owner"] : [])].map((role) => (
                      <option key={role} value={role}>
                        {ROLE_NAMES[role]}
                      </option>
                    ))}
                  </select>
                </label>
                <button type="submit" className={button}>
                  Send invitation
                </button>
              </form>
              <h3 className="mt-6 font-semibold">Open invitations</h3>
              {invitations.length === 0 ? (
                <p className="mt-2 text-muted" data-testid="no-open-invitations">
                  None.
                </p>
              ) : (
                <ul className="mt-2 divide-y divide-rule rounded-md border border-rule bg-surface" data-testid="open-invitations">
                  {invitations.map((i) => (
                    <li key={i.id} className="flex items-center justify-between px-4 py-3">
                      <div>
                        <p className="font-medium">{i.email}</p>
                        <p className="text-sm text-muted">
                          {i.roles.map((r) => ROLE_NAMES[r] ?? r).join(", ")} · expires {new Date(i.expiresAt).toUTCString()}
                        </p>
                      </div>
                      <form method="post" action="/api/session/invitations/revoke">
                        <input type="hidden" name="invitationId" value={i.id} />
                        <button type="submit" className={button}>
                          Revoke
                        </button>
                      </form>
                    </li>
                  ))}
                </ul>
              )}
            </section>
          ) : null}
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
