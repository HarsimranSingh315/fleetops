"use client";

import { useEffect, useRef, useState } from "react";

/**
 * PB-02: the header's organization and profile controls. Wide screens show them in the header as before. At 760 px
 * and below they fold behind one button that names the organization (its full name is the button's accessible
 * name), so the header stays two short rows. Esc or a click outside closes the menu and focus returns to the button.
 */
export function AccountMenu({ organization, children }: { organization: string | null; children: React.ReactNode }) {
  const [open, setOpen] = useState(false);
  const root = useRef<HTMLDivElement>(null);
  const button = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    if (!open) return;
    const onKey = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        setOpen(false);
        button.current?.focus();
      }
    };
    const onClick = (event: MouseEvent) => {
      if (root.current && !root.current.contains(event.target as Node)) setOpen(false);
    };
    document.addEventListener("keydown", onKey);
    document.addEventListener("click", onClick);
    return () => {
      document.removeEventListener("keydown", onKey);
      document.removeEventListener("click", onClick);
    };
  }, [open]);
  // Not "Organization …": that word labels the switch's own select, and the two must not be confused.
  const label = organization ? `Account menu, ${organization}` : "Account menu";
  return (
    <div className="app-user" data-open={open ? "true" : "false"} ref={root}>
      <button
        ref={button}
        type="button"
        className="account-toggle"
        aria-expanded={open}
        aria-controls="account-menu"
        aria-label={label}
        onClick={() => setOpen((value) => !value)}
        data-testid="account-toggle"
      >
        <span className="account-toggle-name">{organization ?? "Account"}</span>
        <svg viewBox="0 0 16 16" aria-hidden="true" focusable="false" width="14" height="14">
          <path d="m3 6 5 5 5-5" fill="none" stroke="currentColor" strokeWidth="1.8" />
        </svg>
      </button>
      <div id="account-menu" className="account-menu">
        {children}
      </div>
    </div>
  );
}
