/**
 * What the console sends to record the income of the common parts and its decided use (WEB-149). Pure: types only, so
 * it is tested on Node's own runner. Whether a source is cited, the decision passed and enough is unspent are the API's
 * (Rule: PM-FEE-020); money goes out in integer minor units, never a float (Rule: PM-FEE-016).
 */
import type { components } from "./api/schema.d.ts";
import { eur, minorOf } from "./money.ts";

type Schemas = components["schemas"];
type Input = Record<string, string>;
type Refused = { refused: string };

export const KIND = { LETTING: "отдаване под наем", ADVERTISING: "реклама" };
export const INTO = { OPERATING: "оперативна сметка", REPAIR_RENEWAL: "сметка на фонд „Ремонт и обновяване“", CASH: "каса" };

const text = (input: Input, name: string) => (input[name] ?? "").trim();
const decisionOf = (input: Input) => text(input, "other") || text(input, "decision");
const amountOf = (input: Input) => minorOf(text(input, "amount"));
const BAD_AMOUNT = { refused: "Въведете сумата в евро, например 120,50." };

// Rule: PM-FEE-020
export function incomeOf(input: Input): Schemas["RecordCommonIncome"] | Refused {
  const amountMinor = amountOf(input);
  if (amountMinor === null) return BAD_AMOUNT;
  return {
    kind: text(input, "kind"), amountMinor, valueDate: text(input, "valueDate"), receivedInto: text(input, "receivedInto"),
    contractRef: text(input, "contractRef") || undefined, decisionId: decisionOf(input) || undefined,
  };
}

// Rule: PM-FEE-020
export function useOf(input: Input): Schemas["RecordCommonIncomeUse"] | Refused {
  const amountMinor = amountOf(input);
  if (amountMinor === null) return BAD_AMOUNT;
  return { amountMinor, valueDate: text(input, "valueDate"), paidFrom: text(input, "paidFrom"), decisionId: decisionOf(input), purpose: text(input, "purpose") };
}

/** What the API answered, in words: its amount and what of the common parts' income stands unspent. */
// Rule: PM-FEE-020
export const recordedWords = (what: string, view: Schemas["CommonIncomeView"]) =>
  `${what} ${eur(view.amountMinor)} е записан. Неизразходвани приходи от общите части: ${eur(view.unspentMinor)}.`;
