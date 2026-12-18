"use client";

import { useEffect, useState, useSyncExternalStore } from "react";
import { useFormStatus } from "react-dom";

/** Moves keyboard focus to the element with this id once, when it appears (the opened panel or form). */
export function FocusOnMount({ targetId }: { targetId: string }) {
  useEffect(() => {
    document.getElementById(targetId)?.focus();
  }, [targetId]);
  return null;
}

/** A submit button that says it is saving and can't be pressed twice while the form is being sent. */
export function SubmitButton({
  children,
  pending,
  className,
  name,
  value,
}: {
  children: React.ReactNode;
  pending: string;
  className: string;
  name?: string;
  value?: string;
}) {
  const status = useFormStatus();
  return (
    <button type="submit" className={className} disabled={status.pending} aria-disabled={status.pending} name={name} value={value}>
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

/**
 * PB-02 corrections: at 760 px and below the advanced filters fold behind one button that says how many are active;
 * search stays visible. Wider screens always show them (the button is hidden there).
 */
export function FilterDrawer({ active, children }: { active: number; children: React.ReactNode }) {
  const [open, setOpen] = useState(false);
  return (
    <>
      <button
        type="button"
        className="button-secondary filters-toggle"
        aria-expanded={open}
        aria-controls="work-filters"
        onClick={() => setOpen((value) => !value)}
        data-testid="filters-toggle"
      >
        Filters{active > 0 ? ` (${active} active)` : ""}
      </button>
      <div id="work-filters" className="filters-more" data-open={open ? "true" : "false"} role="group" aria-label="More filters">
        {children}
      </div>
    </>
  );
}
