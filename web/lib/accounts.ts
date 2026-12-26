import type { components } from "./api/schema";

/** The ledger's accounts in words (the fund's journal, the monthly report); one not listed is shown as the ledger names it. */
export const ACCOUNT: Record<string, string> = {
  RECEIVABLE: "Вземания от обекти",
  ADVANCE: "Аванси от обекти",
  CASH: "Каса",
  "BANK:REPAIR_RENEWAL": "Банка · сметка на фонда",
  "BANK:OPERATING": "Банка · оперативна сметка",
  "INCOME:MANAGEMENT": "Приход · управление",
  "INCOME:MAINTENANCE": "Приход · поддръжка на общи части",
  "INCOME:REPAIR_FUND": "Приход · фонд „Ремонт“",
  "EXPENSE:REPAIR_FUND": "Разход · фонд „Ремонт“",
};

export const accountName = (account: string) => ACCOUNT[account] ?? account;

// Rule: PM-FEE-015 — a journal a credit or debit note wrote is named as the note, never as a charge run or a payment.
// Typed by the API's own list of sources: one it adds does not type-check until it has its words here.
export const JOURNAL_SOURCE: Record<NonNullable<components["schemas"]["JournalEntry"]["source"]>, string> = {
  CHARGE_RUN: "Начисление",
  PAYMENT: "Плащане",
  FUND_PAYOUT: "Изплащане от фонда",
  REMISSION: "Опрощаване по решение на ОС",   // PM-DEBT-010: never a payment
  CHARGE_NOTE: "Кредитно/дебитно известие",
  COMMON_INCOME: "Приход от общи части",                 // PM-FEE-020
  COMMON_INCOME_USE: "Разходване на приход от общи части",   // PM-FEE-020
};
