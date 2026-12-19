import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL } from "@/lib/api/client";
import { entranceAt, eur, reach } from "@/lib/console";
import { fundFigures, gapLine, yearLine } from "@/lib/fundPlan";
import { unanswered, unansweredBy } from "@/lib/refusal";
import MeasureForm from "./MeasureForm";
import NoEntrance from "@/app/(console)/NoEntrance";

export const metadata: Metadata = { title: "Достатъчност на фонда — Етаж" };

const BOX = { margin: "16px 24px", background: "#FFFFFF", border: "1px solid #DEDDD9", padding: "16px 18px", font: "400 13px/1.6 'IBM Plex Sans'" } as const;

/**
 * The fund planned against the technical passport (WEB-107). One screen, one server-side aggregation (ADR-011): the
 * fund's balance, committed and available, each shown (PM-FUND-009), and the API's projection year by year against the
 * passport's remedial measures, with the first underfunded year and the largest gap (PM-FUND-011), and the assumptions
 * it states. Every figure is the API's; the web projects nothing. Reading is the API's call (read as the fund is), its
 * refusal shown in its words; the measure form is shown to everyone signed in and recording is the API's call too.
 */
// Rule: PM-FUND-011, PM-FUND-009, PM-SEC-001
export default async function AdequacyPage({ searchParams }: { searchParams: Promise<{ entrance?: string; recorded?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const loaded = view.kind === "ok"
    ? await reach(() => Promise.all([
      api.GET("/api/money/entrances/{entranceId}/fund", { params: { path: { entranceId: view.entrance.id } } }),
      api.GET("/api/money/entrances/{entranceId}/fund/adequacy", { params: { path: { entranceId: view.entrance.id } } }),
    ]))
    : null;
  const [fund, adequacy] = loaded ?? [null, null];
  const a = adequacy?.data;
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill">
            <span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span>
          </span>
          <span className="meta">Достатъчност на фонда · технически паспорт</span>
        </div>
      </div>
      {view.kind === "ok" ? (
        <>
          {!loaded && <div className="as-refused" role="alert" style={BOX}>Бекендът не отговаря на <code>{API_URL}</code>.</div>}
          {asked.recorded && <div style={BOX} role="status">Мярката {asked.recorded} е записана.</div>}
          {fund && !fund.data && <div className="as-refused" role="alert" style={BOX}>{unansweredBy(fund, "фонда")}</div>}
          {fund?.data && (
            <div style={BOX} role="region" aria-label="Фонд">
              <div className="acct-title">Фонд „Ремонт и обновяване“</div>
              <div>{fundFigures(fund.data).map((f) => `${f.label} ${f.value}`).join(" · ")}</div>
              <div className="as-hint">Разполагаемото е салдото без поетите, още неплатени разходи — двете не са едно и също.</div>
            </div>
          )}
          {adequacy && !a && <div className="as-refused" role="alert" style={BOX}>{unansweredBy(adequacy, "плана на фонда")}</div>}
          {a && (
            <div style={BOX} role="region" aria-label="План">
              <div className="acct-title">План по години от {a.from} · {a.unitsCounted} обекта</div>
              <div className={a.firstUnderfundedYear == null ? undefined : "as-refused"} role="status">{gapLine(a)}</div>
              <ul style={{ margin: "6px 0", paddingLeft: 18 }}>
                {a.years.map((y) => <li key={y.year}>{y.year}: {yearLine(y)}</li>)}
              </ul>
              <div className="acct-title" style={{ marginTop: 10 }}>Мерки</div>
              {a.measures.length === 0 && <div className="as-hint">Няма записани мерки от техническия паспорт.</div>}
              <ul style={{ margin: "6px 0", paddingLeft: 18 }}>
                {a.measures.map((m) => (
                  <li key={m.code}>{m.plannedYear} · {m.code} · {m.title} · прогноза {eur(m.costMinor)} · платено {eur(m.disbursedMinor)} · остава {eur(m.remainingMinor)}</li>
                ))}
              </ul>
              <div className="as-hint">Допускания на системата: {a.assumptions.join("; ")}.</div>
            </div>
          )}
          <MeasureForm entrance={view.entrance.id} />
        </>
      ) : (
        <div style={BOX}>
          {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>. Стартирайте го (<code>app/</code>) и опреснете страницата.</>}
          {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
          {view.kind === "none" && <NoEntrance />}
          {view.kind === "unknown" && <>Входът <code>{view.id}</code> не е регистриран.</>}
        </div>
      )}
    </>
  );
}
