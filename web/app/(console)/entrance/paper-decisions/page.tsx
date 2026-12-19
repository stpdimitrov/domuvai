import { randomUUID } from "node:crypto";
import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL } from "@/lib/api/client";
import { entranceAt, reach } from "@/lib/console";
import { paperAnchor } from "@/lib/execution";
import { PAPER_DECISIONS, paperPostingRead } from "@/lib/paperDecision";
import { readLine } from "@/lib/bookRecords";
import { unanswered, unansweredBy } from "@/lib/refusal";
import NoEntrance from "@/app/(console)/NoEntrance";
import PaperDecisionForm from "./PaperDecisionForm";
import PaperPostingForm from "./PaperPostingForm";
import NoticeHistory from "../assembly/NoticeHistory";
import NoticeSendForm from "../assembly/NoticeSendForm";
import PaperRecord from "./PaperRecord";
import CorrectionForm from "./CorrectionForm";

export const metadata: Metadata = { title: "Решения от хартиени протоколи — Етаж" };

const BODY = { margin: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" } as const;

/**
 * The decisions the entrance's general assembly took on paper, and the form that records one (WEB-54). The paper is the
 * original and the page says so; every record names where it is kept (Rule: PM-GA-022, PM-DOC-007). Who may read,
 * who may record and who is told the custodian are the API's (Rule: PM-SEC-001, PM-SEC-002): the form is offered to
 * everyone, and a refusal is shown in the API's words. Each decision shows its protocol's posting as the API reads it, or
 * the form that enters it where the API answers that none is (Rule: PM-GA-020, WEB-92).
 */
// Rule: PM-GA-022, PM-DOC-007, PM-SEC-001, PM-SEC-002, PM-GA-020, PM-PMC-018
export default async function PaperDecisionsPage({ searchParams }: { searchParams: Promise<{ entrance?: string }> }) {
  const { entrance: asked } = await searchParams;
  const view = await entranceAt(asked);
  const path = view.kind === "ok" ? { entranceId: view.entrance.id } : null;
  const [read, unitsRead, reads] = path
    ? await Promise.all([
        reach(() => api.GET("/api/assembly/entrances/{entranceId}/paper-decisions", { params: { path, query: { withSuperseded: true } } })),   // Rule: PM-SEC-004 — the corrected ones too, marked
        reach(() => api.GET("/api/registry/entrances/{entranceId}/units", { params: { path } })),   // Rule: PM-DEBT-010 — the remission mark's units, from the book
        reach(() => api.GET("/api/assembly/entrances/{entranceId}/paper-decisions/reads", { params: { path } })),   // Rule: PM-SEC-004 — who read a custodian
      ])
    : [null, null, null];
  const postings = await Promise.all((read?.data ?? []).map((d) =>   // Rule: PM-GA-020 — each decision's posting, as the API reads it
    reach(() => api.GET("/api/assembly/entrances/{entranceId}/paper-decisions/{paperDecisionId}/protocol-posting", { params: { path: { ...path!, paperDecisionId: d.id } } })).then(paperPostingRead),
  ));
  const deliveries = await Promise.all((read?.data ?? []).map((d) =>   // Rule: PM-PMC-018 — each decision's delivery record, as the API reads it
    reach(() => api.GET("/api/assembly/entrances/{entranceId}/paper-decisions/{paperDecisionId}/notice-deliveries", { params: { path: { ...path!, paperDecisionId: d.id } } })),
  ));
  const units = unitsRead?.data?.map((u) => ({ id: u.id, designation: u.designation })) ?? null;
  const unread = units ? undefined : `${unansweredBy(unitsRead, "обектите на входа")} Обектът за опрощаване се посочва с идентификатора му.`;
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill"><span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span></span>
          <span className="meta">Хартиени протоколи</span>
        </div>
      </div>
      {view.kind === "ok" ? (
        <>
          <div style={BODY}>
            <div className="acct-title">Решения от хартиени протоколи</div>
            <div className="as-hint">
              Оригиналът е хартиеният протокол: пази го управата, а записът тук и всяко сканирано копие не го заместват.
              Вписаното решение може да се посочи при начисления и при разход от фонда.
            </div>
            {!read && <div className="as-refused" role="alert">Бекендът не отговаря на <code>{API_URL}</code>.</div>}
            {read && !read.data && <div className="as-refused" role="alert">{unansweredBy(read, PAPER_DECISIONS)}</div>}
            {read?.data?.length === 0 && <div>Няма вписано решение от хартиен протокол.</div>}
            <ul>
              {read?.data?.map((d, i) => (
                <li key={d.id} id={paperAnchor(d.id)}>
                  <PaperRecord decision={d} units={units} />
                  {postings[i].failed && <div className="as-refused">{postings[i].failed}</div>}
                  {(!d.supersededBy || postings[i].posted) && <PaperPostingForm entrance={view.entrance.id} decision={d.id} mintedKey={randomUUID()} read={postings[i].posted} open={postings[i].open} />}
                  {postings[i].posted && (   // Rule: PM-PMC-018, PM-SYS-007 — once posted: its delivery record, and a send recorded beside it
                    <>
                      <NoticeHistory records={deliveries[i]?.data} failed={deliveries[i]?.data ? undefined : unansweredBy(deliveries[i], "историята на доставката")} />
                      <NoticeSendForm entrance={view.entrance.id} decision={d.id} notices={["PAPER_PROTOCOL"]} mintedKey={randomUUID()} />
                    </>
                  )}
                </li>
              ))}
            </ul>
          </div>
          <PaperDecisionForm entrance={view.entrance.id} mintedKey={randomUUID()} units={units} unread={unread} />
          <CorrectionForm entrance={view.entrance.id} mintedKey={randomUUID()} decisions={(read?.data ?? []).filter((d) => !d.supersededBy).map((d) => d.id)} />
          {reads?.data && (   // Rule: PM-SEC-004 — the API's log of who read a paper decision's custodian; a role it refuses is shown nothing
            <div style={BODY}>
              <div className="acct-title">Кой е чел кой пази оригиналите</div>
              {reads.data.length === 0 ? <div>Няма записано четене.</div> : <ul>{reads.data.map((r) => <li key={r.id}>{readLine(r)}</li>)}</ul>}
            </div>
          )}
        </>
      ) : (
        <div style={BODY}>
          {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>. Стартирайте го (<code>app/</code>) и опреснете страницата.</>}
          {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
          {view.kind === "none" && <NoEntrance />}
          {view.kind === "unknown" && <>Входът <code>{view.id}</code> не е регистриран.</>}
        </div>
      )}
    </>
  );
}
