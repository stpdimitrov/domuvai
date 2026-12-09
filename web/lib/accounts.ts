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
