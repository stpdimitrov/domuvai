import { api, type Schemas } from "@/lib/api/client";
import { eur, reach } from "@/lib/console";
import { APPROVAL, BODY, CLASS, STATUS, WORKS_CATEGORY, options, stepsOf, warrantyNote } from "@/lib/maintenance";
import { dayOf } from "@/lib/registers";
import { unansweredBy } from "@/lib/refusal";
import { sofiaLocal } from "@/lib/sofia";
import { ActForm } from "@/app/(console)/ActForm";
import Access from "./Access";
import { documentsOf } from "../documents";
import { passedDecisions } from "../charges/decisions";
import { approveTender, attachQuote, complete, recordDecision, takeUrgent } from "./actions";

/** One work order: its route, its steps and its tender (WEB-116). Every refusal is the API's words. */
// Rule: PM-MNT-001, PM-MNT-002, PM-MNT-003, PM-MNT-013
export default async function OrderDetail({ entrance, order }: { entrance: string; order: Schemas["WorkOrder"] }) {
  const path = { entranceId: entrance, workOrderId: order.workOrderId };
  const [tender, decisions, quotesDocs, minutesDocs] = await Promise.all([
    reach(() => api.GET("/api/maintenance/entrances/{entranceId}/work-orders/{workOrderId}/tender", { params: { path } })),
    passedDecisions(entrance),
    documentsOf(entrance, "FILING"),
    documentsOf(entrance, "PROTOCOL"),
  ]);
  const offers = "passed" in decisions ? decisions.passed.map((d) => ({ value: d.id, label: d.label })) : [];
  const hidden = { entrance, order: order.workOrderId };
  const open = stepsOf(order);
  const t = tender?.data;
  const warranty = order.completion ? warrantyNote(order.completion) : null;
  return (
    <section className="co-card as-facts" style={{ margin: "16px 24px" }}>
      <div className="acct-title">{order.description}</div>
      <div><span className="k">Клас</span>{CLASS[order.workClass]} — {APPROVAL[order.route.approval]}</div>
      <div><span className="k">Състояние</span>{STATUS[order.status]}</div>
      {order.route.pending && <div><span className="k">Чака</span>{order.route.pending}</div>}
      <ul>{order.history.map((h) => <li key={h.seq}>{dayOf(sofiaLocal(h.recordedAt).slice(0, 10))} — {STATUS[h.status]} ({h.rule}){h.fundedFrom ? ", от фонда за ремонт и обновяване" : ""}</li>)}</ul>
      {order.ratification && <div role="status"><span className="badge warn">за утвърждаване от общото събрание</span> {order.ratification.text}</div>}
      {order.completion && <div><span className="k">Изпълнена</span>{order.completion.contractor}, {dayOf(order.completion.completedOn)}; гаранция до {dayOf(order.completion.warrantyEnds)}</div>}
      {warranty && <div role="status">{warranty.short && <span className="badge warn">кратка гаранция</span>} {warranty.text}</div>}
      {"refused" in decisions && <div className="as-refused" role="alert">{decisions.refused}</div>}
      {open.urgent && <ActForm act={takeUrgent} hidden={hidden} title="Неотложно възлагане" button="Възложи като неотложна"
        hint="По постоянно решение на общото събрание; разходът е от фонда за ремонт и се утвърждава от следващото събрание."
        fields={[{ name: "decision", label: "Решение с постоянното овластяване", options: offers }]} />}
      {open.decision && <ActForm act={recordDecision} hidden={hidden} title="Решение на общото събрание" button="Впиши решението"
        fields={[{ name: "decision", label: "Прието решение", options: offers }, { name: "other", label: "или идентификатор на друго решение (напр. отхвърлено)" }]} />}
      {open.completion && <ActForm act={complete} hidden={hidden} title="Изпълнение" button="Запиши изпълнението"
        fields={[{ name: "contractor", label: "Изпълнител" }, { name: "completedOn", label: "Изпълнено на", type: "date" }, { name: "warrantyMonths", label: "Гаранция по договора, месеци" },
          { name: "worksCategory", label: "Категория на работите (за законовия минимум)", options: options(WORKS_CATEGORY) },
          { name: "commissionedOn", label: "Въведено в експлоатация на", type: "date" }]} />}

      <div className="acct-title">Оферти</div>
      {!t && <div className="as-refused" role="alert">{unansweredBy(tender, "офертите по поръчката")}</div>}
      {(quotesDocs.refused ?? minutesDocs.refused) && <div className="as-refused" role="alert">{quotesDocs.refused ?? minutesDocs.refused}</div>}
      {t && (
        <>
          {t.quotes.length === 0 && <div>Няма приложени оферти.</div>}
          <ol>{t.quotes.map((q) => <li key={q.quoteId}>{eur(q.amountMinor)} — {q.contractor}{q.quoteId === t.lowestQuoteId ? " (най-ниска)" : ""}</li>)}</ol>
          {t.setting && <div>Над {eur(t.setting.thresholdMinor)} са нужни {t.setting.quotesRequired} оферти (от {dayOf(t.setting.effectiveFrom)}).</div>}
          {!t.approval && t.quotesShort > 0 && <div role="status"><span className="badge warn">за най-ниската не достигат {t.quotesShort} оферти</span></div>}
          {t.approval ? (
            <div role="status">
              <span className="badge calm">одобрена</span> {BODY[t.approval.body]}, {dayOf(t.approval.approvedOn)}: {t.quotes.find((q) => q.quoteId === t.approval?.quoteId)?.contractor}
            </div>
          ) : (
            <>
              <ActForm act={attachQuote} hidden={hidden} title="Нова оферта" button="Приложи офертата"
                fields={[{ name: "contractor", label: "Изпълнител" }, { name: "amount", label: "Сума, €" }, { name: "document", label: "Офертата — съхранен документ", options: quotesDocs.offers }, { name: "file", label: "или качете нова (PDF или снимка)", type: "file" }]} />
              {t.quotes.length > 0 && <ActForm act={approveTender} hidden={hidden} title="Одобряване" button="Одобри офертата"
                fields={[
                  { name: "body", label: "Орган", options: options(BODY) },
                  { name: "quote", label: "Оферта", options: t.quotes.map((q) => ({ value: q.quoteId, label: `${q.contractor} — ${eur(q.amountMinor)}` })) },
                  { name: "decision", label: "Решение на общото събрание (за ОС)", options: offers },
                  { name: "reference", label: "Номер на протокола на УС (за УС)" },
                  { name: "document", label: "Протокол на УС — съхранен документ (за УС)", options: minutesDocs.offers },
                  { name: "file", label: "или качете протокола (за УС)", type: "file" },
                  { name: "paperLocation", label: "Къде се пази оригиналът на качения протокол" },
                  { name: "paperCustodian", label: "Кой пази оригинала" },
                ]} />}
            </>
          )}
        </>
      )}
      <Access entrance={entrance} order={order} />
    </section>
  );
}
