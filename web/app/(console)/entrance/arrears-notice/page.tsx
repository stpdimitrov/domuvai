import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL } from "@/lib/api/client";
import { entranceAt, isDay, reach } from "@/lib/console";
import { dayOf, noticeOf } from "@/lib/registers";
import { unanswered, unansweredBy } from "@/lib/refusal";
import NoEntrance from "@/app/(console)/NoEntrance";

export const metadata: Metadata = { title: "Обявление за задълженията — Етаж" };

const NOTE = { padding: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" };
const CARD = { margin: "16px 24px" };

/**
 * What may be posted at the entrance about its arrears (WEB-114): the designations of the units that owe, only where
 * the internal rules in force permit it, else a line saying they do not. The page holds no name and no amount — the
 * answer it reads has neither. A refusal is shown in the API's words, never as "no unit owes".
 */
// Rule: PM-DEBT-011
export default async function ArrearsNoticePage({ searchParams }: { searchParams: Promise<{ entrance?: string; on?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const on = isDay(asked.on) ? asked.on : undefined;   // no day: the API's Sofia today (PM-SYS-004)
  const read = view.kind === "ok"
    ? await reach(() => api.GET("/api/money/entrances/{entranceId}/arrears-notice", { params: { path: { entranceId: view.entrance.id }, query: { on } } }))
    : null;
  const notice = read?.data && noticeOf(read.data);
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill">
            <span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span>
          </span>
          <span className="meta">Обявление за задълженията</span>
        </div>
      </div>
      {view.kind === "ok" ? (
        <>
          <div style={NOTE}>На публично място се поставят само означенията на обектите, и само ако правилникът за вътрешния ред го позволява — без имена и без суми (PM-DEBT-011).</div>
          <form method="get" action="/entrance/arrears-notice" className="as-form" style={CARD}>
            <input type="hidden" name="entrance" value={view.entrance.id} />
            <label>Към дата<input type="date" name="on" defaultValue={on ?? ""} /></label>
            <div className="wide"><button type="submit" className="chip">Покажи</button></div>
          </form>
          {!read?.data && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(read, "обявлението за задълженията")}</div>}
          {read?.data && notice && (
            <section className="co-card" style={CARD}>
              <div>Към <span className="num">{dayOf(read.data.on)}</span> · {notice.basis}</div>
              <div className="acct-title">{notice.text}</div>
              {notice.permitted && <ul>{notice.units.map((u) => <li key={u}>{u}</li>)}</ul>}
            </section>
          )}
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
