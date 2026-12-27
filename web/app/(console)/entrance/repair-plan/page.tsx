import type { Metadata } from "next";
import { api } from "@/lib/api/client";
import { entranceAt, eur, reach } from "@/lib/console";
import { dayOf } from "@/lib/registers";
import { unansweredBy } from "@/lib/refusal";
import { openWorkLine, summaryItemLine, WORKS, WORKS_CLASS } from "@/lib/repairAccess";
import { ActForm } from "@/app/(console)/ActForm";
import { passedDecisions } from "../charges/decisions";
import EntranceShell, { CARD, NOTE } from "../EntranceShell";
import { adopt } from "./actions";

export const metadata: Metadata = { title: "План за ремонти — Етаж" };

/** The repair plan in force, each year beside the adopted budget and the fund's projection, and its versions (WEB-118). */
// Rule: PM-MNT-015
export default async function RepairPlanPage({ searchParams }: { searchParams: Promise<{ entrance?: string; done?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const entranceId = view.kind === "ok" ? view.entrance.id : "";
  const [read, decisions, summaryRead] = view.kind === "ok"
    ? await Promise.all([
        reach(() => api.GET("/api/maintenance/entrances/{entranceId}/repair-plans", { params: { path: { entranceId } } })),
        passedDecisions(entranceId),
        reach(() => api.GET("/api/maintenance/entrances/{entranceId}/plan-summary", { params: { path: { entranceId } } })),
      ])
    : [null, null, null];
  const summary = summaryRead?.data;
  const plan = read?.data;
  const current = plan?.versions.find((v) => v.version === plan.inForce);
  const offers = decisions && "passed" in decisions ? decisions.passed.map((d) => ({ value: d.id, label: d.label })) : [];
  return (
    <EntranceShell view={view} title="План за ремонти" done={asked.done}>
      {!plan && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(read, "плана за ремонти")}</div>}
      {plan && !current && <div style={NOTE}>Няма приет план за ремонти.</div>}
      {plan && current && (
        <section className="co-card as-facts" style={CARD}>
          <div className="acct-title">Действащ план — редакция {current.version}, {current.fromYear}–{current.toYear} г.</div>
          <div><span className="k">Приет на</span>{dayOf(current.adoptedOn)}</div>
          {plan.years.map((y) => (
            <div key={y.year}>
              <div><span className="k">{y.year} г.</span>по плана {eur(y.planMinor)}
                {" · "}{y.budgetLines ? `приет бюджет: ${eur(y.budgetLines.reduce((sum, l) => sum + (l.expenseMinor), 0))} разходи` : "няма приет бюджет"}
                {" · "}{y.fundContributionsMinor == null ? "няма прогноза за фонда" : `прогнозни вноски във фонда: ${eur(y.fundContributionsMinor)}`}</div>
              <ul>{current.items.filter((i) => i.plannedYear === y.year).map((i) => (
                <li key={i.seq}>{i.commonPart} — {WORKS[i.works]}, {WORKS_CLASS[i.worksClass]}, {eur(i.estimateMinor)}</li>
              ))}</ul>
            </div>
          ))}
        </section>
      )}
      {plan && plan.versions.length > 0 && (
        <ul style={NOTE}>{plan.versions.map((v) => <li key={v.planId}>Редакция {v.version} — приета на {dayOf(v.adoptedOn)}, {v.fromYear}–{v.toYear} г.</li>)}</ul>
      )}
      {/* Rule: PM-ORG-012 — what the owners and users are shown, read on its own: a refusal of one read leaves the other */}
      {view.kind === "ok" && !summary && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(summaryRead, "справката за собствениците")}</div>}
      {summary && (
        <section className="co-card as-facts" style={CARD} data-summary>
          <div className="acct-title">Справка за собствениците и ползвателите към {dayOf(summary.on)}</div>
          {summary.plan ? (
            <>
              <div>Редакция {summary.plan.version}, {summary.plan.fromYear}–{summary.plan.toYear} г., приета на {dayOf(summary.plan.adoptedOn)}</div>
              <ul>{summary.plan.items.map((i, n) => <li key={n}>{summaryItemLine(i)}</li>)}</ul>
            </>
          ) : <div>Няма приет план за ремонти към деня.</div>}
          <div className="acct-title">Неприключени работи</div>
          {summary.openWorks.length === 0 ? <div>Няма неприключени работи.</div> : <ul>{summary.openWorks.map((w, n) => <li key={n}>{openWorkLine(w)}</li>)}</ul>}
        </section>
      )}
      {decisions && "refused" in decisions && <div className="as-refused" role="alert" style={CARD}>{decisions.refused}</div>}
      {view.kind === "ok" && (
        <div style={CARD}>
          <ActForm act={adopt} hidden={{ entrance: entranceId }} title="Приета нова редакция на плана" button="Впиши плана"
            hint={`По един ред на работа: „година; вид; клас; сума в евро; обща част“. Вид: ${Object.values(WORKS).join(", ")}. Клас: ${Object.values(WORKS_CLASS).join(", ")}.`}
            fields={[
              { name: "decision", label: "Решение на общото събрание", options: offers }, { name: "other", label: "или идентификатор на друго решение" },
              { name: "adoptedOn", label: "Приет на", type: "date" }, { name: "fromYear", label: "От година" }, { name: "toYear", label: "До година" },
              { name: "items", label: "Работи по плана", type: "textarea" },
            ]} />
        </div>
      )}
    </EntranceShell>
  );
}
