import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL } from "@/lib/api/client";
import { entranceAt, reach } from "@/lib/console";
import { unanswered, unansweredBy } from "@/lib/refusal";
import { deviationRows, registerRows, riskRows, RANGES_UNVERIFIED } from "@/lib/complianceReads";
import NoEntrance from "@/app/(console)/NoEntrance";

export const metadata: Metadata = { title: "Съответствие на входа — Етаж" };

const BODY = { margin: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" } as const;
const DIM = { color: "#6B6F6C" };
const HEADING = { margin: "20px 24px 0", font: "500 10px/1 'IBM Plex Sans'", letterSpacing: ".14em", textTransform: "uppercase" as const, color: "#6B6F6C" };
const ROW = { display: "grid", gap: 12, padding: "10px 16px", borderTop: "1px solid #EEEDE9", font: "400 12.5px/1.5 'IBM Plex Sans'" } as const;
const CARD = { margin: "12px 24px 0", background: "#FFFFFF", border: "1px solid #DEDDD9" } as const;

/**
 * One entrance's compliance reports (WEB-105), three reads of the compliance module, server-side (ADR-011): the documented
 * deviations, the penalty risk register and the records-of-processing register. Each read fails alone and says how, in
 * the API's words; who may read is the API's (403 to anyone but the manager, the board and the controller). The web
 * computes nothing: rows, states, sums and bases are the API's. A filing task's packet is on /compliance/filing.
 */
// Rule: PM-SYS-006, PM-SYS-009, PM-SEC-005
export default async function EntranceCompliancePage({ searchParams }: { searchParams: Promise<{ entrance?: string }> }) {
  const view = await entranceAt((await searchParams).entrance);
  const path = view.kind === "ok" ? { entranceId: view.entrance.id } : null;
  const [deviations, risks, register] = path
    ? await Promise.all([
        reach(() => api.GET("/api/compliance/entrances/{entranceId}/deviations", { params: { path } })),            // Rule: PM-SYS-006
        reach(() => api.GET("/api/compliance/entrances/{entranceId}/penalty-risks", { params: { path } })),         // Rule: PM-SYS-009
        reach(() => api.GET("/api/compliance/entrances/{entranceId}/processing-register", { params: { path } })),   // Rule: PM-SEC-005
      ])
    : [null, null, null];
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/compliance" className="crumb">Съответствие /</Link>
          <span className="entrance-pill"><span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span></span>
          <span className="meta">Отклонения, санкционен риск, регистър на обработванията</span>
        </div>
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
          <div style={HEADING}>Документирани отклонения от законови предпоставки</div>
          <div style={CARD}>
            {!deviations?.data ? <div className="as-refused" role="alert" style={ROW}>{unansweredBy(deviations, "отклоненията на входа")}</div>
              : deviations.data.length === 0 ? <div style={{ ...ROW, ...DIM }}>Няма записано отклонение.</div>
              : deviationRows(deviations.data).map((d) => (
                <div key={d.key} style={{ ...ROW, gridTemplateColumns: "1.2fr 1fr 1.6fr 1fr" }}>
                  <div style={{ fontWeight: 500 }}>{d.precondition}</div>
                  <div>{d.act}</div>
                  <div>{d.reason}</div>
                  <div style={DIM}>{d.when} · {d.by}</div>
                </div>
              ))}
          </div>

          <div style={HEADING}>Регистър на санкционния риск</div>
          <div style={{ ...BODY, margin: "8px 24px 0" }} className="as-hint">{RANGES_UNVERIFIED}</div>
          <div style={CARD}>
            {!risks?.data ? <div className="as-refused" role="alert" style={ROW}>{unansweredBy(risks, "санкционния риск на входа")}</div>
              : riskRows(risks.data.obligations).map((r) => (
                <div key={r.key} style={{ ...ROW, gridTemplateColumns: "0.8fr 1.4fr 1fr 1.4fr" }}>
                  <div style={{ fontWeight: 500 }}>{r.rule}</div>
                  <div>{r.overdue}</div>
                  <div>{r.provisions}</div>
                  <div>
                    <span className={`badge ${r.tone}`}>{r.exposure}</span>
                    <div style={DIM}>{r.sources}</div>
                    <div style={DIM}>{r.note}</div>
                  </div>
                </div>
              ))}
            {risks?.data && <div style={{ ...ROW, ...DIM }}>към {risks.data.on} · законова версия {risks.data.lawVersion}</div>}
          </div>

          <div style={HEADING}>Регистър на дейностите по обработване на лични данни</div>
          <div style={CARD}>
            {!register?.data ? <div className="as-refused" role="alert" style={ROW}>{unansweredBy(register, "регистъра на обработванията")}</div>
              : registerRows(register.data).map((r) => (
                <div key={r.key} style={{ ...ROW, gridTemplateColumns: "1fr 1.2fr 1.6fr 1.2fr" }}>
                  <div style={{ fontWeight: 500 }}>{r.category}</div>
                  <div style={DIM}>{r.holds}</div>
                  <div>{r.purpose} <span style={DIM}>· {r.rules}</span></div>
                  <div style={r.pending ? { color: "#8E2318" } : undefined}>{r.basis}</div>
                </div>
              ))}
          </div>

          <div style={BODY} className="as-hint">
            Пакетът за общината по задача за подаване е на <Link href={`/compliance/filing?entrance=${view.entrance.id}`}>страницата на пакета</Link>.
          </div>
        </>
      )}
    </>
  );
}
