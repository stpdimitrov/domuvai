import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL, type Schemas } from "@/lib/api/client";
import { papersOf, type Papers } from "@/lib/assemblyPapers";
import { entranceAt, reach, type EntranceAt } from "@/lib/console";
import { refused, unanswered } from "@/lib/refusal";
import NoEntrance from "@/app/(console)/NoEntrance";

export const metadata: Metadata = { title: "Документи на събранието — Етаж" };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

type Loaded =
  | { kind: "ok"; entrance: Schemas["EntranceView"]; papers: Papers | null; failed: string[] }
  | Exclude<EntranceAt, { kind: "ok" }>;

/**
 * The assembly's papers (WEB-97): one server-side read of the dataset the assembly screen reads already — the
 * assembly and its agenda, the book's units, and, on an OPEN assembly, each item's recorded decision (a 404 is an
 * item not closed yet) — handed whole to `papersOf`, which builds every paper from it. Nothing is typed here.
 */
// Rule: PM-GA-026
async function load(entranceId: string | undefined, assemblyId: string | undefined): Promise<Loaded> {
  const at = await entranceAt(entranceId);
  if (at.kind !== "ok") return at;
  const path = { entranceId: at.entrance.id };
  if (!assemblyId || !UUID.test(assemblyId)) return { kind: "ok", entrance: at.entrance, papers: null, failed: ["Не е посочено събрание."] };
  const of = { params: { path: { ...path, assemblyId } } };
  const [assembly, units] = await Promise.all([
    reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}", of)),
    reach(() => api.GET("/api/registry/entrances/{entranceId}/units", { params: { path } })),
  ]);
  const failed = [
    ...(assembly?.data ? [] : [unanswered(assembly ? refused(assembly) : null, "събранието")]),
    ...(units?.data ? [] : [unanswered(units ? refused(units) : null, "обектите на входа")]),
  ];
  if (!assembly?.data) return { kind: "ok", entrance: at.entrance, papers: null, failed };
  const items = assembly.data.status === "OPEN" ? assembly.data.agenda : [];   // before it opens there is no decision
  const decided = await Promise.all(items.map((i) =>
    reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/decision", { params: { path: { ...of.params.path, itemId: i.id } } }))));
  decided.forEach((d) => { if (!d?.data && d?.response.status !== 404) failed.push(unanswered(d ? refused(d) : null, "решение по точка")); });
  const decisions = decided.flatMap((d) => (d?.data ? [d.data] : []));
  return { kind: "ok", entrance: at.entrance, papers: papersOf(assembly.data, units?.data ?? [], decisions), failed };
}

const SHEET = { width: "100%", borderCollapse: "collapse" as const, font: "400 13px/1.6 'IBM Plex Sans'" };
const CELL = { border: "1px solid #DEDDD9", padding: "4px 8px", textAlign: "left" as const };
const PAPER = { background: "#FFFFFF", border: "1px solid #DEDDD9", padding: "20px 24px", margin: "16px 0 0", breakAfter: "page" as const };

function Agenda({ lines }: { lines: Papers["notice"]["agenda"] }) {
  return lines.length === 0 ? <p>Дневният ред е празен.</p> : <ol>{lines.map((l) => <li key={l.ordinal} value={l.ordinal}>{l.text}</li>)}</ol>;
}

export default async function PapersPage({ searchParams }: { searchParams: Promise<{ entrance?: string | string[]; assembly?: string | string[] }> }) {
  const query = await searchParams;
  const entranceId = typeof query.entrance === "string" ? query.entrance : undefined;
  const assemblyId = typeof query.assembly === "string" ? query.assembly : undefined;
  const view = await load(entranceId, assemblyId);
  if (view.kind !== "ok") {
    return (
      <div style={{ padding: "16px 24px" }}>
        {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>.</>}
        {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
        {view.kind === "none" && <NoEntrance />}
        {view.kind === "unknown" && <>Входът <code>{view.id}</code> не е регистриран.</>}
      </div>
    );
  }
  const { entrance, papers, failed } = view;
  return (
    <div style={{ padding: "0 24px 24px" }}>
      <div className="topbar">
        <Link href={`/entrance/assembly?entrance=${entrance.id}${assemblyId ? `&assembly=${assemblyId}` : ""}`} className="crumb">Общо събрание /</Link>
        <span className="meta">Документи — отпечатайте страницата</span>
      </div>
      {failed.map((f) => <div key={f} style={{ color: "#8E2318", margin: "12px 0 0" }}>{f}</div>)}
      {papers && (
        <>
          <section style={PAPER}>
            <h2>Покана за общо събрание — {entrance.label}</h2>
            <p>Свиква: {papers.notice.convenedBy}. Кога: {papers.notice.when}. Къде: {papers.notice.place}. Начин: {papers.notice.mode}.</p>
            {papers.notice.urgent !== undefined && <p>Неотложно: {papers.notice.urgent}</p>}
            <p>{papers.notice.postedAt ? <>Поканата е обявена на {papers.notice.postedAt}.</> : <>Поканата не е обявена.</>}</p>
            <h3>Дневен ред</h3>
            <Agenda lines={papers.notice.agenda} />
          </section>
          <section style={PAPER}>
            <h2>Присъствен списък</h2>
            <table style={SHEET}>
              <thead><tr><th style={CELL}>Обект</th><th style={CELL}>Идеални части, %</th><th style={CELL}>Име</th><th style={CELL}>Пълномощно</th><th style={CELL}>Подпис</th></tr></thead>
              <tbody>{papers.sheet.map((u) => <tr key={u.designation}><td style={CELL}>{u.designation}</td><td style={CELL}>{u.idealParts}</td><td style={CELL} /><td style={CELL} /><td style={CELL} /></tr>)}</tbody>
            </table>
          </section>
          <section style={PAPER}>
            <h2>Бюлетина</h2>
            <p>Обект: ______________ Име: ______________________________</p>
            <table style={SHEET}>
              <thead><tr><th style={CELL}>№</th><th style={CELL}>Точка</th>{papers.ballot.choices.map((c) => <th key={c} style={CELL}>{c}</th>)}</tr></thead>
              <tbody>{papers.ballot.agenda.map((l) => <tr key={l.ordinal}><td style={CELL}>{l.ordinal}</td><td style={CELL}>{l.text}</td>{papers.ballot.choices.map((c) => <td key={c} style={CELL}>☐</td>)}</tr>)}</tbody>
            </table>
            <p>Подпис: ______________</p>
          </section>
          <section style={{ ...PAPER, breakAfter: "auto" }}>
            <h2>Извлечение от решенията</h2>
            {papers.extract.map(({ line, decided }) => (
              <div key={line.ordinal} style={{ margin: "8px 0 0" }}>
                <strong>{line.ordinal}. {line.text}</strong>
                {decided ? (
                  <div>{decided.outcome} ({decided.standing}) · {decided.result} · за · против · възд.: {decided.tally} · представени {decided.represented} · {decided.decidedAt}
                    {decided.protocolPostedOn && <> · протокол обявен {decided.protocolPostedOn}</>}</div>
                ) : <div style={{ color: "#6B6F6C" }}>няма записано решение</div>}
              </div>
            ))}
          </section>
        </>
      )}
    </div>
  );
}
