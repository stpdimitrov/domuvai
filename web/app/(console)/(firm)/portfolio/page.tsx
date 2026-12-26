import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL, type Schemas } from "@/lib/api/client";
import { entrances, eur, inTurn, isDay, reach } from "@/lib/console";
import { unanswered, unansweredBy } from "@/lib/refusal";
import { byRisk, dueOf, overdueOf, planOf, type Due, type Plan, type Risk } from "@/lib/portfolioRisk";
import NoEntrance from "@/app/(console)/NoEntrance";

export const metadata: Metadata = { title: "Портфейл — Етаж" };

type Entrance = Schemas["EntranceView"];

type Fund = { kind: "ok"; view: Schemas["FundView"] } | { kind: "none" } | { kind: "failed"; refused: boolean; message: string };

/** A read that did not answer: whether it was refused, and the API's words. */
type Unread = { refused: boolean; message: string };

type Row =
  | { entrance: Entrance; kind: "ok"; units: number; arrears: Schemas["EntranceArrears"]; fund: Fund; risk: Risk; mandatesUnread?: Unread; healthUnread?: Unread }
  | { entrance: Entrance; kind: "failed"; message: string };

type Loaded =
  | { kind: "ok"; asOf: string; rows: Row[]; overdueUnread?: string }
  | { kind: "down" }
  | { kind: "unlisted"; status: number; message: string }
  | { kind: "none" };


/**
 * One screen, one server-side aggregation (ADR-011): every entrance with its units, what it owes as of a date
 * (PM-DEBT-001 — money's read, after the advances) and its repair fund's balance and what is available (PM-FUND-009) —
 * a few entrances at a time. The risk board (PM-PMC-011) adds compliance's overdue obligations across the portfolio,
 * each entrance's mandates and its legal health. Every amount is the API's; the page adds none of its own, so it shows no
 * firm-wide total. An entrance that failed is shown, never left out.
 */
async function load(asOf: string): Promise<Loaded> {
  const listed = await entrances();
  if (listed.kind !== "ok") return listed;
  if (listed.entrances.length === 0) return { kind: "none" };

  const overdue = await reach(() => api.GET("/api/compliance/obligations/overdue"));   // Rule: PM-PMC-011

  const rows = await inTurn(listed.entrances, async (entrance): Promise<Row> => {
    const path = { entranceId: entrance.id };
    const [units, arrears, fund, mandates, health] = await Promise.all([
      reach(() => api.GET("/api/registry/entrances/{entranceId}/units", { params: { path } })),
      reach(() => api.GET("/api/money/entrances/{entranceId}/arrears", { params: { path, query: { asOf } } })),
      reach(() => api.GET("/api/money/entrances/{entranceId}/fund", { params: { path } })),
      reach(() => api.GET("/api/identity/entrances/{entranceId}/mandates", { params: { path } })),   // Rule: PM-PMC-011 — as of today
      reach(() => api.GET("/api/compliance/entrances/{entranceId}/health", { params: { path } })),   // Rule: PM-PMC-011 — as of today
    ]);
    if (!units?.data) return { entrance, kind: "failed", message: unansweredBy(units, "обектите на входа") };
    if (!arrears?.data) return { entrance, kind: "failed", message: unansweredBy(arrears, "задълженията на входа") };
    return {
      entrance,
      kind: "ok",
      units: units.data.length,
      arrears: arrears.data,
      risk: {
        overdue: overdueOf(overdue?.data ?? null, entrance.id, !!health?.data),
        due: mandates?.data ? dueOf(mandates.data) : undefined,
        plan: health?.data ? planOf(health.data.checks) : null,
        owedMinor: arrears.data.netMinor,
      },
      mandatesUnread: mandates?.data ? undefined : { refused: mandates?.response.status === 403, message: unansweredBy(mandates, "мандатите на входа") },
      healthUnread: health?.data ? undefined : { refused: health?.response.status === 403, message: unansweredBy(health, "правното здраве на входа") },
      // 404: the entrance has no repair fund account yet — a fact about it, not a failure
      fund: fund?.data ? { kind: "ok", view: fund.data } : fund?.response.status === 404 ? { kind: "none" }
        : { kind: "failed", refused: fund?.response.status === 403, message: unansweredBy(fund, "фонда на входа") },
    };
  });
  return { kind: "ok", asOf, rows, overdueUnread: overdue?.data ? undefined : unansweredBy(overdue, "просрочените задължения") };
}

