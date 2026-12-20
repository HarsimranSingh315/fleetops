import "server-only";

import { problemRows, type ProblemDetail, type ProblemHistoryEntry, type ProblemView } from "@/lib/problems";
import { callApi } from "@/lib/fleetops-api";

export type ProblemData = { list: ProblemView[]; history: Map<string, ProblemHistoryEntry[]> };

/**
 * PB-02b.2: one load's problems for the panel or the load's problems page: one list read and at most
 * 50 detail reads (history). `only` limits it to the problems a work item names. Null when the list
 * can't be read (the page shows an error with a retry).
 */
export async function loadProblemData(loadId: string, only: readonly string[] | null = null): Promise<ProblemData | null> {
  const all = await callApi<ProblemView[]>(`/api/v1/loads/${loadId}/problems`).catch(() => null);
  if (all?.kind !== "ok") return null;
  const { list, forHistory } = problemRows(only ? all.data.filter((p) => only.includes(p.problemId)) : all.data);
  const details = await Promise.all(
    forHistory.map((p) => callApi<ProblemDetail>(`/api/v1/loads/${loadId}/problems/${p.problemId}`).catch(() => null)),
  );
  const history = new Map<string, ProblemHistoryEntry[]>();
  const fresh = list.map((p, i) => {
    const detail = details[i];
    if (detail?.kind === "ok") {
      history.set(p.problemId, detail.data.history);
      return detail.data.problem;
    }
    return p;
  });
  return { list: fresh, history };
}
