import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL } from "@/lib/api/client";
import { minutesState, partsOf } from "@/lib/assemblyRecords";
import { entranceAt, reach } from "@/lib/console";
import { unanswered, unansweredBy } from "@/lib/refusal";
import NoEntrance from "@/app/(console)/NoEntrance";

export const metadata: Metadata = { title: "Протокол на събранието — Етаж" };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const BODY = { margin: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" } as const;
const CHANNEL: Record<string, string> = { IN_PERSON: "лично", VIDEO: "видео", PROXY: "чрез пълномощник" };
const day = (iso: string) => iso.slice(0, 10).split("-").reverse().join(".");
const id8 = (id: string) => <span className="mono" title={id}>{id.slice(0, 8)}</span>;

/**
 * The minutes of an assembly's sitting as the API builds them (WEB-108): date, place, agenda, the register with each
 * line's ideal parts, the votes on each item and the decision taken. Whether they are complete is the API's — the
 * page says what is missing in its words and calls nothing complete the API does not. Who may read them is the API's
 * (PM-SEC-002); a refusal is shown in its words.
 */
// Rule: PM-GA-021, PM-SEC-002
export default async function MinutesPage({ searchParams }: { searchParams: Promise<{ entrance?: string | string[]; assembly?: string | string[] }> }) {
  const query = await searchParams;
  const view = await entranceAt(typeof query.entrance === "string" ? query.entrance : undefined);
  const assemblyId = typeof query.assembly === "string" && UUID.test(query.assembly) ? query.assembly : null;
  const read = view.kind === "ok" && assemblyId
    ? await reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/minutes", { params: { path: { entranceId: view.entrance.id, assemblyId } } }))
    : null;
  const m = read?.data;
  const state = m ? minutesState(m) : null;
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill"><span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span></span>
          <span className="meta">Протокол на събранието</span>
        </div>
      </div>
      <div style={BODY}>
        {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>.</>}
        {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
        {view.kind === "none" && <NoEntrance />}
        {view.kind === "unknown" && <>Входът <code>{view.id}</code> не е регистриран.</>}
        {view.kind === "ok" && !assemblyId && <>Не е посочено събрание.</>}
        {view.kind === "ok" && assemblyId && (
          <>
            <Link href={`/entrance/assembly?entrance=${view.entrance.id}&assembly=${assemblyId}`}>← към събранието</Link>{" · "}
            <Link href={`/entrance/assembly/documents?entrance=${view.entrance.id}&assembly=${assemblyId}`}>документи за печат</Link>
            {!m && <div className="as-refused" role="alert">{unansweredBy(read, "протокола")}</div>}
            {m && state && (
              <>
                <div className="acct-title">Протокол от заседание {m.sessionNo} · {day(m.date)} · {m.place}</div>
                <div><span className={`badge ${state.complete ? "green" : "crit"}`}>{state.complete ? "пълен" : "непълен"}</span> {state.line}</div>
                <div>Представени идеални части: {m.representedPct ? `${m.representedPct}%` : "не са претеглени"} · орган: {m.decidingBody}</div>
                <div className="acct-title" style={{ marginTop: 12 }}>Присъствие</div>
                {m.attendance.length === 0 ? <div>Няма вписано присъствие.</div> : (
                  <ul>{m.attendance.map((l) => (
                    <li key={l.attendanceId}>{id8(l.attendeePartyId)} · {CHANNEL[l.channel] ?? l.channel} · {partsOf(l.idealParts)}{!l.counted && " · не се брои"}{l.represents.length > 0 && <> · представлява {l.represents.map((p) => <span key={p}>{id8(p)} </span>)}</>}</li>
                  ))}</ul>
                )}
                <div className="acct-title" style={{ marginTop: 12 }}>Дневен ред, гласове и решения</div>
                <ol>{m.agenda.map((i) => (
                  <li key={i.agendaItemId} value={i.ordinal}>
                    {i.text}
                    <div>{i.votes ? `представени ${i.votes.represented}% · за ${i.votes.tallyFor}% · против ${i.votes.tallyAgainst}% · въздържали се ${i.votes.tallyAbstain}%` : "няма гласуване по точката"}</div>
                    <div>{i.decision ? <>решение: {i.decision.outcome} · {i.decision.result} · <span className="mono">{i.decision.majorityRuleId}</span></> : "няма взето решение"}</div>
                  </li>
                ))}</ol>
              </>
            )}
          </>
        )}
      </div>
    </>
  );
}
