/**
 * What the console says of the technical passport and the asset register (WEB-117), and what its forms send. Pure: types
 * only, so it is tested on Node's own runner. The passport's status, an asset's compliance and why not, and each task's
 * state are the API's; the web decides none of them.
 */
import type { components } from "./api/schema.d.ts";
import { minorOf } from "./money.ts";

type Schemas = components["schemas"];
type Input = Record<string, string>;
type Refused = { refused: string };

const DAY = /^\d{4}-\d{2}-\d{2}$/;

export const PASSPORT = { NONE: "няма технически паспорт", VALID: "действащ", EXPIRED: "с изтекъл срок" };
export const TASK = { UPCOMING: "предстои", OVERDUE: "просрочено", MET: "изпълнено" };
export const ASSET = {
  LIFT: "асансьор", BOILER: "котел", HEATING_APPLIANCE: "отоплителен уред", GAS: "газова инсталация", ELECTRICAL: "електрическа инсталация",
  WATER: "водопроводна инсталация", FIRE_SAFETY: "пожарна безопасност", PLAYGROUND: "детска площадка", GREEN_AREA: "обща зелена площ",
  PARKING: "паркинг", CAMERA: "видеонаблюдение", OTHER: "друго",
};
export const OUTCOME = { PASSED: "успешна", FAILED: "неуспешна" };
/** A periodic inspection (a fire installation's servicing) or the routine check between them: a lift's function check, the extinguishers'. */
export const KIND = { PERIODIC: "периодична проверка", CHECK: "текущ преглед" };
export const LAPSE = {
  NEVER_INSPECTED: "няма въведена проверка",
  INSPECTION_FAILED: "последната проверка е неуспешна",
  INSPECTION_LAPSED: "срокът за следваща проверка е изтекъл",
  NO_SERVICE_CONTRACT: "няма действащ договор за поддръжка с лицензирана фирма",
  NEVER_CHECKED: "няма въведен текущ преглед",
  CHECK_FAILED: "последният текущ преглед е неуспешен",
  CHECK_LAPSED: "срокът за следващ текущ преглед е изтекъл",
};

const text = (input: Input, name: string) => (input[name] ?? "").trim();
/** `yyyy-mm-dd` as typed, or `dd.mm.yyyy` turned into it; anything else is no day. */
const dayIn = (value: string) => {
  const day = value.trim().replace(/^(\d{2})\.(\d{2})\.(\d{4})$/, "$3-$2-$1");
  return DAY.test(day) ? day : null;
};

/** The measures as typed, one a line: „срок; сума в евро; какво се предписва“. */
// Rule: PM-MNT-005, PM-FEE-016
export function measuresOf(typed: string): Schemas["PrescribedMeasure"][] | Refused {
  const measures: Schemas["PrescribedMeasure"][] = [];
  for (const [i, line] of typed.split("\n").map((l) => l.trim()).filter(Boolean).entries()) {
    const [due = "", amount = "", ...rest] = line.split(";");
    const [dueOn, fundEstimateMinor, description] = [dayIn(due), minorOf(amount.trim()), rest.join(";").trim()];
    if (!dueOn || fundEstimateMinor === null || !description) return { refused: `Мярка ${i + 1}: напишете „срок; сума в евро; описание“.` };
    measures.push({ dueOn, fundEstimateMinor, description });
  }
  return measures;
}

// Rule: PM-MNT-005
export function passportOf(input: Input, documentId: string): Schemas["RecordPassport"] | Refused {
  const decisionId = text(input, "other") || text(input, "decision");
  if (!decisionId) return { refused: "Изберете решението на общото събрание, с което паспортът е възложен." };
  if (!DAY.test(text(input, "issuedOn")) || !text(input, "issuer")) return { refused: "Посочете кой и на коя дата е издал паспорта." };
  const measures = measuresOf(input.measures ?? "");
  if ("refused" in measures) return measures;
  return { decisionId, issuedOn: text(input, "issuedOn"), issuer: text(input, "issuer"), documentId, validUntil: text(input, "validUntil") || undefined, measures };
}

// Rule: PM-MNT-009
export function assetOf(input: Input): Schemas["RegisterAsset"] | Refused {
  const type = text(input, "type");
  if (!Object.hasOwn(ASSET, type) || !text(input, "description")) return { refused: "Изберете вида и опишете съоръжението." };
  return { type: type as keyof typeof ASSET, description: text(input, "description") };
}

// Rule: PM-MNT-007
export function contractOf(input: Input): Schemas["RecordServiceContract"] | Refused {
  if (!text(input, "contractor") || !DAY.test(text(input, "validFrom"))) return { refused: "Посочете изпълнителя и от кой ден е договорът." };
  return { contractor: text(input, "contractor"), licenceRef: text(input, "licence") || undefined, validFrom: text(input, "validFrom"), validUntil: text(input, "validUntil") || undefined };
}

/** The optional features a building profile states, each asked outright: none is taken as absent unless said so. */
export const PRESENT = { yes: "има", no: "няма" };
export const FEATURE = { playground: "Детска площадка", greenArea: "Обща зелена площ", parking: "Паркинг" };

// Rule: PM-MNT-010
export function profileOf(input: Input): Schemas["RecordFeatureProfile"] | Refused {
  const said = Object.keys(FEATURE).map((name) => text(input, name));
  if (!said.every((v) => Object.hasOwn(PRESENT, v))) return { refused: "Посочете за всяко от трите има ли го или няма." };
  const [playground, greenArea, parking] = said.map((v) => v === "yes");
  return { playground, greenArea, parking };
}

/** An inspection, of the kind chosen; the next-due day is sent only as typed — the web computes none (⚠ PM-MNT-007, PM-MNT-008). */
// Rule: PM-MNT-006, PM-MNT-007, PM-MNT-008, PM-MNT-009
export function inspectionOf(input: Input, documentId: string): Schemas["RecordInspection"] | Refused {
  const outcome = text(input, "outcome");
  if (!DAY.test(text(input, "inspectedOn")) || !text(input, "inspector") || !Object.hasOwn(OUTCOME, outcome)) {
    return { refused: "Посочете деня на проверката, кой я е извършил и резултата." };
  }
  return { inspectedOn: text(input, "inspectedOn"), inspector: text(input, "inspector"), outcome: outcome as keyof typeof OUTCOME, documentId, nextDueOn: text(input, "nextDueOn") || undefined,
    kind: Object.hasOwn(KIND, text(input, "kind")) ? (text(input, "kind") as keyof typeof KIND) : undefined };
}
