import { api } from "@/lib/api/client";
import { debtLines, myInterest, OLDEST_FIRST, owedView } from "@/lib/myOwed";
import { sofiaToday } from "@/lib/payment";
import { unansweredBy } from "@/lib/refusal";

/** The owner's reads of what is owed and why. Rendered only inside the OWN gate of `OwnerDebts`. */
// Rule: PM-DEBT-001, PM-DEBT-006, PM-DEBT-008, PM-SEC-002, PM-SYS-004
export default async function Owed({ unitId }: { unitId: string }) {
  const asOf = sofiaToday();
  const [arrears, debts, interest] = await Promise.all([
    api.GET("/api/money/units/{unitId}/arrears", { params: { path: { unitId }, query: { asOf } } }).catch(() => null),
    api.GET("/api/money/units/{unitId}/open-debts", { params: { path: { unitId }, query: { asOf } } }).catch(() => null),
    api.GET("/api/money/units/{unitId}/default-interest", { params: { path: { unitId } } }).catch(() => null),
  ]);
  const owed = arrears?.data ? owedView(arrears.data) : null;
  const late = myInterest(interest);
  return (
    <>
      <section className="period" role="group" aria-label="Колко и откога">
        <h2>Колко и откога</h2>
        {!owed ? <p>{unansweredBy(arrears, "задълженията на обекта")}</p> : <>
          <p>{owed.heading}: {owed.totals}</p>
          <ul>{owed.bands.map((b) => <li key={b}>{b}</li>)}</ul>
          <p>{owed.oldest}</p>
        </>}
      </section>
      <section className="period" role="group" aria-label="Открити задължения">
        <h2>Открити задължения</h2>
        {!debts?.data ? <p>{unansweredBy(debts, "откритите задължения")}</p>
          : debts.data.length === 0 ? <p>Няма открити задължения.</p>
          : <ul>{debtLines(debts.data).map((line, i) => <li key={i}>{line}</li>)}</ul>}
        <p><small>{OLDEST_FIRST}</small></p>
      </section>
      <section className="period" role="group" aria-label="Лихва за забава">
        <h2>Законна лихва за забава</h2>
        {"said" in late ? <p>{late.said}</p> : <>
          <p>{late.total}</p>
          {late.charges.map((c) => <ul key={c.key}>{c.lines.map((line) => <li key={line}>{line}</li>)}</ul>)}
        </>}
      </section>
    </>
  );
}
