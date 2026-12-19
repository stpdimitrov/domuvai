import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL, type Schemas } from "@/lib/api/client";
import { isNoRun, monthShown, type MonthShown } from "@/lib/complianceMonth";
import { entrances, inTurn, isPeriod, monthName, reach, thisPeriod } from "@/lib/console";
import { unanswered } from "@/lib/refusal";
import { runSuperseded } from "@/lib/bookRecords";
import NoEntrance from "@/app/(console)/NoEntrance";

export const metadata: Metadata = { title: "Съответствие — Етаж" };

type Entrance = Schemas["EntranceView"];
type Overdue = Schemas["OverdueDeclaration"];
type Headcount = Schemas["HeadcountCheck"];
type Issued = Schemas["IssuedPeriod"][];

/** One answer of the API about one entrance: what it served, or how it did not. */
type Part<T> =
  | { kind: "ok"; data: T }
  | { kind: "none" }                                        // the API says there is nothing of the kind to answer about
  | { kind: "refused"; status: number; message: string }
  | { kind: "down" };

type Row = { entrance: Entrance; issued: Part<Issued>; overdue: Part<Overdue[]>; headcount: Part<Headcount> };

type Loaded =
  | { kind: "ok"; month: MonthShown; rows: Row[] }
  | { kind: "down" }
  | { kind: "unlisted"; status: number; message: string }
  | { kind: "none" };

type Answer<T> = { data?: T; error?: { error?: string }; response: Response } | null;
const part = <T,>(answer: Answer<T>): Part<T> =>
  !answer ? { kind: "down" }
  : answer.data !== undefined ? { kind: "ok", data: answer.data }
  : { kind: "refused", status: answer.response.status, message: answer.error?.error ?? `HTTP ${answer.response.status}` };

/**
 * One screen, one server-side aggregation (ADR-011): for every entrance, who is past the deadline to declare for the
 * book (Rule: PM-BOOK-003 — the registry's list and its own due dates; names, units and roles only, PM-BOOK-011) and
 * the month's headcount check (Rule: PM-BOOK-012 — money's comparison of the persons the run billed with the persons
 * the book declares). The month is the one asked for, or else the newest the API lists a run issued for, so the periods
 * of every entrance are read first. Every date and count is the API's: the page computes no deadline and compares
 * nothing. Each answer fails alone, and an entrance with no run issued for the month is said to have none — the API's
 * 404 with the code NO_RUN — never shown as one with nothing to report.
 */
async function load(asked: string | undefined): Promise<Loaded> {
  const listed = await entrances();
  if (listed.kind !== "ok") return listed;
  if (listed.entrances.length === 0) return { kind: "none" };

  const billed = await inTurn(listed.entrances, async (entrance) => ({
    entrance,
    issued: part<Issued>(await reach(() => api.GET("/api/money/entrances/{entranceId}/charge-runs", { params: { path: { entranceId: entrance.id } } }))),
  }));
  const month = monthShown(asked, billed.map((b) => (b.issued.kind === "ok" ? b.issued.data.map((p) => p.period) : null)), thisPeriod());

  const rows = await inTurn(billed, async ({ entrance, issued }): Promise<Row> => {
    const [overdue, headcount] = await Promise.all([
      reach(() => api.GET("/api/registry/entrances/{entranceId}/book/declarations/overdue", { params: { path: { entranceId: entrance.id } } })),
      reach(() => api.GET("/api/money/entrances/{entranceId}/charge-runs/{period}/headcount", { params: { path: { entranceId: entrance.id, period: month.period } } })),
    ]);
    const noRun = headcount !== null && isNoRun(headcount.response.status, headcount.error);
    return { entrance, issued, overdue: part<Overdue[]>(overdue), headcount: noRun ? { kind: "none" } : part<Headcount>(headcount) };
  });
  return { kind: "ok", month, rows };
}

const ROLE: Record<string, string> = { OWN: "собственик", USR: "ползвател" };   // the registry's TitleRole
// Money's three ways a unit's billed persons are not the book's (PM-BOOK-012); any other is shown as it came.
const DIFFERENCE: Record<string, string> = {
  COUNT_DIFFERS: "броят се различава",
  NOT_IN_BOOK: "начислен, а вече не е обект на входа по книга",
  NOT_BILLED: "обект по книга, а не е начислен",
};

