/**
 * The assembly's papers from one dataset (WEB-97, PM-GA-026): the notice, the attendance sheet, a blank ballot and
 * the decision extract, built from the assembly the API serves, the book's units and the decisions it recorded —
 * nothing typed twice. The agenda is built once and the same list is put on every paper; each unit's designation
 * and ideal parts are the API's, as they came (the web adds no share up). The protocol itself is the assembly flow's.
 * Pure: no import but `sofia` and `statement`, themselves pure, so it is tested on Node's own runner.
 */
import { sofiaTime } from "./sofia.ts";
import { day } from "./statement.ts";

export type Item = { id: string; ordinal: number; text: string; itemType: string; majorityRuleId: string; absenteeEligible: boolean };
export type Assembly = { id: string; scheduledAt: string; place: string; mode: string; convenedAs: string; noticePostedAt?: string; urgent: boolean; urgencyReason?: string; agenda: Item[] };
export type Unit = { id: string; designation: string; idealParts: string };   // the exact decimal string the API sends (PM-ORG-002, ADR-006)
export type Decision = { agendaItemId: string; outcome: string; result: string; tallyFor: string; tallyAgainst: string; tallyAbstain: string; represented: string; decidedAt: string; status: string; protocolPostedOn?: string };

/** One agenda line, as every paper prints it. */
export type Line = { ordinal: number; text: string };

const MODE: Record<string, string> = { IN_PERSON: "присъствено", VIDEO: "видеоконферентно", HYBRID: "смесено" };
const CONVENED: Record<string, string> = { MB: "управителният съвет", BM: "управителят", CTL: "контролният съвет / контрольорът", CSH: "касиерът", OWNERS: "собствениците по искане" };
const OUTCOME: Record<string, string> = { PASSED: "прието", NOT_PASSED: "неприето" };
const STANDING: Record<string, string> = { PROVISIONAL: "предварително", FINAL: "окончателно" };
const word = (table: Record<string, string>, code: string) => table[code] ?? code;   // a code not here is shown as it came

export type Papers = {
  notice: { when: string; place: string; mode: string; convenedBy: string; postedAt?: string; urgent?: string; agenda: Line[] };
  sheet: { designation: string; idealParts: string }[];
  ballot: { agenda: Line[]; choices: string[] };
  extract: { line: Line; decided?: { outcome: string; standing: string; result: string; tally: string; represented: string; decidedAt: string; protocolPostedOn?: string } }[];
};

// Rule: PM-GA-026
export function papersOf(assembly: Assembly, units: Unit[], decisions: Decision[]): Papers {
  const items = [...assembly.agenda].sort((x, y) => x.ordinal - y.ordinal);
  const agenda: Line[] = items.map((i) => ({ ordinal: i.ordinal, text: i.text }));   // the one list every paper prints
  const byItem = new Map(decisions.map((d) => [d.agendaItemId, d]));
  return {
    notice: {
      when: sofiaTime(assembly.scheduledAt), place: assembly.place, mode: word(MODE, assembly.mode), convenedBy: word(CONVENED, assembly.convenedAs),
      ...(assembly.noticePostedAt ? { postedAt: sofiaTime(assembly.noticePostedAt) } : {}),
      ...(assembly.urgent ? { urgent: assembly.urgencyReason ?? "" } : {}),
      agenda,
    },
    sheet: [...units].sort((x, y) => x.designation.localeCompare(y.designation, "bg", { numeric: true }))
      .map((u) => ({ designation: u.designation, idealParts: u.idealParts })),
    ballot: { agenda, choices: ["за", "против", "въздържал се"] },
    extract: items.map((i, n) => {
      const d = byItem.get(i.id);
      return d
        ? { line: agenda[n], decided: {
            outcome: word(OUTCOME, d.outcome), standing: word(STANDING, d.status), result: d.result,
            tally: `${d.tallyFor}% · ${d.tallyAgainst}% · ${d.tallyAbstain}%`, represented: `${d.represented}%`, decidedAt: sofiaTime(d.decidedAt),
            ...(d.protocolPostedOn ? { protocolPostedOn: day(d.protocolPostedOn) } : {}),
          } }
        : { line: agenda[n] };
    }),
  };
}
