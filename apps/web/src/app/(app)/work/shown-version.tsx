"use client";

import { useState } from "react";

/**
 * The version a form was opened with, sent with it. The page can update in place (after an upload) while someone is
 * typing: the typed values stay, so the version must stay too. Otherwise the form would carry the newest version and
 * silently undo a change its person never saw. The API refuses the older version (stale-version), and the refused form
 * comes back beside the latest one. An older version than the one opened is ignored: going back can show a kept page.
 */
export function ShownVersion({ version, what }: { version: number; what: "charge" | "problem" }) {
  const [opened] = useState(version);
  return (
    <>
      <input type="hidden" name="expectedVersion" value={opened} />
      {version > opened ? (
        <p role="alert" className="work-banner" data-tone="bad" data-testid="form-version-changed">
          Someone changed this {what} while this page was open. The latest version is shown above. If you send this form,
          nothing is saved yet: it comes back so you can check it against the latest version first.
        </p>
      ) : null}
    </>
  );
}

/** The same for the order's commercial terms version a change or revision is entered against. */
export function ShownTerms({ version }: { version: number }) {
  const [opened] = useState(version);
  return (
    <>
      <input type="hidden" name="termsVersion" value={opened} />
      {version > opened ? (
        <p role="alert" className="work-banner" data-tone="bad" data-testid="form-terms-changed">
          The order&apos;s commercial terms changed while this page was open: version {opened} is now version {version}. If you send
          this form, nothing is saved yet: it comes back so you can review it against the new terms first.
        </p>
      ) : null}
      <p className="text-sm text-muted" data-testid="charge-terms-version">
        Entered against the order&apos;s commercial terms version {opened}. If the terms change before you save, FleetOps asks you to
        review them first.
      </p>
    </>
  );
}
