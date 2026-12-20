import "server-only";

import {
  type ChargeDetail,
  type ChargeHistoryEntry,
  type ChargeTotal,
  type ChargeView,
  type LoadCharges,
  orderCharges,
} from "@/lib/charges";
import { callApi } from "@/lib/fleetops-api";

export type ChargeData = {
  list: ChargeView[];
  total: number;
  history: Map<string, ChargeHistoryEntry[]>;
  totals: ChargeTotal[];
  /** The order's current commercial terms version as this person may read it (customers.view), or null. */
  termsVersion: number | null;
  /** The billing currency of those terms (a new charge is entered in it), or null. */
  termsCurrency: string | null;
  /** Every charge on the load as listed (no detail reads), e.g. to show which ones a possible duplicate matches. */
  all: ChargeView[];
};

/**
 * PB-02b.1: one load's charges for the panel or the load's charge page, with bounded API cost: one list read, at
 * most `shown` (≤ 200, normally 10) detail reads for history and this person's permitted actions, and one terms
 * read. Nothing is dropped silently: `total` counts every charge that belongs in the list.
 */
export async function loadChargeData(
  loadId: string,
  named: readonly string[],
  everything: boolean,
  shown: number,
  canReadTerms: boolean,
  /** The load's order, for reading its terms when the load has no charge yet. */
  orderId?: string,
): Promise<ChargeData | null> {
  const all = await callApi<LoadCharges>(`/api/v1/loads/${loadId}/charges`).catch(() => null);
  if (all?.kind !== "ok") return null;
  const ordered = orderCharges(all.data.items, named, everything);
  const visible = ordered.slice(0, shown);
  const termsOrder = orderId ?? visible[0]?.orderId;
  const [details, terms] = await Promise.all([
    Promise.all(visible.map((c) => callApi<ChargeDetail>(`/api/v1/loads/${loadId}/charges/${c.id}`).catch(() => null))),
    canReadTerms && termsOrder
      ? callApi<{ current: { version: number; billingCurrency: string | null } | null }>(`/api/v1/orders/${termsOrder}/terms`).catch(
          () => null,
        )
      : Promise.resolve(null),
  ]);
  const history = new Map<string, ChargeHistoryEntry[]>();
  // The detail read carries this person's permitted actions on each charge; prefer it over the list's copy.
  const list = visible.map((c, i) => {
    const detail = details[i];
    if (detail?.kind === "ok") {
      history.set(c.id, detail.data.history);
      return detail.data.charge;
    }
    return c;
  });
  const current = terms?.kind === "ok" ? terms.data.current : null;
  return {
    list,
    total: ordered.length,
    history,
    totals: all.data.totals,
    termsVersion: current?.version ?? null,
    termsCurrency: current?.billingCurrency ?? null,
    all: all.data.items,
  };
}
