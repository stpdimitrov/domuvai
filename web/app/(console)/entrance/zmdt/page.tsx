import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL, type Schemas } from "@/lib/api/client";
import { entranceAt, isDay, reach, thisPeriod } from "@/lib/console";
import { citedOf, dayOf, municipalityHint, offersOf } from "@/lib/registers";
import { unanswered, unansweredBy } from "@/lib/refusal";
import NoEntrance from "@/app/(console)/NoEntrance";
import AdoptForm from "./AdoptForm";

export const metadata: Metadata = { title: "Справка по ЗМДТ — Етаж" };

const NOTE = { padding: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" };
const CARD = { margin: "16px 24px" };

// Rule: PM-REG-006
function Lines({ lines, total }: { lines: Schemas["ZmdtStatementLine"][]; total: number }) {
  return (
    <>
      <table className="wide">
        <thead><tr><th>Обект</th><th>Ползватели</th></tr></thead>
        <tbody>{lines.map((l) => <tr key={l.unitId}><td>{l.designation}</td><td className="num">{l.occupants}</td></tr>)}</tbody>
      </table>
      <div>Общо ползватели: <span className="num">{total}</span></div>
    </>
  );
}

/**
 * The year's statement of the number of users under ЗМДТ чл. 67 ал. 15 (WEB-114): its task, what the GA adopted, and a
 * draft generated from the book as of a day that the person names — asked only when named, since the book's reading is
 * logged. Every figure and the due day are the API's; a refusal is shown in its words, never as an empty statement.
 */
// Rule: PM-REG-006
export default async function ZmdtPage({ searchParams }: { searchParams: Promise<{ entrance?: string; year?: string; asOf?: string; done?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const year = Number(typeof asked.year === "string" && /^[1-9]\d{3}$/.test(asked.year) ? asked.year : thisPeriod().slice(0, 4));
  const asOf = isDay(asked.asOf) ? asked.asOf : null;
  const path = { entranceId: view.kind === "ok" ? view.entrance.id : "" };
  const [task, draft, decisions] = view.kind === "ok"
    ? await Promise.all([
        reach(() => api.GET("/api/registry/entrances/{entranceId}/zmdt-statements/{year}", { params: { path: { ...path, year } } })),
        asOf ? reach(() => api.GET("/api/registry/entrances/{entranceId}/zmdt-statements/draft", { params: { path, query: { asOf } } })) : null,
        reach(() => api.GET("/api/registry/entrances/{entranceId}/binding-decisions", { params: { path } })),
      ])
    : [null, null, null];
  const hint = task?.data ? municipalityHint(task.data) : null;
  const at = (y: number) => `/entrance/zmdt?entrance=${path.entranceId}&year=${y}`;
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill">
            <span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span>
          </span>
          <span className="meta">Справка за ползвателите по ЗМДТ</span>
        </div>
      </div>
      {view.kind === "ok" ? (
        <>
          <div style={NOTE}>
            <Link href={at(year - 1)} className="chip">← {year - 1}</Link> <span className="num">{year}</span> <Link href={at(year + 1)} className="chip">{year + 1} →</Link>
            <div>Справка за броя на ползвателите по чл. 67, ал. 15 ЗМДТ. Образецът на общината не се пази в системата: дават се данните, които той изисква.</div>
          </div>
          {asked.done === "adopted" && <div role="status" style={NOTE}>Приетата справка за {year} е записана.</div>}
          {task?.data && (
            <div style={NOTE}>
              {task.data.dueOn ? <>Срок: <span className="num">{dayOf(task.data.dueOn)}</span></> : <>Срок: общинският срок още не е въведен в системата (PM-REG-006).</>}
              {task.data.dueBasis && <div>Основание на срока: <code>{task.data.dueBasis}</code></div>}
              {task.data.dueNote && <div><code>{task.data.dueNote}</code></div>}
              {hint && <div>{hint} <Link href={`/entrance/book?entrance=${path.entranceId}`}>Книга →</Link></div>}
              {task.data.adopted.length === 0 && <div>Още не е приета справка за {year}.</div>}
            </div>
          )}
          {!task?.data && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(task, "справката по ЗМДТ")}</div>}
          {task?.data?.adopted.map((s) => (
            <section key={s.id} className="co-card as-facts" style={CARD}>
              <div className="acct-title">Приета справка за {s.year} към {dayOf(s.asOf)}</div>
              <div><span className="k">Решение</span>{citedOf(decisions?.data ?? [], s.decisionId)}</div>
              <div><span className="k">Основание</span><code>{s.basisHash.slice(0, 12)}</code> · закон {s.lawVersion} · изчисление {s.engineVersion}</div>
              <Lines lines={s.lines} total={s.totalOccupants} />
            </section>
          ))}
          <form method="get" action="/entrance/zmdt" className="as-form" style={CARD}>
            <input type="hidden" name="entrance" value={view.entrance.id} />
            <input type="hidden" name="year" value={year} />
            <label>Ползватели по книгата към<input type="date" name="asOf" defaultValue={asOf ?? ""} required /></label>
            <div className="wide"><button type="submit" className="chip">Състави проект</button></div>
          </form>
          {asOf && draft?.data && (
            <>
              <section className="co-card" style={CARD}>
                <div className="acct-title">Проект на справката към {dayOf(draft.data.asOf)}</div>
                <Lines lines={draft.data.lines} total={draft.data.totalOccupants} />
              </section>
              {!decisions?.data && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(decisions, "решенията на входа")}</div>}
              {decisions?.data && <AdoptForm entrance={view.entrance.id} year={year} asOf={draft.data.asOf} offers={offersOf(decisions.data)} />}
            </>
          )}
          {asOf && !draft?.data && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(draft, "проекта на справката")}</div>}
        </>
      ) : (
        <div style={NOTE}>
          {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>.</>}
          {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
          {view.kind === "none" && <NoEntrance />}
          {view.kind === "unknown" && <>Входът <code>{view.id}</code> не е регистриран.</>}
        </div>
      )}
    </>
  );
}