const owed = (r: Row) => (r.kind === "ok" ? r.arrears.netMinor : 0);
const owing = (r: Row) => owed(r) > 0;
const fundBelowZero = (r: Row) => r.kind === "ok" && r.fund.kind === "ok" && r.fund.view.balanceMinor < 0;

const overdueCount = (r: Row) => (r.kind === "ok" ? r.risk.overdue?.count ?? 0 : 0);
const electionDue = (r: Row) => r.kind === "ok" && !!r.risk.due;

// The filters that work today. The design's collection rate needs what is not kept yet.
const SHOWN: Record<string, { label: string; keep: (r: Row) => boolean }> = {
  all: { label: "Всички", keep: () => true },
  owing: { label: "С дължимо", keep: owing },
  fund: { label: "Отрицателен фонд", keep: fundBelowZero },
  overdue: { label: "С просрочени задачи", keep: (r) => overdueCount(r) > 0 },
  mandate: { label: "Мандат за избор", keep: electionDue },
};
const NOT_KEPT = ["Събираемост < 80%"];

const count = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;
const today = () => new Intl.DateTimeFormat("en-CA", { timeZone: "Europe/Sofia" }).format(new Date());
const date = (iso: string) => iso.split("-").reverse().join(".");

const DIM = { color: "#6B6F6C" };
const FAILED = { color: "#8E2318" };
const PLAIN = { color: "inherit", textDecoration: "none" };

export default async function PortfolioPage({ searchParams }: { searchParams: Promise<{ asOf?: string | string[]; show?: string | string[] }> }) {
  const query = await searchParams;
  const dated = isDay(query.asOf) ? query.asOf : undefined;   // a repeated parameter is an array
  const asOf = dated ?? today();
  const show = typeof query.show === "string" && Object.hasOwn(SHOWN, query.show) ? query.show : "all";
  const view = await load(asOf);

  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <span className="title">Портфейл</span>
          <span className="divider" />
          <span className="meta">
            {view.kind === "ok" && (
              <>
                {count(view.rows.length, "вход", "входа")} ·{" "}
                {count(new Set(view.rows.map((r) => r.entrance.condominiumId)).size, "сграда", "сгради")} ·{" "}
                {count(view.rows.reduce((n, r) => n + (r.kind === "ok" ? r.units : 0), 0), "обект", "обекта")} ·{" "}
                {view.rows.some((r) => r.kind === "failed") && (
                  <span style={FAILED}>без {count(view.rows.filter((r) => r.kind === "failed").length, "незареден вход", "незаредени входа")} · </span>
                )}
              </>
            )}
            към <span style={{ fontVariantNumeric: "tabular-nums" }}>{date(asOf)}</span>
          </span>
        </div>
      </div>

      {view.kind !== "ok" ? (
        <div style={{ padding: "16px 24px" }}>
          <div style={{ background: "#FFFFFF", border: "1px solid #DEDDD9", padding: "16px 18px", font: "400 13px/1.6 'IBM Plex Sans'" }}>
            {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>. Стартирайте го (<code>app/</code>) и опреснете страницата.</>}
            {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
            {view.kind === "none" && <NoEntrance />}
          </div>
        </div>
      ) : (
        <Portfolio view={view} show={show} dated={dated} />
      )}
    </>
  );
}

