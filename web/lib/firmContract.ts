/**
 * The firm's onboarding in the entrance console (WEB-141): the data agreement, the service tier and the breach report.
 * Pure: imports only `refusal` and `sofia`, so it is tested on Node's own runner. Who may record and read, which classes
 * an item can carry and what counts as a breach are the API's: the web sends the form as typed and shows the answer.
 */
import { undoneBy } from "./refusal.ts";
import { sofiaTime } from "./sofia.ts";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const DAY = /^\d{4}-\d{2}-\d{2}$/;
const shown = (iso: string) => iso.split("-").reverse().join(".");

export const ROLE = { PROCESSOR: "обработващ лични данни", CONTROLLER: "администратор на лични данни" } as const;
export const MISSING = { DATA_ROLE: "ролята на фирмата", AGREEMENT: "договорът (документът)" } as const;
export const KIND = { DEFECT_REPORT: "сигнал за дефект", WORK_ORDER: "ремонтна поръчка" } as const;
export const TARGET = { RESPONSE: "реакция", RESOLUTION: "отстраняване" } as const;
export const UNIT = { HOURS: "часа", DAYS: "дни" } as const;
export const STATE = { BREACHED: "просрочено", DUE_SOON: "изтича до 24 часа" } as const;
export const ROWS = 6;

const has = <T extends string>(labels: Record<T, string>, v: string): v is T => Object.hasOwn(labels, v);

/** Rule: PM-SEC-006 — the data agreement as typed: the role, the document, or both; never neither. */
// Rule: PM-SEC-006
export function agreementOf(t: { mandate: string; role: string; document: string }):
  { mandateId: string; role?: keyof typeof ROLE; agreementDocumentId?: string } | { refused: string } {
  const [mandateId, role, document] = [t.mandate.trim(), t.role.trim(), t.document.trim()];
  if (!UUID.test(mandateId)) return { refused: "Няма посочен мандат на фирмата." };
  if (role && !has(ROLE, role)) return { refused: "Изберете роля от списъка." };
  if (document && !UUID.test(document)) return { refused: "Номерът на документа е във вида, в който го дава системата." };
  if (!role && !document) return { refused: "Изберете ролята на фирмата или документа на договора." };
  return { mandateId, ...(has(ROLE, role) && { role }), ...(document && { agreementDocumentId: document }) };
}

export type NewLevel = {
  service: string; kind: keyof typeof KIND; itemClass?: string; target: keyof typeof TARGET; amount: number; unit: keyof typeof UNIT;
};

/** Rule: PM-PMC-012 — a tier as typed: its name, its first day and the filled service rows; a row with no service is left out. */
// Rule: PM-PMC-012
export function tierOf(t: Record<string, string>): { mandateId: string; inForceFrom: string; tier: string; levels: NewLevel[] } | { refused: string } {
  const at = (name: string) => (t[name] ?? "").trim();
  const [mandateId, inForceFrom, tier] = [at("mandate"), at("from"), at("tier")];
  if (!UUID.test(mandateId)) return { refused: "Няма посочен мандат на фирмата." };
  if (!DAY.test(inForceFrom)) return { refused: "Посочете деня, от който нивото е в сила, като дата." };
  if (!tier) return { refused: "Посочете името на нивото на обслужване." };
  const levels: NewLevel[] = [];
  for (let i = 0; i < ROWS; i++) {
    const [service, kind, itemClass, target, amount, unit] = ["service", "kind", "class", "target", "amount", "unit"].map((n) => at(n + i));
    if (!service) {
      if (amount || itemClass) return { refused: `Ред ${i + 1}: посочете услугата.` };
      continue;
    }
    if (!has(KIND, kind) || !has(TARGET, target) || !has(UNIT, unit)) return { refused: `Ред ${i + 1}: изберете вид, цел и мярка.` };
    if (!/^[1-9]\d{0,5}$/.test(amount)) return { refused: `Ред ${i + 1}: срокът е цяло положително число.` };
    levels.push({ service, kind, ...(itemClass && { itemClass }), target, amount: Number(amount), unit });
  }
  if (!levels.length) return { refused: "Въведете поне една услуга със срок." };
  return { mandateId, inForceFrom, tier, levels };
}

/** Rule: PM-PMC-012 — a tier's target in words, as the contract states it. */
// Rule: PM-PMC-012
export const levelWords = (l: { service: string; kind: keyof typeof KIND; itemClass?: string | null; target: keyof typeof TARGET; amount: number; unit: keyof typeof UNIT }): string =>
  `${l.service} — ${KIND[l.kind]}${l.itemClass ? ` (${l.itemClass})` : ""}: ${TARGET[l.target]} до ${l.amount} ${UNIT[l.unit]}`;

/** Rule: PM-PMC-012 — a breach in words; its due moment is the API's, an instant shown on Sofia's clock or a day. */
// Rule: PM-PMC-012
export const breachWords = (b: {
  kind: keyof typeof KIND; itemId: string; service: string; target: keyof typeof TARGET; state: keyof typeof STATE; dueAt?: string | null; dueOn?: string | null;
}): string =>
  `${STATE[b.state]} · ${b.service} · ${TARGET[b.target]} по ${KIND[b.kind]} ${b.itemId.slice(0, 8)} · срок ${b.dueOn ? shown(b.dueOn) : b.dueAt ? sofiaTime(b.dueAt) : "—"}`;

type Answer = { error?: unknown; response: { status: number } };

export const agreementRefused = (answer: Answer): string => undoneBy(answer, "впишете договора за личните данни");
export const tierRefused = (answer: Answer): string => undoneBy(answer, "впишете ниво на обслужване");
