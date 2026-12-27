import { randomUUID } from "node:crypto";
import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL, type Schemas } from "@/lib/api/client";
import { noteText } from "@/lib/chargeNote";
import { entranceAt, eur, reach } from "@/lib/console";
import { lev } from "@/lib/money";
import { sofiaToday } from "@/lib/payment";
import { unanswered, unansweredBy } from "@/lib/refusal";
import { remissionText } from "@/lib/remission";
import { AWAITING, chargeLines, interestOf } from "@/lib/defaultInterest";
import { ageing, bgnLine, byPeriod, COMPONENT, KEY, oldest } from "@/lib/statement";
import NoEntrance from "@/app/(console)/NoEntrance";
import NoteForm from "./NoteForm";

export const metadata: Metadata = { title: "Сметка на обект — Етаж" };

const BOX = { margin: "16px 24px", background: "#FFFFFF", border: "1px solid #DEDDD9", padding: "16px 18px", font: "400 13px/1.6 'IBM Plex Sans'" };
const ROW = { display: "grid", gridTemplateColumns: "minmax(140px, 1.2fr) minmax(110px, 1fr) 90px minmax(160px, 2fr) 100px", gap: 12 };

/** The unit's arrears as of the date asked (Rule: PM-DEBT-001): every figure, band and due date the API's. */
// Rule: PM-DEBT-001
function Arrears({ arrears }: { arrears: Schemas["UnitArrears"] }) {
  return (
    <div style={BOX} role="region" aria-label="Задължения">
      <div className="acct-title">Задължения към {arrears.asOf}</div>
      <div>
        Дължимо {eur(arrears.totalMinor)} · аванс {eur(arrears.advanceMinor)} · нетно {eur(arrears.netMinor)}
        {/* Rule: PM-DEBT-010 — remitted by the assembly, said as such and never as paid: the API's figure */}
        {arrears.remittedMinor > 0 && <> · опростено по решение на ОС {eur(arrears.remittedMinor)}</>}
      </div>
      <ul style={{ margin: "4px 0", paddingLeft: 18 }}>
        {ageing(arrears.buckets).map((b) => <li key={b.label}>{b.label}: {eur(b.amountMinor)}</li>)}
      </ul>
      <div>{oldest(arrears.oldestDebt)}</div>
      <div className="as-hint">Падежът е датата на начислението плюс срока за плащане, изчислен от системата.</div>
    </div>
  );
}

/**
 * The unit's statutory default interest up to the date asked (WEB-107): per charge from the day after it fell due, each
 * base a partial payment left, as the API cut it; or, while the law holds no confirmed rate, that it awaits counsel and
 * no figure. The rate and its source are the API's; the web holds no legal number.
 */
// Rule: PM-DEBT-006
function Interest({ answer }: { answer: Parameters<typeof interestOf>[0] }) {
  const read = interestOf(answer);
  return (
    <div style={BOX} role="region" aria-label="Лихва за забава">
      <div className="acct-title">Законна лихва за забава</div>
      {read.kind === "awaiting" && <div role="status">{AWAITING}</div>}
      {read.kind === "refused" && <div className="as-refused" role="alert">{read.message}</div>}
      {read.kind === "figures" && <>
        <div>Лихва към {read.interest.on}: {eur(read.interest.totalMinor)} · изчислена, не е начислена</div>
        {read.interest.charges.map((c) => (
          <ul key={c.debtDate + c.dueOn} style={{ margin: "4px 0", paddingLeft: 18 }}>
            {chargeLines(c).map((line) => <li key={line}>{line}</li>)}
          </ul>
        ))}
        <div className="as-hint">закон {read.interest.lawVersion} · двигател {read.interest.engineVersion} · хеш на основата <code>{read.interest.basisHash}</code></div>
      </>}
    </div>
  );
}

/** Where a line's note is issued from: the entrance, the unit and the date shown, and today in Sofia. */
type NoteAt = { entrance: string; unit: string; asOf: string; today: string };

