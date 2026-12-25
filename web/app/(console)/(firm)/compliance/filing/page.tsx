import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL } from "@/lib/api/client";
import { entranceAt, reach } from "@/lib/console";
import { unanswered, unansweredBy } from "@/lib/refusal";
import { packetRows } from "@/lib/complianceReads";
import { FILING_TERMS, filingRow } from "@/lib/filingTasks";
import NoEntrance from "@/app/(console)/NoEntrance";

export const metadata: Metadata = { title: "Пакет за общината — Етаж" };

const BODY = { margin: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" } as const;
const DIM = { color: "#6B6F6C" };
const ROW = { display: "grid", gridTemplateColumns: "1.2fr 2fr", gap: 12, padding: "10px 16px", borderTop: "1px solid #EEEDE9", font: "400 12.5px/1.5 'IBM Plex Sans'" } as const;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * The packet of one open municipal filing task (WEB-105, чл. 47е ал. 1 ЗУЕС), as of its election day: each of the five elements
 * present, or missing with the API's reason. The entrance's filing tasks are listed as the API serves them (WEB-106, Rule:
 * PM-REG-001: each election's task with its hard due day and its packet, the evidence slot), each linking to its packet
 * (`?task=`); a stored protocol is named by `?protocol=`. A 404 (no open filing task) or 403 is the API's words.
 */
// Rule: PM-REG-003, PM-REG-001, PM-REG-002
export default async function FilingPacketPage({ searchParams }: { searchParams: Promise<{ entrance?: string; task?: string; protocol?: string }> }) {
  const query = await searchParams;
  const view = await entranceAt(query.entrance);
  const task = UUID.test(query.task ?? "") ? query.task! : undefined;
  const protocol = UUID.test(query.protocol ?? "") ? query.protocol : undefined;
  const tasks = view.kind === "ok" ? await reach(() => api.GET("/api/compliance/entrances/{entranceId}/filings", { params: { path: { entranceId: view.entrance.id } } })) : null;
  const answer = view.kind === "ok" && task
    ? await reach(() => api.GET("/api/compliance/entrances/{entranceId}/filings/{taskId}/packet", {
        params: { path: { entranceId: view.entrance.id, taskId: task }, query: protocol ? { protocolDocumentId: protocol } : {} },
      }))
    : null;
  const packet = answer?.data ? packetRows(answer.data) : null;
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/compliance" className="crumb">Съответствие /</Link>
          <span className="entrance-pill"><span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span></span>
          <span className="meta">Пакет за подаване в общината</span>
        </div>
        {packet && <span className={`badge ${packet.complete ? "green" : "crit"}`}>{packet.complete ? "пакетът е пълен" : "пакетът не е пълен"}</span>}
      </div>
      {view.kind !== "ok" ? (
        <div style={BODY}>
          {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>. Стартирайте го (<code>app/</code>) и опреснете страницата.</>}
          {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
          {view.kind === "none" && <NoEntrance />}
          {view.kind === "unknown" && <>Входът <code>{view.id}</code> не е регистриран.</>}
        </div>
      ) : (
        <>
          <div style={BODY}>
            <div className="acct-title">Задачи за подаване в общината</div>
            {!tasks && <div className="as-refused" role="alert">Бекендът не отговаря на <code>{API_URL}</code>.</div>}
            {tasks && !tasks.data && <div className="as-refused" role="alert">{unansweredBy(tasks, "задачите за подаване")}</div>}
            {tasks?.data?.length === 0 && <div>Няма задача за подаване.</div>}
            <div data-terms style={DIM}>{FILING_TERMS}</div>
            <ul>
              {tasks?.data?.map((t) => filingRow(t, view.entrance.id)).map((r) => (
                <li key={r.key} data-filing={r.key}>
                  <Link href={r.href}>{r.what}</Link> · <span style={r.overdue ? { color: "#8E2318" } : undefined}>{r.due}</span>{r.packet && <> · {r.packet}</>} · {r.rule}{r.key === task && <> · показана</>}
                  <div style={DIM}>{r.terms.map((l) => <div key={l}>{l}</div>)}</div>
                </li>
              ))}
            </ul>
          </div>
          {task && (
            <form method="get" action="/compliance/filing" style={{ ...BODY, display: "flex", gap: 8, flexWrap: "wrap", alignItems: "end" }}>
              <input type="hidden" name="entrance" value={view.entrance.id} />
              <input type="hidden" name="task" value={task} />
              <label>Протокол (документ, по избор)<br /><input name="protocol" defaultValue={protocol ?? ""} pattern={UUID.source.slice(1, -1)} size={38} /></label>
              <button type="submit" className="chip">Покажи пакета</button>
            </form>
          )}
          {!task && <div style={{ ...BODY, ...DIM }}>Изберете задача, за да видите пакета ѝ.</div>}
          {task && !answer?.data && <div className="as-refused" role="alert" style={BODY}>{unansweredBy(answer, "пакета на задачата")}</div>}
          {packet && answer?.data && (
            <div style={{ margin: "0 24px", background: "#FFFFFF", border: "1px solid #DEDDD9" }}>
              {packet.rows.map((r) => (
                <div key={r.key} style={ROW}>
                  <div style={{ fontWeight: 500 }}>{r.label}</div>
                  <div>
                    <span style={r.present ? undefined : { color: "#8E2318" }}>{r.state}</span>
                    {r.notCheckable && <div style={DIM}>Не може да се провери: {r.notCheckable}</div>}
                  </div>
                </div>
              ))}
              <div style={{ ...ROW, ...DIM }}>към {answer.data.legalDate} · {answer.data.ruleId}</div>
            </div>
          )}
        </>
      )}
    </>
  );
}
