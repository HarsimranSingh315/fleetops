"use client";

import { useState } from "react";

import {
  CHARGE_TYPES,
  DOCUMENT_TYPES,
  documentLabel,
  evidenceChoices,
  EVIDENCE_TYPES,
  type KeptNewCharge,
  type LoadDocument,
  PERIOD_TYPES,
  STOP_TYPES,
} from "@/lib/charges";

export type StopChoice = { stopId: string; label: string; period: string | null };

/**
 * The fields of a new charge. The charge type decides what else is asked: a stop for detention, layover, lumper and
 * extra stop; the stop's recorded period for detention and layover; and only documents that fit the type as
 * evidence (a lumper charge only a lumper receipt). The API checks all of it again.
 */
export function NewChargeFields({
  currency,
  stops,
  documents,
  kept,
}: {
  currency: string;
  stops: StopChoice[];
  documents: LoadDocument[];
  kept: KeptNewCharge | null;
}) {
  const [type, setType] = useState(kept?.type && kept.type in CHARGE_TYPES ? kept.type : "");
  const [stopId, setStopId] = useState(kept?.stopId ?? "");
  const choices = type ? evidenceChoices(type, documents) : [];
  const needs = EVIDENCE_TYPES[type];
  const stop = stops.find((s) => s.stopId === stopId);
  return (
    <div className="new-charge-fields">
      <label className="field-label" htmlFor="new-type">
        Charge type
      </label>
      <select id="new-type" name="type" required className="field" value={type} onChange={(e) => setType(e.target.value)}>
        <option value="">Choose…</option>
        {Object.entries(CHARGE_TYPES).map(([value, label]) => (
          <option key={value} value={value}>
            {label}
          </option>
        ))}
      </select>

      <div className="amount-fields">
        <label className="field-label" htmlFor="new-quantity">
          Quantity
        </label>
        <input
          id="new-quantity"
          name="quantity"
          inputMode="decimal"
          required
          pattern="\d{1,9}(\.\d{1,3})?"
          className="field"
          defaultValue={kept?.quantity ?? "1"}
        />
        <label className="field-label" htmlFor="new-unit">
          Unit amount ({currency}, dot for decimals)
        </label>
        <input
          id="new-unit"
          name="unitAmount"
          inputMode="decimal"
          required
          pattern="\d{1,12}(\.\d{1,2})?"
          className="field"
          defaultValue={kept?.unitAmount ?? ""}
        />
      </div>
      <p className="text-sm text-muted">
        Entered in {currency}, the order&apos;s billing currency. FleetOps calculates the amount (quantity × unit amount); it
        isn&apos;t typed.
      </p>
      <input type="hidden" name="currency" value={currency} />

      <label className="check-line">
        <input type="checkbox" name="taxable" value="yes" defaultChecked={kept?.taxable ?? false} /> Taxable
      </label>

      <label className="field-label" htmlFor="new-description">
        Description <span className="text-muted">{type === "other" ? "(required for Other)" : "(optional)"}</span>
      </label>
      <input
        id="new-description"
        name="description"
        maxLength={300}
        required={type === "other"}
        className="field"
        defaultValue={kept?.description ?? ""}
      />

      <fieldset className="evidence-box mt-3" data-testid="new-charge-evidence">
        <legend className="font-semibold">Evidence</legend>
        {STOP_TYPES.includes(type) ? (
          <>
            <label className="field-label" htmlFor="new-stop">
              Stop <span className="text-muted">(optional)</span>
            </label>
            <select id="new-stop" name="stopId" className="field" value={stopId} onChange={(e) => setStopId(e.target.value)}>
              <option value="">No stop</option>
              {stops.map((s) => (
                <option key={s.stopId} value={s.stopId}>
                  {s.label}
                </option>
              ))}
            </select>
            {PERIOD_TYPES.includes(type) && stop ? (
              stop.period ? (
                <label className="check-line">
                  <input type="checkbox" name="stopPeriod" value="yes" defaultChecked={kept?.stopPeriod ?? true} /> Use the recorded
                  time at this stop as the period: {stop.period}
                </label>
              ) : (
                <p className="text-sm text-muted" data-testid="new-charge-no-period">
                  No arrival and departure are recorded at this stop yet, so there is no period to attach.
                </p>
              )
            ) : null}
          </>
        ) : null}

        <label className="field-label" htmlFor="new-reference">
          Reference <span className="text-muted">(optional, e.g. a receipt or ticket number)</span>
        </label>
        <input id="new-reference" name="reference" maxLength={120} className="field" defaultValue={kept?.reference ?? ""} />

        <label className="field-label" htmlFor="new-document">
          Document already on this load{" "}
          <span className="text-muted">{type === "other" ? "(required for Other)" : "(optional)"}</span>
        </label>
        <select
          // A new set of fitting documents per type: remount so a kept or just-uploaded document is chosen when it fits.
          key={type}
          id="new-document"
          name="documentId"
          className="field"
          required={type === "other"}
          defaultValue={kept?.documentId && choices.some((d) => d.documentId === kept.documentId) ? kept.documentId : ""}
        >
          <option value="">No document</option>
          {choices.map((d) => (
            <option key={d.documentId} value={d.documentId}>
              {documentLabel(d)}
            </option>
          ))}
        </select>
        {type && needs && choices.length === 0 ? (
          <p className="text-sm" data-testid="new-charge-no-document">
            This load has no {needs.map((n) => (DOCUMENT_TYPES[n] ?? n).toLowerCase()).join(" or ")} yet. Only that kind of
            document can be evidence for this charge.
          </p>
        ) : null}
        {type && needs && choices.length > 0 ? (
          <p className="text-sm text-muted">
            Only {needs.map((n) => (DOCUMENT_TYPES[n] ?? n).toLowerCase()).join(" or ")} documents are offered for this charge.
          </p>
        ) : null}
      </fieldset>
    </div>
  );
}