// Rule: PM-FEE-018, PM-FEE-017, PM-FEE-015
function Line({ line, at }: { line: Schemas["StatementLine"]; at: NoteAt }) {
  return (
    <>
    <div style={ROW}>
      <div>{COMPONENT[line.component] ?? line.component}{line.item && <> · {line.item}</>}</div>
      <div>{KEY[line.allocationKey] ?? line.allocationKey} ({line.allocationKey})</div>
      <div className="num">{line.quantity}</div>
      <div>{line.derivation}</div>
      <div className="num">{eur(line.amountMinor)}</div>
    </div>
    <div style={{ paddingLeft: 18 }}>
      {/* Rule: PM-FEE-015 — the amount as issued stands above; each note and what stands after them are the API's */}
      {line.notes.map((n) => <div key={n.noteId}>{noteText(n, eur)}</div>)}
      {line.notes.length > 0 && <div>След известията: {eur(line.correctedMinor)}</div>}
      {/* a note issued remounts the form, so the next one starts empty under a new key */}
      <NoteForm key={`${line.chargeLineId}:${line.notes.length}`} {...at} chargeLineId={line.chargeLineId} mintedKey={randomUUID()} />
    </div>
    </>
  );
}

/**
 * The unit's itemised statement (Rule: PM-FEE-018): per period, every line with the key applied, the count it used and
 * the derivation, as the API words it; consumption lines apart, with their item and reading (Rule: PM-FEE-017). The
 * balance is the API's, from the ledger — the web sums nothing.
 */
// Rule: PM-FEE-018, PM-FEE-017, PM-DEBT-010, PM-FEE-016
function Statement({ statement, at }: { statement: Schemas["UnitStatement"]; at: NoteAt }) {
  const periods = byPeriod(statement.lines);
  return (
    <div style={BOX} role="region" aria-label="Извлечение">
      <div className="acct-title">Извлечение{statement.balanceMinor != null && <> · салдо {eur(statement.balanceMinor)}</>}</div>
      {periods.length === 0 && <div>Няма начисления за обекта.</div>}
      {periods.length > 0 && (
        <div style={{ ...ROW, fontWeight: 500 }}>
          <div>Перо</div><div>Ключ</div><div className="num">Брой / показание</div><div>Как е изчислено</div><div className="num">Сума</div>
        </div>
      )}
      {periods.map((p) => (
        <div key={p.period} style={{ marginTop: 10 }}>
          <div style={{ fontWeight: 500 }}>Период {p.period}</div>
          {p.keyed.map((l, i) => <Line key={`k${i}`} line={l} at={at} />)}
          {p.metered.length > 0 && <div className="as-hint">По потребление — отделно от законовите ключове</div>}
          {p.metered.map((l, i) => <Line key={`m${i}`} line={l} at={at} />)}
        </div>
      ))}
      {/* Rule: PM-FEE-016 — dual display of pre-2026 lev records: both amounts and the rate, the API's */}
      {statement.bgnHistory.length > 0 && (
        <div style={{ marginTop: 10 }} role="group" aria-label="Записи в лева">
          <div style={{ fontWeight: 500 }}>Записи отпреди еврото (в лева и в евро)</div>
          {statement.bgnHistory.map((l, i) => <div key={i}>{bgnLine(l, lev, eur)}</div>)}
        </div>
      )}
      {/* Rule: PM-DEBT-010 — each remission apart, with the decision it cites: not a payment, and the web sums none */}
      {statement.remissions.length > 0 && (
        <div style={{ marginTop: 10 }} role="group" aria-label="Опрощавания">
          <div style={{ fontWeight: 500 }}>Опрощавания по решение на ОС</div>
          {statement.remissions.map((r, i) => <div key={i}>{remissionText(r, eur)}</div>)}
        </div>
      )}
    </div>
  );
}