function Portfolio({ view, show, dated }: { view: Extract<Loaded, { kind: "ok" }>; show: string; dated?: string }) {
  // Rule: PM-PMC-011 — by risk, then by name: `entrances()` lists them by name, and the sort is stable. A failed one stays on top.
  const sorted = [...view.rows].sort((a, b) => Number(b.kind === "failed") - Number(a.kind === "failed")
    || (a.kind === "ok" && b.kind === "ok" ? byRisk(a.risk, b.risk) : 0));
  const rows = sorted.filter((r) => r.kind === "failed" || SHOWN[show].keep(r));
  const loaded = view.rows.filter((r) => r.kind === "ok");
  const kept = loaded.filter(SHOWN[show].keep).length;                   // a failed entrance is listed, and counted apart
  const failed = view.rows.length - loaded.length;
  const fundsFailed = loaded.filter((r) => r.fund.kind === "failed").length;
  const at = (params: Record<string, string | undefined>) => {
    const q = new URLSearchParams(Object.entries(params).filter((p): p is [string, string] => p[1] !== undefined));
    return q.size ? `?${q}` : "";
  };

  return (
    <>
      <div style={{ padding: "16px 24px 0" }}>
        <div style={{ font: "400 13px/1.5 'IBM Plex Sans'", color: "#3D413E" }}>
          <span style={{ fontWeight: 500 }}>{count(view.rows.filter(owing).length, "вход дължи", "входа дължат")}</span> към {date(view.asOf)} ·{" "}
          <span style={{ fontWeight: 500 }}>{count(view.rows.filter(fundBelowZero).length, "вход", "входа")}</span> с отрицателен фонд
          {fundsFailed > 0 && <span style={FAILED}> · {count(fundsFailed, "фонд не се зареди", "фонда не се заредиха")}</span>}
          {failed > 0 && <span style={FAILED}> · {count(failed, "вход не се зареди", "входа не се заредиха")}</span>}
          {view.overdueUnread && <span style={FAILED}> · {view.overdueUnread}</span>}
        </div>

        <div style={{ marginTop: 14 }}>
          <div style={{ display: "flex", gap: 6, flexWrap: "wrap" }}>
            {Object.entries(SHOWN).map(([key, f]) => (
              <Link key={key} href={`/portfolio${at({ asOf: dated, show: key === "all" ? undefined : key })}`} className={`chip${key === show ? " active" : ""}`} style={{ textDecoration: "none" }}>
                {f.label} {view.rows.filter(f.keep).length}
              </Link>
            ))}
            {NOT_KEPT.map((label) => (
              <button key={label} type="button" className="chip" disabled title="Още не се води в системата." style={{ opacity: 0.5, cursor: "not-allowed" }}>
                {label}
              </button>
            ))}
          </div>
          <div style={{ font: "400 11.5px/1.4 'IBM Plex Mono', monospace", color: "#6B6F6C", marginTop: 10 }}>
            подредба: най-много просрочени задължения, после изтичащи мандати, после планът на фонда, после дължимото
            <br />
            просрочените, мандатите и планът на фонда са към днес, дължимото — към {date(view.asOf)} · неизвестното не вдига в подредбата · събираемостта още не се води
          </div>
        </div>
      </div>

      <div className="pf-card" style={{ margin: "14px 24px 24px" }}>
        <div className="pl-grid pf-head">
          <div>Вход</div>
          <div className="num" title="задълженията по календара, просрочени към днес">Просрочени</div>
          <div title="управител или член на УС, чийто избор наближава или чийто мандат е изтекъл">Мандати</div>
          <div title="покрива ли фондът плануваните мерки (PM-SYS-008)">План на фонда</div>
          <div className="num" title="неплатеното след авансите">Дължимо</div>
          <div className="num" title="салдото на сметката на фонда днес">Фонд „Ремонт“</div>
          <div className="num" title="салдото без поетите, неплатени задължения">Разполагаемо</div>
        </div>

        {kept === 0 && (
          <div className="pl-grid pf-row"><div style={{ ...DIM, gridColumn: "1 / -1" }}>Няма вход за този филтър.</div></div>
        )}

        {rows.map((r) => (
          <div key={r.entrance.id} className={`pl-grid pf-row${fundBelowZero(r) || overdueCount(r) > 0 ? " flagged" : ""}`}>
            <div className="ellipsis">
              <Link href={`/entrance?entrance=${r.entrance.id}`} style={{ ...PLAIN, fontWeight: 500 }}>{r.entrance.label}</Link>
              {r.kind === "ok" && <span className="dim"> · {r.units} об.</span>}
            </div>
            {r.kind === "failed" ? (
              <div style={{ ...FAILED, gridColumn: "2 / -1" }}>{r.message}</div>
            ) : (
              <>
                <OverdueCell overdue={r.risk.overdue} entranceId={r.entrance.id} />
                <DueCell due={r.risk.due} unread={r.mandatesUnread} entranceId={r.entrance.id} />
                <PlanCell plan={r.risk.plan} unread={r.healthUnread} entranceId={r.entrance.id} />
                <div className="num" style={owing(r) ? { fontWeight: 500 } : DIM}>
                  <Link href={`/debts${at({ asOf: dated })}`} style={PLAIN}>{eur(r.arrears.netMinor)}</Link>
                </div>
                {r.fund.kind === "ok" ? (
                  <>
                    <div className={`num${r.fund.view.balanceMinor < 0 ? " late" : ""}`}>
                      <Link href={`/entrance/fund?entrance=${r.entrance.id}`} style={PLAIN}>{eur(r.fund.view.balanceMinor)}</Link>
                    </div>
                    <div className={`num${r.fund.view.availableMinor < 0 ? " late" : ""}`}>{eur(r.fund.view.availableMinor)}</div>
                  </>
                ) : (
                  // two narrow columns: the short word here, the API's own words on the cell
                  <div className="num" style={{ ...(r.fund.kind === "failed" ? FAILED : DIM), gridColumn: "span 2" }} title={r.fund.kind === "failed" ? r.fund.message : undefined}>
                    {r.fund.kind === "none" ? "няма сметка" : r.fund.refused ? "нямате право за фонда" : "фондът не се зареди"}
                  </div>
                )}
              </>
            )}
          </div>
        ))}

        <div className="pl-grid pf-foot">
          <div>Общо {count(loaded.length, "вход", "входа")}</div>
          <div className="dim" style={{ fontWeight: 400, gridColumn: "span 3" }}>
            {kept === loaded.length ? "показани всички" : `показани ${kept} от ${loaded.length}`}
            {failed > 0 && <span style={FAILED}> · и {count(failed, "незареден вход", "незаредени входа")}</span>}
          </div>
          <div /><div /><div />
        </div>
      </div>
    </>
  );
}

