import { randomUUID } from "node:crypto";

import {
  chargeErrorMessage,
  chargeStatus,
  chargeTypeName,
  type ChargeView,
  type KeptNewCharge,
  type LoadDocument,
} from "@/lib/charges";
import { moneyText } from "@/lib/work";

import { SubmitButton } from "../../work/client";
import { ChooseOnArrival } from "../../documents/choose-on-arrival";
import { NewChargeFields, type StopChoice } from "./new-charge-fields";

/**
 * PB-02b.1 charge management: enter a new charge on the load's charge page (charges.propose; the API decides
 * again). Entered against the order's current terms version and in its billing currency, so a change of terms
 * meanwhile is refused instead of adopted. A possible duplicate is shown with the charges it matches; the person may
 * confirm it with a reason, which the API keeps with the charge.
 */
export function NewCharge({
  loadId,
  shown,
  termsVersion,
  currency,
  stops,
  documents,
  error,
  duplicates,
  kept,
  keptToken = null,
  preselectDocumentId = null,
}: {
  loadId: string;
  shown: number;
  termsVersion: number | null;
  currency: string | null;
  stops: StopChoice[];
  documents: LoadDocument[];
  error: string | null;
  duplicates: ChargeView[];
  kept: KeptNewCharge | null;
  /** Names the refusal whose values fill the form, so a successful retry clears them. */
  keptToken?: string | null;
  /** A document just uploaded on this page: chosen as evidence when it fits the charge type. */
  preselectDocumentId?: string | null;
}) {
  return (
    <section id="new-charge" aria-labelledby="new-charge-title" className="sheet charges-page mb-4" data-testid="new-charge">
      <details open={error !== null || preselectDocumentId !== null}>
        <summary>
          <h2 id="new-charge-title" className="inline text-base font-semibold">
            Add a charge
          </h2>
        </summary>
        {termsVersion === null || currency === null ? (
          <p className="mt-3 text-sm" role="status" data-testid="new-charge-no-terms">
            {chargeErrorMessage("terms-missing")}
          </p>
        ) : (
          <form method="post" action="/api/session/charges/propose" className="charge-form-body mt-3">
            <input type="hidden" name="loadId" value={loadId} />
            <input type="hidden" name="idempotencyKey" value={randomUUID()} />
            <input type="hidden" name="termsVersion" value={termsVersion} />
            <input type="hidden" name="shown" value={shown} />
            {keptToken ? <input type="hidden" name="kept" value={keptToken} /> : null}
            {error ? (
              <p role="alert" className="work-banner" data-tone="bad" data-testid="new-charge-error">
                {chargeErrorMessage(error)}
              </p>
            ) : null}
            {error === "possible-duplicate" ? (
              <div className="evidence-box" data-testid="new-charge-duplicates">
                <p className="font-semibold">{duplicates.length === 1 ? "It matches this charge:" : "It matches these charges:"}</p>
                {duplicates.length > 0 ? (
                  <ul className="evidence">
                    {duplicates.map((d) => (
                      <li key={d.id}>
                        {chargeTypeName(d.type)}, {moneyText(d.amount, d.currency)}, {chargeStatus(d.status).label.toLowerCase()}
                        {d.externalReference ? `, reference ${d.externalReference}` : ""}
                      </li>
                    ))}
                  </ul>
                ) : (
                  <p className="text-sm">The matching charge is listed below.</p>
                )}
                <label className="check-line">
                  <input type="checkbox" name="confirmDuplicate" value="yes" required /> This is a separate charge. Enter it anyway.
                </label>
                <label className="field-label" htmlFor="new-duplicate-reason">
                  Why it isn&apos;t a duplicate <span className="text-muted">(required, up to 300 characters)</span>
                </label>
                <textarea
                  id="new-duplicate-reason"
                  name="duplicateReason"
                  required
                  maxLength={300}
                  rows={2}
                  className="field"
                  defaultValue={kept?.duplicateReason ?? ""}
                />
              </div>
            ) : null}
            <NewChargeFields
              currency={currency}
              stops={stops}
              documents={documents}
              kept={kept ?? (preselectDocumentId ? { documentId: preselectDocumentId } : null)}
            />
            {/* The page updates in place after an upload: what was typed stays; the new document is chosen if none is. */}
            <ChooseOnArrival selectId="new-document" documentId={preselectDocumentId} />
            <p className="text-sm text-muted" data-testid="new-charge-terms">
              Entered against the order&apos;s commercial terms version {termsVersion}. It then waits for approval.
            </p>
            <div className="actions">
              <SubmitButton className="button-primary" pending="Entering…">
                Enter charge
              </SubmitButton>
            </div>
          </form>
        )}
      </details>
    </section>
  );
}
