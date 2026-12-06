import { NextResponse } from "next/server";

import { isSameOriginPost } from "@/lib/csrf";
import { invitationTokenAction } from "@/lib/fleetops-api";
import { pendingInvitationToken } from "@/lib/invitations";

/**
 * "Set up my login" (ID-3b). Only now, on the person's click, does the API create their login and a
 * one-time set-password link (valid 1 hour), so a scanner that opened the email's link can't use it up.
 */
export async function POST(request: Request) {
  if (!isSameOriginPost(request)) {
    return new NextResponse("Forbidden", { status: 403 });
  }
  const back = (query: string) =>
    NextResponse.redirect(new URL(`/invitations/accept?${query}`, process.env.APP_BASE_URL), 303);
  const token = await pendingInvitationToken();
  if (!token) {
    return back("error=invitation-not-valid");
  }
  const result = await invitationTokenAction<{ next: string; setPasswordUrl: string | null }>("login-setup", token);
  if (!result.ok) {
    return back(`error=${encodeURIComponent(result.code)}`);
  }
  if (result.data?.next === "set-password" && result.data.setPasswordUrl?.startsWith("https://")) {
    return NextResponse.redirect(result.data.setPasswordUrl, 303);
  }
  return back("existing=1");
}
