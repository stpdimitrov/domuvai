import "server-only";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { unansweredBy } from "@/lib/refusal";
import { packetLine } from "@/lib/enforcement";

/** Rule: PM-DEBT-003 — a unit's чл. 410 packets as the API lists them, each a line; or the API's refusal. */
// Rule: PM-DEBT-003
export async function unitPackets(entranceId: string, unitId: string): Promise<{ issued: { id: string; line: string }[]; unread?: string }> {
  const answer = await reach(() =>
    api.GET("/api/money/entrances/{entranceId}/units/{unitId}/enforcement-packets", { params: { path: { entranceId, unitId } } }));
  if (!answer?.data) return { issued: [], unread: unansweredBy(answer, "пакетите по чл. 410 ГПК на обекта") };
  return { issued: answer.data.map((p) => ({ id: p.packetId, line: packetLine(p) })) };
}
