import { connection } from "next/server";
import { api } from "@/lib/api/client";
import { emptyStatement, lineText, noRemissions, owes, refusedStatement, REMISSIONS, remissionLines } from "@/lib/mine";
import { byPeriod } from "@/lib/statement";
import OwnerDebts from "./OwnerDebts";
import Pay from "./Pay";

/**
 * Rule: PM-FEE-018, PM-SEC-002, PM-SYS-015 — Моята сметка: one unit's statement, as the api serves it, newest period
 * first. The unitId in the path is never trusted: the api decides, and a refusal shows no figure. The statement is
 * the unit's, not the person's share of it. Server-rendered, no client script; a plain form starts a test payment (WEB-174). Rule: PM-DEBT-010 — the unit's
 * remissions apart from its charges, each with the decision it cites, as remitted, never as paid (WEB-87).
 * Rule: PM-DEBT-012, PM-DEBT-007 — for a unit the person owns, its arrears per owner period and the certificates of
 * obligations issued for it, each as the API serves it, a refusal in its place (WEB-159). Rule: PM-DEBT-001,
 * PM-DEBT-006, PM-DEBT-008 — for that owner also the ageing, the open debts and the default interest (WEB-169).
 */
// Rule: PM-FEE-018, PM-SEC-002, PM-SYS-015, PM-DEBT-010
export default async function MyStatement({ params, searchParams }: { params: Promise<{ unitId: string }>; searchParams: Promise<{ certificate?: string }> }) {
  await connection();
  const { unitId } = await params;
  const { certificate } = await searchParams;
  const r = await api.GET("/api/money/units/{unitId}/statement", { params: { path: { unitId } } }).catch(() => null);
  const back = <p><a href="/my">← Начало</a></p>;
  if (!r?.data) return <>{back}<h1>Моята сметка</h1><p>{refusedStatement(r ? r.response.status : null)}</p></>;
  const periods = byPeriod(r.data.lines).sort((a, b) => (a.period < b.period ? 1 : a.period > b.period ? -1 : 0));
  return (
    <>
      {back}
      <h1>Моята сметка</h1>
      {r.data.balanceMinor != null && <p className="amount">{owes(r.data.balanceMinor)}</p>}
      <Pay unitId={unitId} />
      {periods.length === 0 && <p>{emptyStatement}</p>}
      {periods.map((p) => (
        <section key={p.period} className="period">
          <h2>Период {p.period}</h2>
          <ul>
            {[...p.keyed, ...p.metered].map((l, i) => {
              const t = lineText(l);
              return <li key={i}><span>{t.what}<small>{t.how}</small></span><b>{t.amount}</b></li>;
            })}
          </ul>
        </section>
      ))}
      <section className="period" role="group" aria-label="Опрощавания">
        <h2>{REMISSIONS}</h2>
        {r.data.remissions.length === 0 ? <p>{noRemissions}</p>
          : <ul>{remissionLines(r.data.remissions).map((t, i) => <li key={i}><span>{t}</span></li>)}</ul>}
      </section>
      <OwnerDebts unitId={unitId} certificate={typeof certificate === "string" ? certificate : undefined} />
    </>
  );
}
