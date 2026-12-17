"use client";

import { useEffect, useSyncExternalStore } from "react";
import { useFormStatus } from "react-dom";

/** Moves keyboard focus to the element with this id once, when it appears (the opened panel or form). */
export function FocusOnMount({ targetId }: { targetId: string }) {
  useEffect(() => {
    document.getElementById(targetId)?.focus();
  }, [targetId]);
  return null;
}

/** A submit button that says it is saving and can't be pressed twice while the form is being sent. */
export function SubmitButton({ children, pending, className }: { children: React.ReactNode; pending: string; className: string }) {
  const status = useFormStatus();
  return (
    <button type="submit" className={className} disabled={status.pending} aria-disabled={status.pending}>
      {status.pending ? pending : children}
    </button>
  );
}

function subscribeToNetwork(onChange: () => void) {
  window.addEventListener("online", onChange);
  window.addEventListener("offline", onChange);
  return () => {
    window.removeEventListener("online", onChange);
    window.removeEventListener("offline", onChange);
  };
}

/** Tells the person when the browser is offline: nothing can be saved until it is back. */
export function OfflineNotice() {
  const offline = useSyncExternalStore(
    subscribeToNetwork,
    () => !navigator.onLine,
    () => false,
  );
  return (
    <p role="status" className="work-banner" data-tone="bad" hidden={!offline} data-testid="offline-notice">
      You&apos;re offline. You can read this list, but nothing can be saved until you&apos;re back online.
    </p>
  );
}
