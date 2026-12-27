/**
 * The model providers' processing agreements (Rule: PM-AI-013), as the agent module serves them. The web only
 * words the records: who may read or record, and which record takes effect, is the API's. Pure, tested on Node's own runner.
 */
import type { components } from "./api/schema";
import { dayOf } from "./registers.ts";

type Agreement = components["schemas"]["ProviderAgreement"];
type Body = components["schemas"]["ProviderAgreementRequest"];

export const LOCALITY: Record<Agreement["locality"], string> = {
  EXTERNAL_EU: "Външен доставчик в ЕС",
  LOCAL: "Локален модел",
};

/** `validTo` is exclusive: the last day in force is the one before it. */
const dayBefore = (iso: string) => new Date(Date.parse(`${iso}T00:00:00Z`) - 86_400_000).toISOString().slice(0, 10);

export type AgreementRow = {
  id: string; provider: string; locality: string; reference: string; hash: string; from: string; until: string; replaced?: string;
};

/** Every record in the API's order (as recorded); [today] is the day in Sofia. A later record of the same provider is named beside the one it replaces. */
// Rule: PM-AI-013
export function agreementRows(list: Agreement[], today: string): AgreementRow[] {
  return list.map((a, i) => {
    const later = list.slice(i + 1).find((b) => b.provider === a.provider);
    return {
      id: a.id,
      provider: a.provider,
      locality: LOCALITY[a.locality] ?? a.locality,
      reference: a.agreementRef,
      hash: a.documentHash,
      from: dayOf(a.validFrom),
      until: a.validTo === a.validFrom ? "оттеглено, никога в сила"
        : a.validTo ? `последен ден в сила: ${dayOf(dayBefore(a.validTo))}`
        : later ? "без крайна дата" : a.validFrom > today ? `влиза в сила на ${dayOf(a.validFrom)}` : "в сила",
      replaced: later && `Заменен от по-късен запис, считано от ${dayOf(later.validFrom)}.`,
    };
  });
}

/** The form as the API takes it. What the values may be is the API's to judge; only an empty field is stopped here. */
// Rule: PM-AI-013
export function agreementOf(input: Record<string, string>): Body | { refused: string } {
  const said = (name: string) => (input[name] ?? "").trim();
  const [provider, agreementRef, documentHash, validFrom, validTo] =
    [said("provider"), said("agreementRef"), said("documentHash").toLowerCase(), said("validFrom"), said("validTo")];
  const locality = said("locality") as Agreement["locality"];
  if (!provider) return { refused: "Напишете доставчика." };
  if (!(locality in LOCALITY)) return { refused: "Изберете къде работи моделът." };
  if (!agreementRef) return { refused: "Напишете номера на споразумението." };
  if (!documentHash) return { refused: "Напишете SHA-256 хеша на подписания документ." };
  if (!validFrom) return { refused: "Изберете първия ден на споразумението." };
  return { provider, locality, agreementRef, documentHash, validFrom, ...(validTo && { validTo }) };
}
