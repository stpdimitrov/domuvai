/**
 * The five papers of an assembly as the API renders them from its one dataset (WEB-115). Pure: types only. The web
 * changes no character of a paper's text; it only puts them in order and gives each a heading.
 */
import type { components } from "./api/schema.d.ts";

type Documents = components["schemas"]["AssemblyDocuments"];

export type Paper = { key: string; title: string; text: string };

/** Every paper in the order PM-GA-026 names them: notice, attendance sheet, ballots, protocol, decision extracts. */
// Rule: PM-GA-026
export function papersOf(d: Documents): Paper[] {
  return [
    { key: "notice", title: "Покана", text: d.notice },
    { key: "attendance", title: "Присъствен списък", text: d.attendanceSheet },
    ...d.ballots.map((b) => ({ key: `ballot-${b.ordinal}`, title: `Бюлетина по точка ${b.ordinal}`, text: b.text })),
    { key: "protocol", title: "Протокол", text: d.protocol },
    ...d.extracts.map((e) => ({ key: `extract-${e.ordinal}`, title: `Извлечение по точка ${e.ordinal}`, text: e.text })),
  ];
}

/** The one paper asked for, or all of them when none is asked or the one asked is not there. */
export function shownOf(papers: Paper[], asked: string | undefined): Paper[] {
  const one = papers.filter((p) => p.key === asked);
  return one.length ? one : papers;
}
