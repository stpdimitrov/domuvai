/**
 * What an occupant's pages may ask for (WEB-172). The api lists an occupant's unit with role OCC and grants that role
 * two reads: the unit's charges and the entrance's posted notices. A page that would ask for anything else does not ask:
 * it says so, in the house refusal wording. The API still decides every read; this only spares it the ones it refuses.
 * Pure: no import beyond the pure helpers, so it is tested on Node's own runner.
 */
import { unanswered } from "./refusal.ts";

type Row = { unitId: string; entranceId?: string; titleRole: string };

/**
 * Rule: PM-SEC-001, PM-SEC-002 — whether OCC is all this person holds among [rows]: of one entrance, of one unit, or
 * of all of them. A title of any other role there keeps the wider pages. No row there is not an occupant: the API says.
 */
// Rule: PM-SEC-001, PM-SEC-002
export function occupantOnly(rows: Row[] | undefined, at: { entranceId?: string; unitId?: string } = {}): boolean {
  const there = (rows ?? []).filter((r) => (!at.entranceId || r.entranceId === at.entranceId) && (!at.unitId || r.unitId === at.unitId));
  return there.length > 0 && there.every((r) => r.titleRole === "OCC");
}

/** [what] is named in the accusative, definite, as `unanswered` takes it. */
// Rule: PM-SEC-002
export const occupantRefusal = (what: string): string =>
  unanswered({ status: 403, message: "PM-SEC-002: обитателят чете само сметката на обекта и обявените съобщения на входа." }, what);
