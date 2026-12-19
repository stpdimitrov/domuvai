import { connection } from "next/server";
import { api } from "@/lib/api/client";
import { assemblyLines, decisionHistory, fundFacts, notShown, rulesInForce } from "@/lib/myBuilding";

/**
 * Rule: PM-SEC-002, PM-ORG-012, PM-FUND-009, PM-BOOK-011, PM-SYS-015 — Моят вход: what the resident may read of the
 * entrance they hold a unit in — its assemblies, the full history of the decisions that bind them, the fund with its
 * balance and what is available apart, and the house rules in force. The entranceId in the path is never trusted:
 * the API decides every read, and a refused one is said in its words with nothing of what it would have shown.
 * Nothing about another person. Server-rendered, no client script.
 */
// Rule: PM-SEC-002, PM-ORG-012, PM-FUND-009, PM-BOOK-011, PM-SYS-015
export default async function MyBuilding({ params }: { params: Promise<{ entranceId: string }> }) {
  await connection();
  const { entranceId } = await params;
  const path = { params: { path: { entranceId } } };
  const [assemblies, decisions, fund, standing, rules] = await Promise.all([
    api.GET("/api/assembly/entrances/{entranceId}/assemblies", path).catch(() => null),
    api.GET("/api/registry/entrances/{entranceId}/binding-decisions", path).catch(() => null),
    api.GET("/api/money/entrances/{entranceId}/fund", path).catch(() => null),
    api.GET("/api/identity/entrances/{entranceId}/internal-rules/standing", path).catch(() => null),
    api.GET("/api/identity/entrances/{entranceId}/internal-rules", path).catch(() => null),
  ]);
  const inForce = !standing?.data ? { said: notShown(standing, "правилника за вътрешния ред") }
    : standing.data.missing || rules?.data ? rulesInForce(standing.data, rules?.data ?? [])
    : { said: notShown(rules, "правилника за вътрешния ред") };
  return (
    <>
      <p><a href="/my">← Начало</a></p>
      <h1>Моят вход</h1>

      <section className="period">
        <h2>Общи събрания</h2>
        {!assemblies?.data ? <p>{notShown(assemblies, "събранията на входа")}</p>
          : assemblies.data.length === 0 ? <p>Няма свикани общи събрания.</p>
          : <ul>{assemblyLines(assemblies.data, entranceId).map((a) => (
              <li key={a.id}><span><a href={a.href}>{a.when}</a><small>{a.status}</small></span></li>
            ))}</ul>}
      </section>

      <section className="period">
        <h2>Решения на общото събрание</h2>
        <p>Решенията задължават и новите собственици и ползватели (чл. 11, ал. 4 ЗУЕС).</p>
        {!decisions?.data ? <p>{notShown(decisions, "решенията на общото събрание")}</p>
          : decisions.data.length === 0 ? <p>Няма вписани решения.</p>
          : <ul>{decisionHistory(decisions.data).map((d) => (
              <li key={d.id}><span>{d.text}<small>{d.day} · {d.source} · {d.adopted}</small></span><b>{d.standing.text}</b></li>
            ))}</ul>}
      </section>

      <section className="period">
        <h2>Фонд „Ремонт и обновяване“</h2>
        {!fund?.data ? <p>{notShown(fund, "фонда")}</p>
          : <ul>{fundFacts(fund.data).map(([k, v]) => <li key={k}><span>{k}</span><b>{v}</b></li>)}</ul>}
      </section>

      <section className="period">
        <h2>Правилник за вътрешния ред</h2>
        {"said" in inForce ? <p>{inForce.said}</p>
          : <><p><small>{inForce.since}</small></p><p className="rules-text">{inForce.text}</p></>}
      </section>
    </>
  );
}
