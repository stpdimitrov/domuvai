import { connection } from "next/server";
import { api } from "@/lib/api/client";
import { accountsRow, vsActualRow } from "@/lib/annualAccounts";
import { monthName } from "@/lib/console";
import { fundFigures, gapLine, yearLine } from "@/lib/fundPlan";
import { eur } from "@/lib/money";
import { bookRow, held, lines, snapshotRows, unposted } from "@/lib/monthlyReport";
import { absent, ownerOnly, periodsOf } from "@/lib/myFinances";
import { sofiaToday } from "@/lib/payment";
import { unansweredBy } from "@/lib/refusal";
import { day } from "@/lib/statement";

/**
 * Финансови отчети: one month's report as issued, with where and when it was posted and its corrections; the income and
 * expenses book; the budget against actual; the approved annual accounts; the fund against the passport's measures; the
 * operating account. Read-only. All are the owner's reads: they are asked only of an owner of a unit here, and the API
 * decides each. No person is named: not who issued a report. Server-rendered, no client script.
 */
// Rule: PM-SEC-002, PM-REG-009, PM-REG-010, PM-REG-011, PM-FEE-013, PM-FUND-011, PM-SYS-012, PM-FEE-016
export default async function MyFinances({ params, searchParams }: { params: Promise<{ entranceId: string }>; searchParams: Promise<{ month?: string; year?: string }> }) {
  await connection();
  const { entranceId } = await params;
  const back = `/my/building/${encodeURIComponent(entranceId)}`;
  const head = <><p><a href={back}>← Моят вход</a></p><h1>Финансови отчети</h1></>;
  const mine = await api.GET("/api/registry/me/units").catch(() => null);
  const refusal = mine?.data ? ownerOnly(mine.data, entranceId) : unansweredBy(mine, "вашите обекти");
  if (refusal) return <>{head}<p>{refusal}</p></>;

  const { month, from, earlier, later, budgetYear, accountsYear } = periodsOf(sofiaToday(), await searchParams);
  const path = { params: { path: { entranceId } } };
  const monthly = { params: { path: { entranceId, month } } };
  const [report, snapshots, book, budget, accounts, fund, adequacy, operating] = await Promise.all([
    api.GET("/api/money/entrances/{entranceId}/monthly-reports/{month}", monthly).catch(() => null),
    api.GET("/api/money/entrances/{entranceId}/monthly-reports/{month}/snapshots", monthly).catch(() => null),
    api.GET("/api/money/entrances/{entranceId}/income-expense-book", { params: { path: { entranceId }, query: { from, to: month } } }).catch(() => null),
    api.GET("/api/money/entrances/{entranceId}/budgets/{year}/vs-actual", { params: { path: { entranceId, year: budgetYear } } }).catch(() => null),
    api.GET("/api/money/entrances/{entranceId}/annual-accounts/{year}", { params: { path: { entranceId, year: accountsYear } } }).catch(() => null),
    api.GET("/api/money/entrances/{entranceId}/fund", path).catch(() => null),
    api.GET("/api/money/entrances/{entranceId}/fund/adequacy", path).catch(() => null),
    api.GET("/api/money/entrances/{entranceId}/operating-account", path).catch(() => null),
  ]);
  const r = report?.data;
  const flagged = book?.data ? unposted(book.data) : [];
  const at = (m: string) => `${back}/finances?month=${m}`;
  const corrections = snapshots?.data ? snapshotRows(snapshots.data).slice(1) : [];
  return (
    <>
      {head}

      <section className="period" role="group" aria-label="Месечен отчет">
        <h2>Месечен отчет за {monthName(month)}</h2>
        <p><a href={at(earlier)}>← предишен месец</a>{later && <> · <a href={at(later)}>следващ месец →</a></>}</p>
        {!r ? <p>{absent(report, "месечния отчет", "За този месец няма издаден отчет.")}</p> : <>
          <p>Издаден на {day(r.issuedOn)}. {r.posting ? `Обявен на ${day(r.posting.postedOn)} · ${r.posting.place}` : "Обявяването му не е записано."}</p>
          {!r.matchesLedger && <p role="alert">След издаването са осчетоводени нови движения. Отчетът е показан такъв, какъвто е издаден.</p>}
          {(["income", "expense"] as const).map((side) => (
            <div key={side}>
              <h3>{side === "income" ? "Приходи" : "Разходи"}: {eur(side === "income" ? r.figures.incomeMinor : r.figures.expenseMinor)}</h3>
              <ul>{lines(r.figures, side).map(([what, amount]) => <li key={what}><span>{what}</span><b>{amount}</b></li>)}</ul>
            </div>
          ))}
          <h3>Наличност в началото и в края</h3>
          <ul>{held(r.figures).map(([what, opening, closing]) => <li key={what}><span>{what}</span><b>{opening} → {closing}</b></li>)}</ul>
          <p><small>основание {r.basisHash} · закон {r.lawVersion} · изчислител {r.engineVersion}</small></p>
        </>}
        {r && !snapshots?.data && <p>{unansweredBy(snapshots, "корекциите на отчета")}</p>}
        {corrections.map((s) => (
          <div key={s.id}>
            <h3>{s.title} от {day(s.issuedOn)}</h3>
            <p>Приходи {s.income} · разходи {s.expense}<small className="rules-text">{s.reason}</small><small>{s.stamps}</small></p>
          </div>
        ))}
      </section>

      <section className="period" role="group" aria-label="Книга за приходите и разходите">
        <h2>Книга за приходите и разходите</h2>
        {!book?.data ? <p>{unansweredBy(book, "книгата за приходите и разходите")}</p> : <>
          {flagged.length > 0 && <p role="alert">Без обявен отчет: {flagged.map(monthName).join(", ")}</p>}
          <ul>{[...book.data].reverse().map((m) => {
            const row = bookRow(m);
            return <li key={m.figures.month}><span><a href={at(m.figures.month)}>{monthName(m.figures.month)}</a><small>приходи {row.income} · разходи {row.expense}</small><small>{row.standing} · {row.matches}</small></span></li>;
          })}</ul>
        </>}
      </section>

      <section className="period" role="group" aria-label="Бюджет спрямо изпълнение">
        <h2>Бюджет спрямо изпълнение, {budgetYear}</h2>
        <p><a href={`${at(month)}&year=${budgetYear - 1}`}>← предишна година</a> · <a href={`${at(month)}&year=${budgetYear + 1}`}>следваща година →</a></p>
        {!budget?.data ? <p>{absent(budget, "бюджета", `Няма записан бюджет за ${budgetYear} г.`)}</p>
          : <ul>{budget.data.lines.map((l) => {
              const row = vsActualRow(l);
              return (
                <li key={l.kind}><span>{row.kind}
                  <small>приход: по бюджет {row.income.budget} · отчетен {row.income.actual} · отклонение {row.income.variance}</small>
                  <small>разход: по бюджет {row.expense.budget} · отчетен {row.expense.actual} · отклонение {row.expense.variance}</small>
                </span></li>
              );
            })}</ul>}
      </section>

      <section className="period" role="group" aria-label="Приет годишен отчет">
        <h2>Приет годишен отчет, {accountsYear}</h2>
        {!accounts?.data ? <p>{absent(accounts, "годишния отчет", `Няма записано приемане на годишен отчет за ${accountsYear} г.`)}</p> : <>
          <p>Приет с решение на общото събрание.<small>решение {accounts.data.decisionId} · основание {accounts.data.basisHash}</small></p>
          {!accounts.data.matchesLedger && <p role="alert">След приемането в годината са осчетоводени нови движения.</p>}
          <ul>{accounts.data.lines.map((l) => {
            const row = accountsRow(l);
            return <li key={l.kind}><span>{row.kind}<small>приход {row.income} · разход {row.expense}</small><small>по бюджет: приход {row.budgetIncome} · разход {row.budgetExpense}</small></span></li>;
          })}</ul>
        </>}
      </section>

      <section className="period" role="group" aria-label="Достатъчност на фонда">
        <h2>Достатъчност на фонд „Ремонт и обновяване“</h2>
        {!fund?.data ? <p>{unansweredBy(fund, "фонда")}</p>
          : <ul>{fundFigures(fund.data).map((f) => <li key={f.label}><span>{f.label}</span><b>{f.value}</b></li>)}</ul>}
        {!adequacy?.data ? <p>{unansweredBy(adequacy, "плана на фонда")}</p> : <>
          <p>{gapLine(adequacy.data)}</p>
          <ul>{adequacy.data.years.map((y) => <li key={y.year}><span>{y.year}<small>{yearLine(y)}</small></span></li>)}</ul>
          <p><small>Допускания на системата: {adequacy.data.assumptions.join("; ")}.</small></p>
        </>}
      </section>

      <section className="period" role="group" aria-label="Оперативна сметка">
        <h2>Оперативна сметка</h2>
        {!operating?.data ? <p>{absent(operating, "оперативната сметка", "Няма регистрирана оперативна сметка.")}</p>
          : <p>{operating.data.iban} · {operating.data.holderName}<br />{operating.data.outflowsRecorded
              ? `Салдо по книгата: ${eur(operating.data.balanceMinor)}`
              : `Постъпили до момента: ${eur(operating.data.balanceMinor)}. Плащанията от сметката още не се осчетоводяват, затова това не е салдото ѝ в банката.`}</p>}
      </section>
    </>
  );
}
