import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL } from "@/lib/api/client";
import { entranceAt, isPeriod, monthName, reach, shiftPeriod, thisPeriod } from "@/lib/console";
import { bookRow, standing, unposted } from "@/lib/monthlyReport";
import { unanswered, unansweredBy } from "@/lib/refusal";
import NoEntrance from "@/app/(console)/NoEntrance";
import { IssueForm, PostingForm } from "./Forms";

export const metadata: Metadata = { title: "Месечни отчети — Етаж" };

const NOTE = { padding: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" };
const CARD = { margin: "16px 24px" };
const today = () => new Intl.DateTimeFormat("en-CA", { timeZone: "Europe/Sofia" }).format(new Date());

/**
 * The entrance's monthly income and expense reports, beside its income and expenses book (WEB-94). One server-side read
 * of the book (ADR-011) for twelve ended months, the last one asked (`?to=`) or the last ended. Rule: PM-REG-009 — each
 * month says whether its report is issued and posted; one not posted is flagged; an ended month with none offers to issue
 * it, an issued one to record its posting. Rule: PM-REG-010 — each month's totals as the journal holds them, and whether
 * they match its report exactly, the API's. A refusal is shown in the API's words, never as an empty book.
 */
// Rule: PM-REG-009, PM-REG-010
export default async function ReportsPage({ searchParams }: { searchParams: Promise<{ entrance?: string; to?: string; done?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const lastEnded = shiftPeriod(thisPeriod(), -1);
  const to = isPeriod(asked.to) && asked.to <= lastEnded ? asked.to : lastEnded;
  const from = shiftPeriod(to, -11);
  const book = view.kind === "ok"
    ? await reach(() => api.GET("/api/money/entrances/{entranceId}/income-expense-book", { params: { path: { entranceId: view.entrance.id }, query: { from, to } } }))
    : null;
  const at = (month: string) => `/entrance/reports?entrance=${view.kind === "ok" ? view.entrance.id : ""}&to=${month}`;
  const months = book?.data ? [...book.data].reverse() : [];   // the newest first
  const flagged = book?.data ? unposted(book.data) : [];
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill"><span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span></span>
          <span className="meta">Месечни отчети и книга за приходите и разходите</span>
        </div>
      </div>
      {view.kind === "ok" ? (
        <>
          <div style={NOTE}>
            Управителят обявява на видно, общодостъпно място месечен отчет за приходите и разходите (чл. 23 ЗУЕС, PM-REG-009) и
            води книгата за приходите и разходите заедно с отчетите (PM-REG-010). Издаденият отчет е замразен с основанието си.
          </div>
          <div style={NOTE}>
            <Link href={at(shiftPeriod(to, -12))} className="chip">← по-рано</Link> <span>{monthName(from)} – {monthName(to)}</span>{" "}
            {to < lastEnded && <Link href={at(shiftPeriod(to, 12) <= lastEnded ? shiftPeriod(to, 12) : lastEnded)} className="chip">по-късно →</Link>}
          </div>
          {typeof asked.done === "string" && isPeriod(asked.done) && <div role="status" style={NOTE}>Обявяването на отчета за {monthName(asked.done)} е записано.</div>}
          {!book?.data ? (
            <div className="as-refused" role="alert" style={CARD}>{unansweredBy(book, "книгата за приходите и разходите")}</div>
          ) : (
            <section className="co-card" style={CARD}>
              <div className="acct-title">Книга за приходите и разходите</div>
              {flagged.length > 0 && (
                <div className="as-refused" role="alert" data-unposted="">
                  Без обявен отчет: {flagged.map(monthName).join(", ")}
                </div>
              )}
              <table className="wide" data-book="">
                <thead><tr><th>Месец</th><th>Приходи</th><th>Разходи</th><th>Отчет</th><th>Книгата спрямо отчета</th><th></th></tr></thead>
                <tbody>
                  {months.map((m) => {
                    const month = m.figures.month;
                    const r = bookRow(m);
                    const s = standing(m);
                    return (
                      <tr key={month} id={`m-${month}`}>
                        <td>{monthName(month)}</td>
                        <td className="num">{r.income}</td><td className="num">{r.expense}</td>
                        <td>{s === "MISSING" ? r.standing : <Link href={`/entrance/reports/report?entrance=${view.entrance.id}&month=${month}`}>{r.standing}</Link>}</td>
                        <td>{r.matches}</td>
                        <td>
                          {s === "MISSING" && <IssueForm entrance={view.entrance.id} month={month} />}
                          {s === "ISSUED" && <PostingForm entrance={view.entrance.id} month={month} today={today()} />}
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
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