/**
 * A unit's statement and arrears (WEB-40). One screen, one server-side aggregation (ADR-011): the units to choose from
 * (the registry's), and for the unit asked, its statement and its arrears as of `?asOf=` (today in Sofia unless given).
 * Who may read them is the API's (PM-SEC-002); a refusal is shown in its words.
 */
// Rule: PM-FEE-018, PM-DEBT-001, PM-DEBT-006
export default async function StatementPage({ searchParams }: { searchParams: Promise<{ entrance?: string; unit?: string; asOf?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const unit = typeof asked.unit === "string" && asked.unit ? asked.unit : null;
  const asOf = typeof asked.asOf === "string" && asked.asOf ? asked.asOf : sofiaToday();
  const loaded = view.kind === "ok"
    ? await reach(() => Promise.all([
      api.GET("/api/registry/entrances/{entranceId}/units", { params: { path: { entranceId: view.entrance.id } } }),
      unit ? api.GET("/api/money/units/{unitId}/statement", { params: { path: { unitId: unit } } }) : null,
      unit ? api.GET("/api/money/units/{unitId}/arrears", { params: { path: { unitId: unit }, query: { asOf } } }) : null,
      unit ? api.GET("/api/money/units/{unitId}/default-interest", { params: { path: { unitId: unit }, query: { on: asOf } } }) : null,
    ]))
    : null;
  const [units, statement, arrears, interest] = loaded ?? [null, null, null, null];
  const designation = new Map((units?.data ?? []).map((u) => [u.id, u.designation]));
  const foreign = Boolean(unit && units?.data && !designation.has(unit));   // a unit of another entrance is not shown under this one
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill">
            <span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span>
          </span>
          <span className="meta">Сметка на обект{unit && <> · {designation.get(unit) ?? unit}</>}</span>
        </div>
      </div>
      {view.kind === "ok" ? (
        <>
          {!loaded && <div className="as-refused" role="alert" style={{ margin: "16px 24px" }}>Бекендът не отговаря на <code>{API_URL}</code>.</div>}
          <form method="get" action="/entrance/statement" className="as-form" style={{ margin: "16px 24px" }}>
            <input type="hidden" name="entrance" value={view.entrance.id} />
            {units && !units.data && <div className="wide as-refused" role="alert">{unansweredBy(units, "обектите на входа")}</div>}
            <label>Обект
              <select name="unit" defaultValue={unit ?? ""}>
                <option value="">— изберете</option>
                {(units?.data ?? []).map((u) => <option key={u.id} value={u.id}>{u.designation}</option>)}
              </select>
            </label>
            <label>Задължения към<input type="date" name="asOf" defaultValue={asOf} /></label>
            <div className="wide"><button type="submit">Покажи</button></div>
          </form>
          {foreign && (
            <div className="as-refused" role="alert" style={{ margin: "16px 24px" }}>Обектът <code>{unit}</code> не е от този вход.</div>
          )}
          {!foreign && <>
            {arrears?.data && <Arrears arrears={arrears.data} />}
            {arrears && !arrears.data && <div className="as-refused" role="alert" style={{ margin: "16px 24px" }}>{unansweredBy(arrears, "задълженията на обекта")}</div>}
            {interest !== null && interest !== undefined && <Interest answer={interest} />}
            {statement?.data && unit && <Statement statement={statement.data} at={{ entrance: view.entrance.id, unit, asOf, today: sofiaToday() }} />}
            {statement && !statement.data && <div className="as-refused" role="alert" style={{ margin: "16px 24px" }}>{unansweredBy(statement, "извлечението на обекта")}</div>}
          </>}
        </>
      ) : (
        <div style={{ padding: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" }}>
          {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>. Стартирайте го (<code>app/</code>) и опреснете страницата.</>}
          {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
          {view.kind === "none" && <NoEntrance />}
          {view.kind === "unknown" && <>Входът <code>{view.id}</code> не е регистриран.</>}
        </div>
      )}
    </>
  );
}