const count = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;
const date = (iso: string) => iso.split("-").reverse().join(".");
// A side that does not exist has no counts (the API leaves them out), and none is put in its place.
const persons = (all: number | undefined, under6: number | undefined) => (all === undefined ? "—" : under6 === undefined ? `${all}` : `${all} · ${under6} под 6 г.`);

const DIM = { color: "#6B6F6C" };
const FAILED = { color: "#8E2318" };
const HEADING = { font: "500 10px/1 'IBM Plex Sans'", letterSpacing: ".14em", textTransform: "uppercase" as const, color: "#6B6F6C" };

// What the design draws and the API does not serve: its headings, said as not kept — nothing filled in, no basis cited.
const NOT_KEPT = ["Вписване в публичния регистър", "Застраховка „Професионална отговорност“", "Договори за управление"];

export default async function CompliancePage({ searchParams }: { searchParams: Promise<{ period?: string | string[] }> }) {
  const query = await searchParams;
  const asked = typeof query.period === "string" ? query.period : undefined;   // a repeated parameter is a list, and no month
  const view = await load(isPeriod(asked) ? asked : undefined);   // what is not a month asks for none

  const rows = view.kind === "ok" ? view.rows : [];
  const late = rows.reduce((n, r) => n + (r.overdue.kind === "ok" ? r.overdue.data.length : 0), 0);
  const differing = rows.reduce((n, r) => n + (r.headcount.kind === "ok" ? r.headcount.data.mismatches.length : 0), 0);
  // A total counts what was answered. Where an entrance's answer did not come, every total beside it says so.
  const unreadLate = rows.filter((r) => r.overdue.kind !== "ok").length;
  const unreadChecks = rows.filter((r) => r.headcount.kind !== "ok" && r.headcount.kind !== "none").length;

  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <span className="title">Съответствие</span>
          <span className="divider" />
          <span className="meta">
            {view.kind === "ok" && (
              <>
                {/* a figure only where something was read: with every entrance refused there is none, not a zero */}
                {unreadLate === rows.length
                  ? <span style={FAILED}>просрочените декларации не са прочетени</span>
                  : <>{count(late, "просрочена декларация", "просрочени декларации")} към днес</>}
                {unreadLate > 0 && unreadLate < rows.length && <span style={FAILED}> (без {count(unreadLate, "непрочетен вход", "непрочетени входа")})</span>} ·{" "}
                {count(differing, "разминаване", "разминавания")} за {monthName(view.month.period)}
                {unreadChecks > 0 && <span style={FAILED}> (без {count(unreadChecks, "непрочетен вход", "непрочетени входа")})</span>} ·{" "}
                {count(rows.length, "вход", "входа")}
              </>
            )}
          </span>
        </div>
        {view.kind === "ok" && late > 0 && (
          <span className="badge crit">{unreadLate > 0 ? "поне " : ""}{count(late, "просрочена декларация", "просрочени декларации")}</span>
        )}
      </div>

      <div style={{ padding: "20px 24px 0", display: "grid", gridTemplateColumns: "repeat(3, minmax(0,1fr))", gap: 16 }}>
        {NOT_KEPT.map((title) => (
          <div key={title} className="co-card">
            <div className="kicker">{title}</div>
            <div className="serif" style={DIM}>Още не се води в системата</div>
          </div>
        ))}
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
        <>
          <Declarations rows={rows} late={late} unread={unreadLate} />
          <HeadcountChecks rows={rows} month={view.month} differing={differing} unread={unreadChecks} />
        </>
      )}

      <div style={{ margin: "20px 24px 24px", font: "400 12px/1.6 'IBM Plex Sans'", ...DIM }}>
        <span style={HEADING}>Подадени отчети и декларации</span>
        <div style={{ marginTop: 8 }}>
          Отчетите и декларациите на фирмата още не се водят в системата.
        </div>
      </div>
    </>
  );
}

