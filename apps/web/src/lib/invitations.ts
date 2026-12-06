import "server-only";

import { cookies } from "next/headers";
import type { NextResponse } from "next/server";

/**
 * The invitation someone opened but hasn't accepted yet (ID-3b, #17). The token arrives in the link's
 * fragment, which only the browser sees; the accept page hands it to the server once, and it is kept here
 * for one hour, so it survives signing in or setting a password. HttpOnly (no script can read it), Secure,
 * SameSite=Lax, and cleared once the invitation is accepted or dismissed.
 */
export const INVITATION_COOKIE = "__fleetops_invitation";
const TOKEN = /^[A-Za-z0-9_-]{43}$/;

export function looksLikeToken(value: unknown): value is string {
  return typeof value === "string" && TOKEN.test(value);
}

export async function pendingInvitationToken(): Promise<string | null> {
  const value = (await cookies()).get(INVITATION_COOKIE)?.value;
  return looksLikeToken(value) ? value : null;
}

export function rememberInvitation(response: NextResponse, token: string): void {
  response.cookies.set(INVITATION_COOKIE, token, {
    httpOnly: true,
    secure: true,
    sameSite: "lax",
    path: "/",
    maxAge: 60 * 60,
  });
}

export function forgetInvitation(response: NextResponse): void {
  response.cookies.set(INVITATION_COOKIE, "", { httpOnly: true, secure: true, sameSite: "lax", path: "/", maxAge: 0 });
}

export type OpenInvitation = { organizationName: string; email: string; expiresAt: string };

/** What each refusal means for the person (API problem codes). */
export const INVITATION_MESSAGES: Record<string, string> = {
  "invitation-not-valid": "This invitation can't be used. It may have expired or been used already. Ask for a new one.",
  "email-not-verified": "Your email address isn't verified yet. Verify it, then open the invitation again.",
  "email-in-use": "This email address already belongs to another FleetOps account. Ask your administrator.",
  "login-setup-unavailable": "A login can't be set up right now. If you already have a FleetOps login, sign in instead.",
  "identity-unavailable": "Your email address can't be checked right now. Try again in a minute.",
  "already-member": "That person is already a member.",
  "not-allowed": "You can't invite people with that role in this organization.",
  "invalid-request": "Check the email address and role.",
  "delivery-unavailable": "The invitation couldn't be sent right now. Try again later.",
  "organization-required": "Select an organization first.",
  unavailable: "FleetOps can't be reached right now. Try again in a minute.",
};

export function messageFor(code: string | undefined): string | null {
  if (!code) return null;
  return INVITATION_MESSAGES[code] ?? "Something went wrong. Try again.";
}
