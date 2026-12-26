import { api, type Schemas } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { options } from "@/lib/maintenance";
import { dayOf } from "@/lib/registers";
import { unansweredBy } from "@/lib/refusal";
import { ACCESS, ANSWER, PURPOSE, SIGNERS } from "@/lib/repairAccess";
import { ActForm } from "@/app/(console)/ActForm";
import PartyPicker from "../PartyPicker";
import { documentsOf } from "../documents";
import { answerAccess, escalateAccess, recordMayorOrder, requestAccess, requestMayor } from "./actions";

/** The requests for access to units for one work order: notice, answer, escalation (WEB-118), and the mayor route (WEB-121). Every status is the API's. */
// Rule: PM-MNT-004
export default async function Access({ entrance, order }: { entrance: string; order: Schemas["WorkOrder"] }) {
  const path = { entranceId: entrance };
  const [listed, units, stored] = await Promise.all([
    reach(() => api.GET("/api/maintenance/entrances/{entranceId}/access-requests", { params: { path } })),
    reach(() => api.GET("/api/registry/entrances/{entranceId}/units", { params: { path } })),
    documentsOf(entrance),
  ]);
  // only works the general assembly approved go to the mayor on a refusal; the API judges it again
  const approved = order.history.some((h) => h.status === "APPROVED");
  const requests = listed?.data?.filter((r) => r.workOrderId === order.workOrderId);
  const named = new Map((units?.data ?? []).map((u) => [u.id, u.designation]));
  const hidden = { entrance, order: order.workOrderId };
  return (
    <>
      <div className="acct-title">Достъп до обекти</div>
      {!requests && <div className="as-refused" role="alert">{unansweredBy(listed, "исканията за достъп")}</div>}
      {!units?.data && <div className="as-refused" role="alert">{unansweredBy(units, "обектите на входа")}</div>}
      {stored.refused && <div className="as-refused" role="alert">{stored.refused}</div>}
      {requests?.length === 0 && <div>Няма искания за достъп.</div>}
      {requests?.map((r) => (
        <div key={r.requestId}>
          <div>Обект {named.get(r.unitId) ?? r.unitId.slice(0, 8)} — {PURPOSE[r.purpose]} на {dayOf(r.accessOn)};{" "}
            уведомление от {dayOf(r.noticeGivenOn)}, отговор до {dayOf(r.answerDueOn)}{" "}
            {r.status && <span className={`badge ${r.status === "GRANTED" ? "calm" : "crit"}`}>{ACCESS[r.status]}</span>}</div>
          {r.answer && <div>Отговор от {dayOf(r.answer.answeredOn)}: {ANSWER[r.answer.answer]}{r.answer.refusalReason ? ` — ${r.answer.refusalReason}` : ""}</div>}
          {r.escalation && <div>Ескалирано на {dayOf(r.escalation.escalatedOn)}: {r.escalation.note}</div>}
          {r.mayorRequest && <div>Протокол за отказа от {dayOf(r.mayorRequest.refusalRecordedOn)}, подписан от управителния съвет и собственици {r.mayorRequest.signingOwners.map((id) => id.slice(0, 8)).join(", ")}.
            Искане до кмета от {dayOf(r.mayorRequest.requestedOn)}{r.mayorRequest.orderDueOn ? `, заповед до ${dayOf(r.mayorRequest.orderDueOn)}` : ""}.</div>}
          {r.mayorOrder && <div>Заповед на кмета от {dayOf(r.mayorOrder.orderedOn)}.</div>}
          {r.answer?.answer === "REFUSED" && !r.mayorRequest && approved && (
            <>
              <PartyPicker id={`parties-signers-${r.requestId}`} entrance={entrance} role="OWN" margin="12px 0 0" />
              <ActForm act={requestMayor} hidden={{ ...hidden, request: r.requestId }} title="Искане до кмета" button="Впиши искането до кмета"
                hint="Протоколът за отказа се подписва от управителния съвет и от собственици на други обекти."
                fields={[
                  { name: "document", label: "Протокол за отказа — съхранен документ", options: stored.offers },
                  { name: "file", label: "или качете нов (PDF или снимка)", type: "file" },
                  { name: "refusalRecordedOn", label: "Протоколът е съставен на", type: "date" },
                  ...SIGNERS.map((name) => ({ name, label: "Собственик, подписал протокола", list: `parties-signers-${r.requestId}` })),
                  { name: "requestedOn", label: "Искането до кмета е подадено на", type: "date" },
                  { name: "requestDocument", label: "Искането — съхранен документ (по желание)", options: stored.offers },
                ]} />
            </>
          )}
          {r.mayorRequest && !r.mayorOrder && <ActForm act={recordMayorOrder} hidden={{ ...hidden, request: r.requestId }} title="Заповед на кмета" button="Впиши заповедта"
            fields={[
              { name: "orderedOn", label: "Издадена на", type: "date" }, { name: "document", label: "Заповедта — съхранен документ", options: stored.offers },
              { name: "file", label: "или я качете (PDF или снимка)", type: "file" },
            ]} />}
          {!r.answer && !r.escalation && <ActForm act={answerAccess} hidden={{ ...hidden, request: r.requestId }} title="Отговор на собственика" button="Впиши отговора"
            fields={[{ name: "answer", label: "Отговор", options: options(ANSWER) }, { name: "answeredOn", label: "Получен на", type: "date" }, { name: "refusalReason", label: "Причина за отказа" }]} />}
          {(r.status === "REFUSED" || r.status === "UNANSWERED") && <ActForm act={escalateAccess} hidden={{ ...hidden, request: r.requestId }} title="Ескалация" button="Впиши ескалацията"
            fields={[{ name: "note", label: "Как е ескалирано", type: "textarea" }, { name: "evidence", label: "Документ — идентификатор (по желание)" }]} />}
        </div>
      ))}
      <ActForm act={requestAccess} hidden={hidden} title="Ново искане за достъп" button="Впиши искането"
        hint="Срокът за отговор се посочва, когато системата не го определя сама."
        fields={[
          { name: "unit", label: "Обект", options: (units?.data ?? []).map((u) => ({ value: u.id, label: u.designation })) },
          { name: "purpose", label: "Цел", options: options(PURPOSE) }, { name: "noticeGivenOn", label: "Уведомен на", type: "date" },
          { name: "answerDueOn", label: "Отговор до", type: "date" }, { name: "accessOn", label: "Достъп на", type: "date" },
          { name: "noticeDocument", label: "Уведомление — идентификатор на документа (по желание)" },
        ]} />
    </>
  );
}