/** Rule: PM-BOOK-003 — who is past the registry's due date to declare for the book, entrance by entrance. */
function Declarations({ rows, late, unread }: { rows: Row[]; late: number; unread: number }) {
  return (
    <>
      <div style={{ margin: "20px 24px 0", display: "flex", alignItems: "center", justifyContent: "space-between" }}>
        <span style={HEADING}>Просрочени декларации за книгата на собствениците</span>
        <span style={{ font: "400 11.5px/1 'IBM Plex Mono', monospace", ...DIM }}>чл. 7, ал. 3 ЗУЕС · срокът е на регистъра</span>
      </div>
      <div className="pf-card cp-card" style={{ margin: "12px 24px 0" }}>
        <div className="cp-od pf-head">
          <div>Обект</div>
          <div>Лице</div>
          <div>Качество</div>
          <div className="num">От</div>
          <div className="num">Срок до</div>
        </div>
        {rows.map((r, i) => (
          <div key={r.entrance.id}>
            <div className={`dt-group${i > 0 ? " mid" : ""}`}>
              <Link href={`/entrance?entrance=${r.entrance.id}`}>{r.entrance.label}</Link>
              <span className="gnote">{r.overdue.kind === "ok" ? count(r.overdue.data.length, "просрочена декларация", "просрочени декларации") : "—"}</span>
              <Link href={`/compliance/entrance?entrance=${r.entrance.id}`} className="gnote">отклонения · риск · регистър →</Link>
            </div>
            {r.overdue.kind !== "ok" && r.overdue.kind !== "none" && (
              <div className="cp-od pf-row"><div style={{ ...FAILED, gridColumn: "1 / -1" }}>{unanswered(r.overdue.kind === "down" ? null : r.overdue, "просрочените декларации на входа")}</div></div>
            )}
            {r.overdue.kind === "ok" && r.overdue.data.length === 0 && (
              <div className="cp-od pf-row"><div style={{ ...DIM, gridColumn: "1 / -1" }}>Няма просрочена декларация.</div></div>
            )}
            {r.overdue.kind === "ok" && r.overdue.data.map((d, n) => (
              <div key={`${d.unitId}-${d.partyName}-${d.titleRole}-${d.acquiredOn}-${n}`} className="cp-od pf-row">
                <div style={{ fontWeight: 500 }}>{d.designation}</div>
                <div className="ellipsis">{d.partyName}</div>
                <div>{ROLE[d.titleRole] ?? d.titleRole.toLowerCase()}</div>
                <div className="num">{date(d.acquiredOn)}</div>
                <div className="num" style={FAILED}>{date(d.dueOn)}</div>
              </div>
            ))}
          </div>
        ))}
        <div className="cp-od pf-foot">
          <div>Общо</div>
          <div style={{ ...DIM, fontWeight: 400 }}>
            {unread === rows.length ? "—" : count(late, "просрочена декларация", "просрочени декларации")}
            {unread > 0 && <span style={FAILED}> · {unread === rows.length ? "нито един вход не е прочетен" : `без ${count(unread, "непрочетен вход", "непрочетени входа")}`}</span>}
          </div>
          <div /><div /><div />
        </div>
      </div>
    </>
  );
}