function OverdueCell({ overdue, entranceId }: { overdue: Risk["overdue"]; entranceId: string }) {
  if (!overdue) return <div className="num" style={DIM} title="Просрочените задължения на този вход не са известни.">—</div>;
  if (overdue.count === 0) return <div className="num" style={DIM}>0</div>;
  return (
    <div className="num late">
      <Link href={`/compliance/entrance?entrance=${entranceId}`} style={PLAIN} title={overdue.since && `най-старото — от ${date(overdue.since)}`}>{overdue.count}</Link>
    </div>
  );
}

function DueCell({ due, unread, entranceId }: { due: Due | null | undefined; unread?: Unread; entranceId: string }) {
  if (unread) return <div style={unread.refused ? DIM : FAILED} title={unread.message}>{unread.refused ? "нямате право" : "не се зареди"}</div>;
  if (!due) return <div style={DIM}>—</div>;
  return (
    <div className="late">
      <Link href={`/entrance/mandates?entrance=${entranceId}`} style={PLAIN} title={count(due.count, "мандат", "мандата")}>
        {due.acting ? "изтекъл от " : "избор до "}{date(due.day)}
      </Link>
    </div>
  );
}

const PLAN_WORDS: Record<Plan, string> = { MET: "покрит", NOT_MET: "недостиг", UNKNOWN: "неизвестно" };

function PlanCell({ plan, unread, entranceId }: { plan: Plan | null; unread?: Unread; entranceId: string }) {
  if (!plan) return <div style={unread?.refused ? DIM : FAILED} title={unread?.message}>{unread?.refused ? "нямате право" : "не се зареди"}</div>;
  return (
    <div className={plan === "NOT_MET" ? "late" : undefined} style={plan === "UNKNOWN" ? DIM : undefined}>
      <Link href={`/entrance/fund/adequacy?entrance=${entranceId}`} style={PLAIN}>{PLAN_WORDS[plan]}</Link>
    </div>
  );
}
