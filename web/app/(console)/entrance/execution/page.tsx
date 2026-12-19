import { randomUUID } from "node:crypto";
import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL, type Schemas } from "@/lib/api/client";
import { entranceAt, reach } from "@/lib/console";
import { staysOf } from "@/lib/assemblyRecords";
import { actWords, day, dueOf, sourceOf, statusOf } from "@/lib/execution";
import { unanswered, unansweredBy } from "@/lib/refusal";
import NoEntrance from "@/app/(console)/NoEntrance";
import CourtActForm from "./CourtActForm";

export const metadata: Metadata = { title: "Изпълнение на решенията — Етаж" };

const NOTE = { padding: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" };

// Rule: PM-GA-025, PM-GA-024
function Task({ task, entrance }: { task: Schemas["ExecutionTaskView"]; entrance: string }) {
  const due = dueOf(task);
  const status = statusOf(task.status);
  const source = sourceOf(task, entrance);
  return (
    <article className="co-card as-facts" style={{ margin: "16px 24px" }}>
      <div><strong>{task.subject}</strong> {source.origin && <span className="meta">{source.origin}</span>} <span className={`badge ${status.kind}`}>{status.text}</span></div>
      <div><span className="k">{due.label}</span><span className="num">{due.dueOn}</span></div>
      {due.resumed && (
        <div><span className="k">След спиране</span>добавени дни: {due.resumed.stayedDays} · срок при обявяването: {due.resumed.postedDueOn}</div>
      )}
      {task.statedTerm && <div><span className="k">Срок по решението</span>{day(task.statedTerm)}</div>}
      <div><span className="k">Основание</span><span className="mono" title={due.basisHash}>{due.basis}</span> · каталог {due.lawVersion}</div>
      {task.courtActs.length > 0 && (
        <div>
          <span className="k">Съдебни актове</span>
          <ul style={{ margin: "4px 0", paddingLeft: 18 }}>{task.courtActs.map((a) => <li key={a.id}>{actWords(a)}</li>)}</ul>
        </div>
      )}
      <div><Link href={source.href}>{source.text}</Link></div>
      <CourtActForm entrance={entrance} task={task.id} mintedKey={randomUUID()}
        stays={staysOf(task.courtActs).map((a) => ({ id: a.id, label: actWords(a) }))} />
    </article>
  );
}

/**
 * The entrance's execution tasks (WEB-74). One screen, one server-side read (ADR-011), in the API's order. Who may read
 * them is the API's (PM-SEC-001); a refusal is shown in its words, never as an empty list.
 */
// Rule: PM-GA-025
export default async function ExecutionPage({ searchParams }: { searchParams: Promise<{ entrance?: string }> }) {
  const view = await entranceAt((await searchParams).entrance);
  const listed = view.kind === "ok"
    ? await reach(() => api.GET("/api/assembly/entrances/{entranceId}/execution-tasks", { params: { path: { entranceId: view.entrance.id } } }))
    : null;
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill">
            <span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span>
          </span>
          <span className="meta">Изпълнение на решенията</span>
        </div>
      </div>
      {view.kind === "ok" ? (
        <>
          {!listed?.data && <div className="as-refused" role="alert" style={{ margin: "16px 24px" }}>{unansweredBy(listed, "задачите за изпълнение")}</div>}
          {listed?.data?.length === 0 && <div style={NOTE}>Входът няма задачи за изпълнение. Задача се открива за прието решение, когато протоколът бъде обявен.</div>}
          {listed?.data?.map((t) => <Task key={t.id} task={t} entrance={view.entrance.id} />)}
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
