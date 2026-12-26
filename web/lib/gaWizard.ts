/**
 * The guided general assembly (WEB-132, Rule: PM-PMC-015): which step an assembly is at, read off what the API says of
 * it, and the plain-language words beside each step. The order is the lawful one: convene, agenda, notice (which states
 * the agenda — an item added after it voids it, PM-GA-006), sitting, votes, protocol. Every date is the API's: nothing
 * here computes a deadline, a share or a majority. Pure: no import, so it is tested on Node's own runner.
 */

export const STEPS = [
  { id: "convene", title: "Свикване", next: "Изберете кога, къде и как ще се проведе събранието." },
  { id: "agenda", title: "Дневен ред", next: "Добавете всяка точка, по която ще се гласува. Направете го преди поканата: добавена по-късно точка я обезсилва." },
  { id: "notice", title: "Покана", next: "Разпечатайте поканата, поставете я на видно място във входа, снимайте я и впишете обявяването заедно с втори собственик." },
  { id: "sitting", title: "Присъствие и кворум", next: "Впишете всеки, който е дошъл или е упълномощил някого, после претеглете кворума." },
  { id: "votes", title: "Гласуване", next: "За всяка точка впишете гласовете и я приключете." },
  { id: "protocol", title: "Протокол", next: "Изгответе протокола, поставете съобщение, че е готов, и впишете деня и мястото." },
  { id: "done", title: "Приключено", next: "Събранието е приключено. Следете срока за обжалване." },
] as const;
export type StepId = (typeof STEPS)[number]["id"];

export type Wizard = {
  /** Absent until convened. */
  assembly?: { status: string; agenda: { id: string }[]; latestNoticeDay?: string; latestNoticeAt?: string; minutesDueOn?: string; minutesOverdue?: boolean };
  quorum?: { opensFrom: string };
  /** Ids of the items the API holds a decision on. */
  closed?: string[];
  /** The protocol's posting, once entered. */
  posted?: { annulmentCloses: string };
};

// Rule: PM-PMC-015
export function stepOf({ assembly, closed = [], posted }: Wizard): StepId {
  if (!assembly) return "convene";
  if (assembly.status === "DRAFT") return assembly.agenda.length ? "notice" : "agenda";
  if (assembly.status === "NOTICED") return "sitting";
  if (assembly.agenda.some((i) => !closed.includes(i.id))) return "votes";
  return posted ? "done" : "protocol";
}

/**
 * The latest the notice may be posted, as the API reports it: a day for an ordinary assembly, an instant for an urgent
 * one. None where it reports neither. Nothing is counted back from the meeting here.
 */
// Rule: PM-GA-004, PM-GA-005
export function noticeDeadline(assembly: { latestNoticeDay?: string; latestNoticeAt?: string }, date: (iso: string) => string, time: (iso: string) => string): string | undefined {
  const by = assembly.latestNoticeAt ? `${time(assembly.latestNoticeAt)} (софийско време)` : assembly.latestNoticeDay && date(assembly.latestNoticeDay);
  return by ? `Поканата трябва да бъде поставена най-късно на ${by}.` : undefined;
}

/** The deadline the API reports for the step, in plain Bulgarian; none where it reports none. [date], [time]: how the screen writes them. */
// Rule: PM-PMC-015
export function deadlineOf(wizard: Wizard, date: (iso: string) => string, time: (iso: string) => string): string | undefined {
  const step = stepOf(wizard), { assembly, quorum, posted } = wizard;
  if (step === "notice" && assembly) return noticeDeadline(assembly, date, time);
  if (step === "sitting" && quorum) return `Заседанието може да започне най-рано на ${time(quorum.opensFrom)}.`;
  if ((step === "votes" || step === "protocol") && assembly?.minutesDueOn) {
    return `Протоколът трябва да е изготвен до ${date(assembly.minutesDueOn)}${assembly.minutesOverdue ? " — срокът е изтекъл" : ""}.`;
  }
  if (step === "done" && posted) return `Решенията могат да се обжалват до ${date(posted.annulmentCloses)}.`;
  return undefined;
}
