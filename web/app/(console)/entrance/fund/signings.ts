import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { signingLine } from "@/lib/handoverSigning";
import { unansweredBy } from "@/lib/refusal";

/**
 * Each listed handover statement's signing as the API records it (WEB-109): one read of its signatures per statement,
 * made one line (Rule: PM-FUND-010), or the API's words where the read is refused — each statement fails alone.
 * Shared by the fund overview and the handover screen, so both lists say the same.
 */
// Rule: PM-FUND-010
export async function signings(entranceId: string, statementIds: string[]): Promise<Record<string, string>> {
  const read = await Promise.all(statementIds.map((statementId) =>
    reach(() => api.GET("/api/money/entrances/{entranceId}/fund/handover-statements/{statementId}/signatures", { params: { path: { entranceId, statementId } } }))));
  return Object.fromEntries(statementIds.map((id, i) => {
    const answer = read[i];
    return [id, answer?.data ? signingLine(answer.data) : unansweredBy(answer, "подписите на отчета")];
  }));
}
