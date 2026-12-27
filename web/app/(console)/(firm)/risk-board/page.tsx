import type { Metadata } from "next";
import Link from "next/link";
import { redirect } from "next/navigation";
import { api, API_URL } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { boardState, type Cell } from "@/lib/riskBoard";

export const metadata: Metadata = { title: "Рискове по входове — Етаж" };

const BOX = { background: "#FFFFFF", border: "1px solid #DEDDD9", padding: "16px 18px", margin: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" };
const TONE = { risk: { color: "#8E2318", fontWeight: 500 }, plain: {}, unknown: { color: "#6B6F6C", fontStyle: "italic" } };

const date = (iso: string) => iso.split("-").reverse().join(".");

/** The firm's risk board (Rule: PM-PMC-011): the API ranks, the page shows. */
export default async function RiskBoardPage() {
  const view = boardState(await reach(() => api.GET("/api/compliance/risk-board")));   // Rule: PM-PMC-011, PM-PMC-007
  if (view.kind === "not-offered") redirect("/portfolio");                              // Rule: PM-PMC-014 — no firm, no board

  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <span className="title">Рискове по входове</span>
          {view.kind === "ok" && (
            <>
              <span className="divider" />
              <span className="meta">към <span style={{ fontVariantNumeric: "tabular-nums" }}>{date(view.on)}</span></span>
            </>
          )}
        </div>
      </div>

      {view.kind === "down" && <div style={BOX}>Бекендът не отговаря на <code>{API_URL}</code>. Стартирайте го (<code>app/</code>) и опреснете страницата.</div>}
      {view.kind === "failed" && <div style={BOX}>API отказа таблото на риска: {view.message}</div>}
      {view.kind === "not-delegated" && (
        <div style={BOX}>
          Нямате достъп до таблото на риска. Договорът за управление трябва изрично да делегира таблото на фирмата, а вие трябва да сте назначени за входа.
          <div style={{ color: "#6B6F6C", marginTop: 6 }}>{view.message}</div>
        </div>
      )}
      {view.kind === "ok" && (
        <>
          <div style={{ padding: "12px 24px 0", font: "400 11.5px/1.4 'IBM Plex Mono', monospace", color: "#6B6F6C" }}>
            подредбата е на системата: просрочени задачи, после мандати, после минимума на фонда, после дължимото · неизвестното стои преди известното
            <br />
            мандати: с последен ден този месец или изтекли, но още действащи · дължимо: всичко с настъпил падеж
          </div>
          <div className="pf-card" style={{ margin: "14px 24px 24px" }}>
            <div className="rb-grid pf-head">
              <div className="num">№</div>
              <div>Вход</div>
              <div>Просрочени задачи</div>
              <div>Изтичащи мандати</div>
              <div>Минимум на фонда</div>
              <div className="num">Дължимо</div>
            </div>
            {view.rows.map((r) => (
              <div key={r.entranceId} className="rb-grid pf-row">
                <div className="num">{r.rank}</div>
                <div className="ellipsis">
                  <Link href={`/entrance?entrance=${r.entranceId}`} style={{ color: "inherit", textDecoration: "none", fontWeight: 500 }}>{r.label}</Link>
                </div>
                <Fact cell={r.overdue} />
                <Fact cell={r.mandates} />
                <Fact cell={r.fund} />
                <Fact cell={r.due} num />
              </div>
            ))}
          </div>
        </>
      )}
    </>
  );
}

function Fact({ cell, num }: { cell: Cell; num?: boolean }) {
  return (
    <div className={num ? "num" : undefined}>
      <span style={TONE[cell.tone]}>{cell.text}</span>
      {cell.detail && <div style={{ color: "#6B6F6C", font: "400 11px/1.4 'IBM Plex Sans'" }}>{cell.detail}</div>}
    </div>
  );
}
