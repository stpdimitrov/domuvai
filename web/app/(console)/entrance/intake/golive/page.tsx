import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL } from "@/lib/api/client";
import { entranceAt, reach } from "@/lib/console";
import { gateWords, recordWords, type Reproduction, type Verdict } from "@/lib/golive";
import { unanswered, unansweredBy } from "@/lib/refusal";
import NoEntrance from "@/app/(console)/NoEntrance";
import { passedDecisions } from "../../charges/decisions";
import IntakeForm from "../IntakeForm";

export const metadata: Metadata = { title: "Проверка преди реално начисляване — Етаж" };

/**
 * The go-live check (ADR-012 §7): the entrance's recorded reproductions of its fee sheet, whether they open real
 * billing, and the form that records a new one — the intake's own steps (upload, columns, tariff), ending in a record.
 * Who may read and record is the API's (the manager or the board, G-1); a refusal is shown in its words.
 */
// Rule: PM-FEE-014, PM-SEC-001
export default async function GoLivePage({ searchParams }: { searchParams: Promise<{ entrance?: string }> }) {
  const view = await entranceAt((await searchParams).entrance);
  const ok = view.kind === "ok" ? view : null;
  const answer = ok ? await reach(() => api.GET("/api/intake/entrances/{entranceId}/fee-sheet/reproductions", { params: { path: { entranceId: ok.entrance.id } } })) : null;
  const verdict = ok ? await reach(() => api.GET("/api/intake/entrances/{entranceId}/fee-sheet/go-live", { params: { path: { entranceId: ok.entrance.id } } })) : null;
  // Rule: PM-FEE-010 — the business multiple is sent with a decision the entrance passed
  const offered = ok ? await passedDecisions(ok.entrance.id) : { passed: [] };
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill">
            <span className="name">{ok ? ok.entrance.label : "—"}</span>
          </span>
          <Link href={ok ? `/entrance/intake?entrance=${encodeURIComponent(ok.entrance.id)}` : "/entrance/intake"} className="meta">Внасяне на таблица /</Link>
          <span className="meta">Проверка преди реално начисляване</span>
        </div>
      </div>
      <div style={{ padding: "16px 24px" }}>
        <div style={{ background: "#FFFFFF", border: "1px solid #DEDDD9", padding: "16px 18px", font: "400 13px/1.6 'IBM Plex Sans'" }}>
          {ok ? (
            <>
              {!answer && <p>Бекендът не отговаря на <code>{API_URL}</code>. Стартирайте го (<code>app/</code>) и опреснете страницата.</p>}
              {answer && !answer.data && <p role="alert">{unansweredBy(answer, "възпроизвежданията")}</p>}
              {verdict?.data && <Gate verdict={verdict.data} />}
              {answer?.data && !verdict?.data && <p role="alert">{verdict ? unansweredBy(verdict, "проверката") : "Проверката не получи отговор. Опреснете страницата."}</p>}
              {answer?.data && <Records records={answer.data} />}
              <div className="acct-title" style={{ margin: "16px 0 8px" }}>Ново възпроизвеждане</div>
              <IntakeForm entrance={ok.entrance.id} offered={offered} golive />
            </>
          ) : (
            <>
              {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>. Стартирайте го (<code>app/</code>) и опреснете страницата.</>}
              {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
              {view.kind === "none" && <NoEntrance />}
              {view.kind === "unknown" && <>Входът <code>{view.id}</code> не е регистриран.</>}
            </>
          )}
        </div>
      </div>
    </>
  );
}

// Rule: PM-FEE-014
function Gate({ verdict }: { verdict: Verdict }) {
  return <div className="acct-title" role="status">{gateWords(verdict)}</div>;
}

// Rule: PM-FEE-014
function Records({ records }: { records: Reproduction[] }) {
  return (
    <>
      {records.length === 0 && <p>Няма записано възпроизвеждане.</p>}
      {records.map((r) => {
        const w = recordWords(r);
        return (
          <div key={r.id} style={{ borderTop: "1px solid #DEDDD9", padding: "8px 0" }}>
            <div>{w.when} · период {r.period} · таблица (SHA-256) <code>{w.sheet}</code></div>
            <div>{w.verdict}</div>
            {w.coverage.map((line) => <div key={line}>{line}</div>)}
            {w.differences.length > 0 && (
              <table>
                <thead><tr><th>Обект</th><th>По таблицата</th><th>По системата</th><th>Разлика</th></tr></thead>
                <tbody>
                  {w.differences.map((d, i) => (
                    <tr key={i}><td>{d.unit}</td><td className="num">{d.theirs}</td><td className="num">{d.ours}</td><td className="num">{d.delta}</td></tr>
                  ))}
                </tbody>
              </table>
            )}
            {w.violations.map((v, i) => <div key={i} className="as-refused">{v}</div>)}
            {w.warnings.map((v, i) => <div key={i}>{v}</div>)}
          </div>
        );
      })}
    </>
  );
}
