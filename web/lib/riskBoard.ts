/**
 * The firm's portfolio risk board (Rule: PM-PMC-011), as GET /api/compliance/risk-board serves it: the API ranks the
 * entrances and reads each alone (PM-PMC-007); the web only words the answer. It never sorts, scores or sums across rows,
 * and a fact the API could not read is said to be unknown — never a zero. Tested on Node's own runner.
 */
import type { components } from "./api/schema";
import { eur } from "./money.ts";
import { refused } from "./refusal.ts";

type Board = components["schemas"]["RiskBoard"];
type Row = components["schemas"]["RiskRow"];
type Floor = components["schemas"]["FundFloorStanding"]["state"];
type Fact = components["schemas"]["UnknownFact"]["fact"];
type Answer = { data?: Board; error?: unknown; response: { status: number } };

export type BoardState =
  | { kind: "ok"; on: string; rows: BoardRow[] }
  | { kind: "not-delegated"; message: string }      // 403: no entrance delegates the board to this person
  | { kind: "not-offered" }                         // 409: a self-managed deployment has no firm
  | { kind: "failed"; message: string }
  | { kind: "down" };

/** A cell: the words, the small line under them, and whether it is a risk to mark (the words say it, not the colour alone). */
export type Cell = { text: string; detail?: string; tone: "risk" | "plain" | "unknown" };

export type BoardRow = { entranceId: string; rank: number; label: string; overdue: Cell; mandates: Cell; fund: Cell; due: Cell };

const day = (iso: string) => iso.split("-").reverse().join(".");

const FLOOR: Record<Floor, Pick<Cell, "text" | "tone">> = {
  BELOW: { text: "под минимума", tone: "risk" },
  NOT_CHECKED: { text: "не е проверен", tone: "unknown" },
  MET: { text: "покрит минимум", tone: "plain" },
};

/** An absent fact is unknown; the API's reason for it, when it gives one, is the line under the word. */
function unknown(row: Row, fact: Fact): Cell {
  return { text: "неизвестно", detail: row.unknown.find((u) => u.fact === fact)?.reason, tone: "unknown" };
}

// Rule: PM-PMC-011
function rowOf(row: Row): BoardRow {
  const { overdueFilings: filings, expiringMandates: mandates, fundFloor: floor, arrears } = row;
  return {
    entranceId: row.entranceId,
    rank: row.rank,
    label: row.label,
    overdue: !filings ? unknown(row, "OVERDUE_FILINGS") : {
      text: String(filings.count),
      detail: filings.oldestDueOn && `най-старата от ${day(filings.oldestDueOn)}`,
      tone: filings.count > 0 ? "risk" : "plain",
    },
    mandates: !mandates ? unknown(row, "EXPIRING_MANDATES") : {
      text: String(mandates.count),
      detail: mandates.mandates.map((m) => (m.standing === "EXPIRED_ACTING" ? `изтекъл на ${day(m.lastDay)}, още действа` : `до ${day(m.lastDay)}`)).join(" · ") || undefined,
      tone: mandates.count > 0 ? "risk" : "plain",
    },
    fund: !floor ? unknown(row, "FUND_FLOOR") : { ...FLOOR[floor.state], detail: floor.note },
    due: !arrears ? unknown(row, "ARREARS") : { text: eur(arrears.dueMinor), tone: arrears.dueMinor > 0 ? "risk" : "plain" },
  };
}

/** The rows in the API's own order (Rule: PM-PMC-011), or why there is no board. `null`: the backend did not answer. */
// Rule: PM-PMC-011, PM-PMC-007
export function boardState(answer: Answer | null): BoardState {
  if (!answer) return { kind: "down" };
  if (answer.data) return { kind: "ok", on: answer.data.on, rows: answer.data.rows.map(rowOf) };
  const { status, message } = refused(answer);
  if (status === 403) return { kind: "not-delegated", message };
  if (status === 409) return { kind: "not-offered" };
  return { kind: "failed", message };
}
