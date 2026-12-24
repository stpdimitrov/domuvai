/**
 * What the console says of shared facilities (WEB-123) and what its forms send. Pure: types only, so it is tested on
 * Node's own runner. Whether shares sum, a meeting seats equally and the majority is reached is the API's to judge.
 */
import type { components } from "./api/schema.d.ts";

type Schemas = components["schemas"];
type Input = Record<string, string>;
type Refused = { refused: string };

export const PURPOSE = { SHARED_PART_REPAIR: "ремонт на обща част", OTHER: "друг общ въпрос" };
export const BASIS = { SEPARATE: "всяко общо събрание решава поотделно", JOINT_MEETING: "съвместно събрание на представители" };
export const VOTE = { FOR: "за", AGAINST: "против", ABSTAINED: "въздържал се" };
const ABSENT = "отсъства";
export const YES_NO = { yes: "да, отделни етажни собствености", no: "не" };
/** The rows of the agreement form: no script adds one, so a few stand ready and the empty ones are left out. */
export const ROWS = [0, 1, 2, 3, 4, 5];

/** The API's flag on an entrance whose representatives voted against, said plainly (ADR-004 §7, #963). */
export const UNCONFIRMED = "гласувал против — обвързващото действие на решението не е потвърдено (#963)";

const text = (input: Input, name: string) => (input[name] ?? "").trim();

// Rule: PM-MNT-010
export function facilityOf(input: Input): Schemas["RecordSharedFacility"] | Refused {
  if (!text(input, "asset") || !text(input, "name")) return { refused: "Изберете съоръжението от регистъра и го наименувайте." };
  return { assetId: text(input, "asset"), name: text(input, "name") };
}

/** Representatives as typed, one a line: „име; за | против | въздържал се | отсъства“. */
function representativesOf(typed: string): Schemas["RecordRepresentative"][] | null {
  const reps: Schemas["RecordRepresentative"][] = [];
  for (const line of typed.split("\n").map((l) => l.trim()).filter(Boolean)) {
    const [name = "", said = "", ...rest] = line.split(";").map((p) => p.trim());
    const vote = (Object.keys(VOTE) as (keyof typeof VOTE)[]).find((v) => VOTE[v] === said.toLowerCase());
    if (!name || rest.length || (!vote && said.toLowerCase() !== ABSENT)) return null;
    reps.push(vote ? { name, present: true, vote } : { name, present: false });
  }
  return reps;
}

/** The agreement as typed; what is left empty is left out, for the API to refuse in its own words. */
// Rule: PM-ORG-010
export function agreementOf(input: Input): Schemas["RecordShareAgreement"] | Refused {
  const participants: Schemas["RecordParticipant"][] = [];
  for (const i of ROWS) {
    const [entranceId, share, decisionId, typed] = ["entrance", "share", "decision", "reps"].map((n) => text(input, `${n}-${i}`));
    if (!entranceId && !share && !decisionId && !typed) continue;
    const representatives = representativesOf(typed);
    if (!representatives) return { refused: `Вход ${i + 1}: напишете всеки представител на ред „име; за | против | въздържал се | отсъства“.` };
    participants.push({ entranceId: entranceId || undefined, sharePct: share.replace(",", "."), decisionId, representatives });
  }
  const [purpose, basis, separate] = [text(input, "purpose"), text(input, "basis"), text(input, "separate")];
  return {
    purpose: Object.hasOwn(PURPOSE, purpose) ? (purpose as keyof typeof PURPOSE) : undefined,
    basis: Object.hasOwn(BASIS, basis) ? (basis as keyof typeof BASIS) : undefined,
    separateCondominiums: separate === "yes" ? true : separate === "no" ? false : undefined,
    meetingHeldOn: text(input, "heldOn") || undefined,
    participants,
  };
}
