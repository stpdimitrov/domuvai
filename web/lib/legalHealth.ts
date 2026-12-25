/**
 * The dashboard's card "Правно здраве" (WEB-88), from the compliance module's one read of the entrance's legal health
 * (SYS-08, `GET /api/compliance/entrances/{entranceId}/health`). Pure: no import, so it is tested on Node's own runner.
 * The web computes nothing: the count met, the count unknown, the total and each check's state and reason are the API's.
 * A check the API answers UNKNOWN is said to be unknown — never met, never not met.
 */

/** The fields the card reads of the schema's `LegalHealth` and `CheckResult`. */
export type Check = { check: string; state: string; reason: string; rule: string };
export type Health = { met: number; of: number; unknown: number; checks: Check[] };

/** The fields the card reads of the schema's `CatalogueStanding` and `GazetteSource`. */
export type Source = { act: string; issue?: string | null; article: string };
export type Catalogue = { version: string; signOff: string; approvedBy?: string | null; approvedOn?: string | null; sources: Source[] };

/** One row of the card: the check's name, its state in words, the badge's tone, and the API's reason and rule. */
export type Row = { key: string; label: string; state: string; tone: "green" | "crit" | "warn"; reason: string; rule: string };

/** The six checks of PM-SYS-008, by the API's names; a name the API adds later is shown as it came. */
export const LABEL: Record<string, string> = {
  OVERDUE_FILINGS: "Просрочени задължения",
  INTERNAL_RULES: "Правилник за вътрешния ред",
  EXPIRED_MANDATES: "Изтекли мандати",
  TECHNICAL_PASSPORT: "Технически паспорт",
  FUND_ADEQUACY: "Достатъчност на фонда",
  GA_CADENCE: "Годишно общо събрание",
};

/** The three states; anything but MET and NOT_MET reads as unknown. */
export const MET = "изпълнено";
export const NOT_MET = "не е изпълнено";
export const UNKNOWN = "неизвестно";

/**
 * Rule: PM-SYS-008 — the one number a manager can act on, as the API counted it: "N от M изпълнени", and how many of the
 * M the API could not tell. The web adds no check up and derives nothing from the rows.
 */
// Rule: PM-SYS-008
export function score(h: Health): string {
  return `${h.met} от ${h.of} изпълнени` + (h.unknown > 0 ? ` · ${h.unknown} ${h.unknown === 1 ? "неизвестна" : "неизвестни"}` : "");
}

/**
 * Rule: PM-SYS-008 — each check with its state and the API's reason and rule, in the API's order. Only the API's MET is
 * met and only its NOT_MET is not; UNKNOWN — or a state the web does not know — is unknown.
 */
// Rule: PM-SYS-008
export function rows(h: Health): Row[] {
  return h.checks.map((c) => {
    const [state, tone] = c.state === "MET" ? [MET, "green" as const]
      : c.state === "NOT_MET" ? [NOT_MET, "crit" as const]
        : [UNKNOWN, "warn" as const];
    return { key: c.check, label: LABEL[c.check] ?? c.check, state, tone, reason: c.reason, rule: c.rule };
  });
}

/** The catalogue's line on the card: a warning unless the API says the version is approved. */
export type CatalogueNotice = { warn: boolean; text: string };

/**
 * Rule: PM-LAW-006 — the rule catalogue's sign-off state, as the API read it. Only an APPROVED version names its
 * approver and the ДВ references; anything else is a warning naming the version, "без правна заверка".
 */
// Rule: PM-LAW-006
export function catalogueNotice(c: Catalogue): CatalogueNotice {
  const name = `Каталог на правилата, версия ${c.version}`;
  if (c.signOff !== "APPROVED") return { warn: true, text: `${name} — без правна заверка` };
  const on = c.approvedOn ? ` на ${c.approvedOn.split("-").reverse().join(".")}` : "";
  const refs = c.sources.map((s) => [s.act, s.issue, s.article].filter(Boolean).join(", ")).join("; ");
  return { warn: false, text: `${name} — заверен от ${c.approvedBy ?? "неназован"}${on} · ${refs}` };
}
