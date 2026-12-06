import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL, type Schemas } from "@/lib/api/client";
import { accountsRow, vsActualRow, yearOf } from "@/lib/annualAccounts";
import { entranceAt, reach, thisPeriod } from "@/lib/console";
import { unanswered, unansweredBy } from "@/lib/refusal";
import NoEntrance from "@/app/(console)/NoEntrance";
import { AccountsForm, BudgetForm } from "./Forms";

export const metadata: Metadata = { title: "Бюджет и годишен отчет — Етаж" };

const NOTE = { padding: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" };
const CARD = { margin: "16px 24px" };

// Rule: PM-FEE-013
function VsActual({ view }: { view: Schemas["BudgetVsActual"] }) {
  return (
    <section className="co-card" style={CARD}>
      <div className="acct-title">Бюджет спрямо изпълнение, {view.year}</div>
      <div>Решение: <code>{view.decisionId}</code></div>
      <table className="wide">
        <thead>
          <tr><th>Вид</th><th>Приход по бюджет</th><th>Приход</th><th>Отклонение</th><th>Разход по бюджет</th><th>Разход</th><th>Отклонение</th></tr>
        </thead>
        <tbody>
          {view.lines.map((l) => {
            const r = vsActualRow(l);
            return (
              <tr key={l.kind}>
                <td>{r.kind}</td>
                <td className="num">{r.income.budget}</td><td className="num">{r.income.actual}</td><td className="num">{r.income.variance}</td>
                <td className="num">{r.expense.budget}</td><td className="num">{r.expense.actual}</td><td className="num">{r.expense.variance}</td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </section>
  );
}

// Rule: PM-REG-011
function Approved({ view }: { view: Schemas["AnnualAccountsView"] }) {
  return (
    <section className="co-card" style={CARD}>
      <div className="acct-title">Годишният отчет за {view.year} е приет</div>
      <div>С решение: <code>{view.decisionId}</code> · основание <code>{view.basisHash.slice(0, 12)}</code></div>
      {!view.matchesLedger && (
        <div className="as-refused" role="alert">След приемането в годината са осчетоводени нови движения: книгите вече не съвпадат с приетия отчет.</div>
      )}
      <table className="wide">
        <thead><tr><th>Вид</th><th>Приход</th><th>Разход</th><th>Приход по бюджет</th><th>Разход по бюджет</th></tr></thead>
        <tbody>
          {view.lines.map((l) => {
            const r = accountsRow(l);
            return (
              <tr key={l.kind}>
                <td>{r.kind}</td><td className="num">{r.income}</td><td className="num">{r.expense}</td>
                <td className="num">{r.budgetIncome}</td><td className="num">{r.budgetExpense}</td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </section>
  );
}

/**
 * The entrance's annual budget against its postings, and the accounts the assembly approved (WEB-76). Two server-side
 * reads (ADR-011) for the year asked. Every figure is the API's; a year with no budget or no approval says so and offers
 * the form that records one; any other refusal is shown in the API's words, never as an empty year.
 */
// Rule: PM-FEE-013, PM-REG-011
export default async function BudgetPage({ searchParams }: { searchParams: Promise<{ entrance?: string; year?: string; done?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const year = yearOf(typeof asked.year === "string" ? asked.year : undefined, thisPeriod().slice(0, 4));
  const [plan, accounts] = view.kind === "ok"
    ? await Promise.all([
        reach(() => api.GET("/api/money/entrances/{entranceId}/budgets/{year}/vs-actual", { params: { path: { entranceId: view.entrance.id, year } } })),
        reach(() => api.GET("/api/money/entrances/{entranceId}/annual-accounts/{year}", { params: { path: { entranceId: view.entrance.id, year } } })),
      ])
    : [null, null];
  const at = (y: number) => `/entrance/budget?entrance=${view.kind === "ok" ? view.entrance.id : ""}&year=${y}`;
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill">
            <span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span>
          </span>
          <span className="meta">Бюджет и годишен отчет</span>
        </div>
      </div>
      {view.kind === "ok" ? (
        <>
          <div style={NOTE}>
            <Link href={at(year - 1)} className="chip">← {year - 1}</Link> <span className="num">{year}</span> <Link href={at(year + 1)} className="chip">{year + 1} →</Link>
          </div>
          {asked.done === "budget" && <div role="status" style={NOTE}>Бюджетът за {year} е записан.</div>}
          {asked.done === "accounts" && <div role="status" style={NOTE}>Приемането на отчета за {year} е записано.</div>}
          {plan?.data && <VsActual view={plan.data} />}
          {plan?.response.status === 404 && <><div style={NOTE}>Няма приет бюджет за {year}.</div><BudgetForm entrance={view.entrance.id} year={year} /></>}
          {!plan?.data && plan?.response.status !== 404 && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(plan, "бюджета на входа")}</div>}
          {accounts?.data && <Approved view={accounts.data} />}
          {accounts?.response.status === 404 && <><div style={NOTE}>Годишният отчет за {year} не е приет.</div><AccountsForm entrance={view.entrance.id} year={year} /></>}
          {!accounts?.data && accounts?.response.status !== 404 && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(accounts, "годишния отчет на входа")}</div>}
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
