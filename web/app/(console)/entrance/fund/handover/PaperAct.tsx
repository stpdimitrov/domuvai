import type { Schemas } from "@/lib/api/client";
import { unansweredBy } from "@/lib/refusal";
import { ActForm } from "@/app/(console)/ActForm";
import { recordPaperAct } from "./recordPaperAct";

type Answer = { data?: Schemas["HandoverPaperActView"]; error?: unknown; response: Response } | null;

const AS = { INCOMING: "приемащата страна", ADMINISTRATOR: "администратора" } as const;
const date = (iso: string) => iso.split("-").reverse().join(".");

/**
 * The paper act of a statement (WEB-150): shown as the API keeps it — an owner gets it without who recorded it
 * (PM-SEC-002) — or, when the API answers that none is recorded (404), the form that records one.
 */
// Rule: PM-GOV-018, PM-SEC-002
export default function PaperAct({ answer, entrance, statement, basisHash }: { answer: Answer; entrance: string; statement: string; basisHash: string }) {
  const act = answer?.data;
  const none = !act && answer?.response.status === 404;
  return (
    <div style={{ margin: "0 24px 16px", font: "400 13px/1.6 'IBM Plex Sans'" }} role="region" aria-label="Хартиен акт">
      <div className="acct-title">Хартиен акт за предаване</div>
      {!act && !none && <div className="as-refused" role="alert">{unansweredBy(answer, "хартиения акт")}</div>}
      {act && (
        <div>
          Подписан на {date(act.signedOn)} · документ {act.evidenceRef} · записан на {date(act.recordedOn)} от {AS[act.recordedAs]}
          {act.recordedByParty && <> (<code>{act.recordedByParty}</code>)</>} · хеш <code>{act.signedHash}</code>
        </div>
      )}
      {none && (
        <>
          <div>Няма записан хартиен акт.</div>
          <ActForm act={recordPaperAct} hidden={{ entrance, statement }} button="Запиши хартиения акт"
            hint="Когато предаващата страна е подписала на хартия. Записва го приемащата страна от отчета или администраторът; веднъж записан, не се променя. Актът не заменя електронните подписи на отчета."
            fields={[
              { name: "signedHash", label: "Хеш на отчета, за който е актът", value: basisHash },
              { name: "evidenceRef", label: "Документ, който доказва подписването" },
              { name: "signedOn", label: "Подписан на", type: "date" },
            ]} />
        </>
      )}
    </div>
  );
}
