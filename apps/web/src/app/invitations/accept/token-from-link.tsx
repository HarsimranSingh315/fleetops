"use client";

import { useEffect, useState } from "react";

/**
 * Reads the invitation token from the link's fragment (#token=...), which never reaches any server, and
 * hands it to this website once (ID-3b). Then reloads without the fragment, so the token leaves the
 * address bar and the browser history.
 */
export function TokenFromLink() {
  const [state, setState] = useState<"working" | "missing" | "failed">("working");
  useEffect(() => {
    const token = new URLSearchParams(window.location.hash.slice(1)).get("token");
    if (!token) {
      void Promise.resolve().then(() => setState("missing"));
      return;
    }
    fetch("/api/session/invitations/open", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ token }),
      credentials: "same-origin",
    })
      .then((response) => {
        if (!response.ok) throw new Error("refused");
        window.location.replace("/invitations/accept");
      })
      .catch(() => setState("failed"));
  }, []);
  if (state === "working") {
    return <p role="status">Opening your invitation…</p>;
  }
  return (
    <p role="alert" data-testid="invitation-problem">
      {state === "missing"
        ? "This page needs the link from your invitation email. Open that link again."
        : "This invitation link doesn't look right. Open the link from your email again, or ask for a new invitation."}
    </p>
  );
}