/** Rule: PM-BOOK-012 — the month's exception report: the units whose billed persons are not the persons the book declares. Rule: PM-FEE-012 — a run whose decision was corrected says so (WEB-109). */
function HeadcountChecks({ rows, month, differing, unread }: { rows: Row[]; month: MonthShown; differing: number; unread: number }) {
  const issued = rows.filter((r) => r.headcount.kind === "ok").length;
  const none = rows.filter((r) => r.headcount.kind === "none").length;
  const { period, before, after, unlisted } = month;   // a list not read is said beside the links, never passed over
  return (
    <>
      <div style={{ margin: "20px 24px 0", display: "flex", alignItems: "center", justifyContent: "space-between" }}>
        <span style={HEADING}>Сверка на книгата с начисленията · {monthName(period)}</span>
        <nav aria-label="Месец на сверката" style={{ display: "flex", gap: 6 }}>
          {before && <Link href={`/compliance?period=${before}`} className="chip">← {monthName(before)}</Link>}
          <span className="chip active" aria-current="page">{monthName(period)}</span>
          {after && <Link href={`/compliance?period=${after}`} className="chip">{monthName(after)} →</Link>}
        </nav>
      </div>
      {unlisted > 0 && (
        <div style={{ margin: "8px 24px 0", font: "400 12px/1.6 'IBM Plex Sans'", ...FAILED }}>
          Издадените месеци не са прочетени за {count(unlisted, "вход", "входа")}: показаният и предлаганите месеци може да не са всички.
        </div>
      )}
      <div className="pf-card cp-card" style={{ margin: "12px 24px 0" }}>
        <div className="cp-hc pf-head">
          <div>Обект</div>
          <div>Разминаване</div>
          <div className="num">Начислени лица</div>
          <div className="num">Лица по книга</div>
        </div>
        {rows.map((r, i) => {
          const h = r.headcount;
          return (
            <div key={r.entrance.id}>
              <div className={`dt-group${i > 0 ? " mid" : ""}`}>
                <Link href={`/entrance/charges?entrance=${r.entrance.id}&period=${period}`}>{r.entrance.label}</Link>
                <span className="gnote">
                  {h.kind === "ok" && <>сравнени {count(h.data.unitsCompared, "обект", "обекта")} към {date(h.data.legalDate)} · {count(h.data.mismatches.length, "разминаване", "разминавания")}</>}
                  {h.kind === "none" && "няма издадено начисление за месеца"}
                  {h.kind !== "ok" && h.kind !== "none" && "—"}
                </span>
              </div>
              {r.issued.kind === "ok" && runSuperseded(r.issued.data, period) && (   // Rule: PM-FEE-012 — the run's decision was corrected (FEE-14)
                <div className="cp-hc pf-row"><div style={{ gridColumn: "1 / -1" }}><span className="badge warn">{runSuperseded(r.issued.data, period)}</span></div></div>
              )}
              {r.issued.kind !== "ok" && r.issued.kind !== "none" && (
                <div className="cp-hc pf-row"><div style={{ ...FAILED, gridColumn: "1 / -1" }}>{unanswered(r.issued.kind === "down" ? null : r.issued, "издадените месеци на входа")}</div></div>
              )}
              {h.kind === "none" && (
                <div className="cp-hc pf-row"><div style={{ ...DIM, gridColumn: "1 / -1" }}>За {monthName(period)} няма издадено начисление — няма какво да се свери.</div></div>
              )}
              {h.kind !== "ok" && h.kind !== "none" && (
                <div className="cp-hc pf-row"><div style={{ ...FAILED, gridColumn: "1 / -1" }}>{unanswered(h.kind === "down" ? null : h, "сверката на входа")}</div></div>
              )}
              {h.kind === "ok" && h.data.mismatches.length === 0 && (
                <div className="cp-hc pf-row"><div style={{ ...DIM, gridColumn: "1 / -1" }}>Начислените лица са лицата по книга.</div></div>
              )}
              {h.kind === "ok" && h.data.mismatches.map((m) => (
                <div key={m.unitId} className="cp-hc pf-row">
                  <div style={{ fontWeight: 500 }}>{m.designation}</div>
                  <div>{DIFFERENCE[m.difference] ?? m.difference}</div>
                  <div className="num">{persons(m.billedOccupants, m.billedChildrenUnder6)}</div>
                  <div className="num">{persons(m.declaredOccupants, m.declaredChildrenUnder6)}</div>
                </div>
              ))}
            </div>
          );
        })}
        <div className="cp-hc pf-foot">
          <div>Общо</div>
          <div style={{ ...DIM, fontWeight: 400 }}>
            {count(differing, "разминаване", "разминавания")} · {count(issued, "вход с начисление", "входа с начисление")} · {none} без начисление за месеца
            {unread > 0 && <span style={FAILED}> · {count(unread, "непрочетен вход", "непрочетени входа")}</span>}
          </div>
          <div /><div />
        </div>
      </div>
    </>
  );
}
