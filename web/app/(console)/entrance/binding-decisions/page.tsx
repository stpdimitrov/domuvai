import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL, type Schemas } from "@/lib/api/client";
import { lineOf } from "@/lib/bindingDecisions";
import { entranceAt, reach } from "@/lib/console";
import { openWorks, planLines } from "@/lib/outstanding";
import { unanswered, unansweredBy } from "@/lib/refusal";
import NoEntrance from "@/app/(console)/NoEntrance";

export const metadata: Metadata = { title: "История на решенията — Етаж" };

const NOTE = { padding: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" };

// Rule: PM-ORG-012
function Decision({ decision }: { decision: Schemas["BindingDecision"] }) {
  const line = lineOf(decision);
  return (
    <article className="co-card as-facts" style={{ margin: "16px 24px" }}>
      <div><span className="num">{line.day}</span> <span className={`badge ${line.standing.kind}`}>{line.standing.text}</span></div>
      <div style={{ whiteSpace: "pre-line" }}>{line.text}</div>
      <div><span className="k">Източник</span>{line.source}</div>
      <div><span className="k">Резултат</span>{line.adopted}</div>
    </article>
  );
}

/**
 * The entrance's decision history (WEB-75): what binds whoever holds a unit there now. One screen, one server-side read
 * (ADR-011), every decision in the API's order. Who may read it is the API's (PM-SEC-001); a refusal is shown in its
 * words, never as an empty history.
 */
// Rule: PM-ORG-012
export default async function BindingDecisionsPage({ searchParams }: { searchParams: Promise<{ entrance?: string }> }) {
  const view = await entranceAt((await searchParams).entrance);
  const path = { entranceId: view.kind === "ok" ? view.entrance.id : "" };
  const [listed, plans, works] = view.kind === "ok"
    ? await Promise.all([
        reach(() => api.GET("/api/registry/entrances/{entranceId}/binding-decisions", { params: { path } })),
        reach(() => api.GET("/api/maintenance/entrances/{entranceId}/repair-plans", { params: { path } })),
        reach(() => api.GET("/api/maintenance/entrances/{entranceId}/work-orders", { params: { path } })),
      ])
    : [null, null, null];
  const plan = plans?.data ? planLines(plans.data) : null;
  const open = works?.data ? openWorks(works.data) : [];
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill">
            <span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span>
          </span>
          <span className="meta">История на решенията</span>
        </div>
      </div>
      {view.kind === "ok" ? (
        <>
          <div style={NOTE}>Решенията на общото събрание обвързват и следващите собственици, ползватели и обитатели.</div>
          {!listed?.data && <div className="as-refused" role="alert" style={{ margin: "16px 24px" }}>{unansweredBy(listed, "решенията на входа")}</div>}
          {listed?.data?.length === 0 && <div style={NOTE}>Входът няма записани решения на общото събрание.</div>}
          {listed?.data?.map((d) => <Decision key={d.id} decision={d} />)}
          <section className="co-card as-facts" style={{ margin: "16px 24px" }}>
            <div className="acct-title">План за ремонти в сила</div>
            {!plans?.data ? <div className="as-refused" role="alert">{unansweredBy(plans, "плана за ремонти")}</div>
              : !plan ? <div>Няма приет план за ремонти.</div>
              : <><div>{plan.title}</div><ul>{plan.items.map((i) => <li key={i.key}>{i.text}</li>)}</ul></>}
          </section>
          <section className="co-card as-facts" style={{ margin: "16px 24px" }}>
            <div className="acct-title">Незавършени ремонти</div>
            {!works?.data ? <div className="as-refused" role="alert">{unansweredBy(works, "ремонтните поръчки")}</div>
              : open.length === 0 ? <div>Няма незавършени ремонти.</div>
              : <ul>{open.map((w) => <li key={w.id}>{w.text} — {w.state}</li>)}</ul>}
          </section>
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
