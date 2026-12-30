import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL } from "@/lib/api/client";
import { entranceAt, isProfessional, reach } from "@/lib/console";
import { officesIn } from "@/lib/deployment";
import PartyName from "@/app/(console)/PartyName";
import { chairWords, OFFICE } from "@/lib/mandate";
import { unanswered, unansweredBy } from "@/lib/refusal";
import { groundWords } from "@/lib/serviceRefusal";
import { BoardForm, EndForm, RecordForm, RefusalForm, RegisterForm, TieForm, UntieForm } from "./MandateForms";
import NoEntrance from "@/app/(console)/NoEntrance";
import { ASSOCIATION_FORMS, associationRead } from "@/lib/association";
import { CLOSED_COMPLEX, contractLine } from "@/lib/managementContract";
import { AssociationForm, BulstatForm, ContractForm, InsuranceForm } from "./AssociationForms";
import { foundingShown, generatedLine, STEP } from "@/lib/obligations";
import { ActForm } from "@/app/(console)/ActForm";
import { documentsOf } from "../documents";
import { declareActivity, fileStep, generateAgreement } from "./associationActions";
import { ANSWERS, yearRow } from "@/lib/associationActivity";
import { bulstatLine, contractShown, insuranceShown, renewalNote } from "@/lib/firmRecords";
import { endAccess, grantAccess } from "./municipalActions";
import { endable, grantLine } from "@/lib/municipalAccess";

export const metadata: Metadata = { title: "Мандати и входове — Етаж" };

const BODY = { margin: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" } as const;
const date = (iso: string) => iso.split("-").reverse().join(".");
const STANDING: Record<string, string> = { IN_TERM: "в мандат", ELECTION_DUE: "изборът се дължи", EXPIRED_ACTING: "изпълнява след срока" };

/**
 * The mandates in force at the entrance today, and the forms that record one and end one (WEB-49), elect a management board as one act (WEB-71, Rule: PM-GOV-003), and tie a login to a party and untie it (WEB-49b).
 * "Today", the term and when an election is due are the API's (Rule: PM-GOV-004, PM-GOV-005) — shown as answered, no date
 * arithmetic here. Only the deployment's administrator may record or end one (Rule: PM-SEC-001): every form is
 * offered, and a refusal is shown in the API's words.
 * The entrance's refusals to serve on the board (WEB-85, Rule: PM-GOV-009) are listed as the API reads them — the person,
 * the day, the statutory ground and the protocol — and recorded on their own form, its ground a choice of the two.
 * The professional manager's entry in the register is recorded on the firm's mandate the API names as in force today
 * (WEB-95, Rule: PM-PMC-001); the form is offered with that mandate's id, or empty where the API names none.
 * The entrance's own form of management (WEB-100): where an association manages it, its founding agreement as stored
 * (Rule: PM-GOV-013), or the form that records it (Rule: PM-GOV-011); where it is a closed complex, its management contract's
 * records, first to latest, one not entered in the Registry Agency flagged as such (Rule: PM-ORG-006, PM-ORG-007).
 * The deployment's mode (WEB-101, Rule: PM-PMC-014): a self-managed one has no company, so the firm's office, its
 * delegation field and the register-entry form are not offered, and the register is not read; every statutory form stays.
 * WEB-148: the agreement's document (Rule: PM-GOV-013, PM-SYS-003) and the filing's steps with evidence (Rule: PM-GOV-012).
 * WEB-153: the recorded steps and the next one's due day, as the API reads them (Rule: PM-GOV-012).
 * WEB-106: the association's BULSTAT and whether it can apply for a grant, as stored, and the form that records it (Rule:
 * PM-REG-005); in a professional deployment, the firm's contract — its term, the cap and any warning as the API gives them,
 * and no automatic renewal (Rule: PM-PMC-006) — the register entry's renewal (WEB-124, Rule: PM-PMC-002) — and the manager's liability insurance, its standing as the API judges it,
 * and the form that records a policy (Rule: PM-PMC-003).
 * WEB-149: the municipality's access is granted and ended here (Rule: PM-SEC-001).
 * WEB-151: its accesses are listed as the API reads them, and one is ended by choosing it from them (Rule: PM-SEC-001).
 * WEB-161: where an association manages it, the years answered or with a reporting task, and the form that records the
 * board's answer for one (Rule: PM-REG-012).
 */
// Rule: PM-REG-012, PM-GOV-012, PM-SYS-003, PM-REG-005, PM-PMC-006, PM-PMC-002, PM-PMC-003, PM-PMC-014, PM-GOV-003, PM-GOV-004, PM-GOV-005, PM-GOV-009, PM-FUND-004, PM-PMC-001, PM-SEC-001, PM-GOV-011, PM-GOV-013, PM-ORG-006, PM-ORG-007
export default async function MandatesPage({ searchParams }: { searchParams: Promise<{ entrance?: string; filed?: string; document?: string; stored?: string; declared?: string }> }) {
  const { entrance: asked, filed, document, stored, declared } = await searchParams;
  const view = await entranceAt(asked);
  const read = view.kind === "ok" ? await reach(() => api.GET("/api/identity/entrances/{entranceId}/mandates", { params: { path: { entranceId: view.entrance.id } } })) : null;
  const refusals = view.kind === "ok" ? await reach(() => api.GET("/api/identity/entrances/{entranceId}/mandates/refusals", { params: { path: { entranceId: view.entrance.id } } })) : null;
  const accesses = view.kind === "ok" ? await reach(() => api.GET("/api/identity/entrances/{entranceId}/municipal-access", { params: { path: { entranceId: view.entrance.id } } })) : null;
  const pro = await isProfessional();
  const firm = view.kind === "ok" && pro ? await reach(() => api.GET("/api/identity/entrances/{entranceId}/mandates/pm-registration", { params: { path: { entranceId: view.entrance.id } } })) : null;
  const term = view.kind === "ok" && pro ? await reach(() => api.GET("/api/identity/entrances/{entranceId}/mandates/firm-contract", { params: { path: { entranceId: view.entrance.id } } })) : null;
  const contractNow = term?.data ? contractShown(term.data) : null;
  const insurance = firm?.data?.insurance ? insuranceShown(firm.data.insurance) : null;
  const renewal = firm?.data ? renewalNote(firm.data) : null;
  const form = view.kind === "ok" ? view.entrance.managementForm : undefined;
  const association = view.kind === "ok" && ASSOCIATION_FORMS.includes(form ?? "")
    ? associationRead(await reach(() => api.GET("/api/identity/entrances/{entranceId}/association", { params: { path: { entranceId: view.entrance.id } } })))
    : null;
  const evidence = association && view.kind === "ok" ? await documentsOf(view.entrance.id) : null;
  const founding = association && view.kind === "ok"
    ? await reach(() => api.GET("/api/compliance/entrances/{entranceId}/founding-filings", { params: { path: { entranceId: view.entrance.id } } }))
    : null;
  const filings = founding?.data ? foundingShown(founding.data) : null;
  const activity = association && view.kind === "ok"
    ? await reach(() => api.GET("/api/compliance/entrances/{entranceId}/association-activity", { params: { path: { entranceId: view.entrance.id } } }))
    : null;
  const contracts = view.kind === "ok" && form === CLOSED_COMPLEX
    ? await reach(() => api.GET("/api/registry/entrances/{entranceId}/management-contracts", { params: { path: { entranceId: view.entrance.id } } }))
    : null;
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill"><span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span></span>
          <span className="meta">Мандати на управата</span>
        </div>
      </div>
      {view.kind === "ok" ? (
        <>
          <div style={BODY}>
            <div className="acct-title">Мандати на входа днес</div>
            {!read && <div className="as-refused" role="alert">Бекендът не отговаря на <code>{API_URL}</code>.</div>}
            {read && !read.data && <div className="as-refused" role="alert">{unansweredBy(read, "мандатите на входа")}</div>}
            {read?.data?.length === 0 && <div>Няма вписан мандат в сила днес.</div>}
            <ul>
              {read?.data?.map((m) => (
                <li key={m.mandateId}>
                  {OFFICE[m.role] ?? m.role}{chairWords(m) && <> · {chairWords(m)}</>} · лице <PartyName id={m.partyId} name={m.partyName} /> · от {date(m.validFrom)} до {date(m.validTo)} · {STANDING[m.standing.kind] ?? m.standing.kind}
                  {m.standing.actingSince && <> от {date(m.standing.actingSince)}</>}{m.standing.electBy && <> (изборът — до {date(m.standing.electBy)})</>}{m.standing.until && <> (в сила до {date(m.standing.until)})</>} · номер на мандата <code>{m.mandateId}</code>
                </li>
              ))}
            </ul>
            <div className="as-hint">Името стои до номера на лицето, когато системата го дава; иначе се показва само номерът.</div>
          </div>
          <div style={BODY}>
            <div className="acct-title">Откази от участие в управителния съвет</div>
            {!refusals && <div className="as-refused" role="alert">Бекендът не отговаря на <code>{API_URL}</code>.</div>}
            {refusals && !refusals.data && <div className="as-refused" role="alert">{unansweredBy(refusals, "отказите от участие в управителния съвет")}</div>}
            {refusals?.data?.length === 0 && <div>Няма вписан отказ.</div>}
            <ul>
              {refusals?.data?.map((r) => (
                <li key={r.refusalId} data-refusal={r.refusalId}>
                  лице <code>{r.partyId}</code> · на {date(r.on)} · основание: {groundWords(r.reason)} · протокол {r.protocolRef}
                </li>
              ))}
            </ul>
          </div>
          {association && (
            <div style={BODY}>
              <div className="acct-title">Сдружение на собствениците</div>
              {"failed" in association && <div className="as-refused" role="alert">{association.failed}</div>}
              {"none" in association && <div>Няма вписано споразумение за учредяване.</div>}
              {"agreement" in association && (
                <ul data-association>
                  <li>{association.agreement.name} · седалище {association.agreement.seat} · споразумение от {date(association.agreement.agreedOn)}</li>
                  <li>Цел: {association.agreement.purpose}</li>
                  <li>Ред за вземане на решения: {association.agreement.decisionOrder}</li>
                  {association.agreement.bodies.map((b) => <li key={b.name}>Орган {b.name} · състав: {b.composition} · мандат: {b.mandate}</li>)}
                  <li>Учредители ({association.agreement.foundersPct}% от идеалните части): {association.agreement.founders.map((f) => <span key={f.partyId}><code>{f.partyId}</code> ({f.idealPartsPct}%) </span>)}</li>
                  <li data-bulstat>{bulstatLine(association.agreement)}</li>
                </ul>
              )}
            </div>
          )}
          {association && "none" in association && <AssociationForm entrance={view.entrance.id} />}
          {association && "agreement" in association && <BulstatForm entrance={view.entrance.id} />}
          {association && (
            <div style={BODY}>
              {filed === "1" && <div role="status">Стъпката е записана.</div>}
              {document && <div role="status">{generatedLine(stored === "1")} Номер на документа: <code>{document}</code></div>}
              <ActForm act={generateAgreement} hidden={{ entrance: view.entrance.id }} title="Документ на споразумението" button="Състави документа"
                hint="Документът се съставя от системата на български език от вписаното споразумение (чл. 28 ЗУЕС)." />
              {evidence?.refused && <div className="as-refused" role="alert">{evidence.refused}</div>}
              <div className="acct-title">Вписани стъпки</div>
              {!founding && <div className="as-refused" role="alert">Бекендът не отговаря на <code>{API_URL}</code>.</div>}
              {founding && !founding.data && <div className="as-refused" role="alert">{unansweredBy(founding, "стъпките по вписването")}</div>}
              {filings && (
                <div data-founding>
                  {filings.steps.length === 0 && <div>Няма вписана стъпка.</div>}
                  <ul>{filings.steps.map((s) => <li key={s.id}>{s.line} · документ <code>{s.document}</code> · вписал <code>{s.by}</code></li>)}</ul>
                  <div>{filings.next}</div>
                </div>
              )}
              <ActForm act={fileStep} hidden={{ entrance: view.entrance.id }} title="Вписване на сдружението след учредяването" button="Запиши стъпката"
                hint="Всяка стъпка се записва веднъж, по ред, с документ за доказателство (чл. 29 ЗУЕС). Сроковете са в календара на задълженията."
                fields={[
                  { name: "step", label: "Стъпка", options: Object.entries(STEP).map(([value, label]) => ({ value, label })) },
                  { name: "happenedOn", label: "Ден", type: "date" },
                  { name: "document", label: "Документ за доказателство", options: evidence?.offers ?? [] },
                  { name: "file", label: "или качете файл", type: "file" },
                ]} />
              <div className="acct-title">Годишна декларация за дейността на сдружението</div>
              {declared && activity?.data?.some((y) => String(y.year) === declared && y.declaration) && <div role="status">Отговорът за {declared} г. е записан.</div>}
              {!activity && <div className="as-refused" role="alert">Бекендът не отговаря на <code>{API_URL}</code>.</div>}
              {activity && !activity.data && <div className="as-refused" role="alert">{unansweredBy(activity, "декларациите за дейността")}</div>}
              {activity?.data?.length === 0 && <div>Няма отговорена година и няма задача за отчет.</div>}
              <ul data-activity>
                {activity?.data?.map(yearRow).map((y) => (
                  <li key={y.year}>{y.title} · {y.answer}{y.evidence && <> · документ <code>{y.evidence}</code></>}{y.task && <div className="as-hint">{y.task}</div>}</li>
                ))}
              </ul>
              <ActForm act={declareActivity} hidden={{ entrance: view.entrance.id }} title="Отговор за приключила година" button="Запиши отговора"
                hint="Отговаря управителният съвет или управителят, с документ за доказателство. Един отговор за година."
                fields={[
                  { name: "year", label: "Година" },
                  { name: "answer", label: "Имаше ли дейност извън чл. 25, ал. 1 ЗУЕС?", options: ANSWERS },
                  { name: "document", label: "Документ за доказателство", options: evidence?.offers ?? [] },
                  { name: "file", label: "или качете файл", type: "file" },
                ]} />
            </div>
          )}
          {form === CLOSED_COMPLEX && (
            <div style={BODY}>
              <div className="acct-title">Договор за управление на затворения комплекс</div>
              {!contracts && <div className="as-refused" role="alert">Бекендът не отговаря на <code>{API_URL}</code>.</div>}
              {contracts && !contracts.data && <div className="as-refused" role="alert">{unansweredBy(contracts, "договора за управление")}</div>}
              {contracts?.data?.length === 0 && <div>Няма вписан договор за управление.</div>}
              <ul>{contracts?.data?.map((c) => <li key={c.id} data-contract={c.id}>{contractLine(c)} · номер на записа <code>{c.id}</code></li>)}</ul>
            </div>
          )}
          {form === CLOSED_COMPLEX && <ContractForm entrance={view.entrance.id} latest={contracts?.data?.at(-1)?.id} />}
          <RecordForm entrance={view.entrance.id} offices={officesIn(pro)} />
          <BoardForm entrance={view.entrance.id} />
          <EndForm entrance={view.entrance.id} />
          <RefusalForm entrance={view.entrance.id} />
          {pro && <RegisterForm entrance={view.entrance.id} mandate={firm?.data?.mandateId} />}
          <TieForm />
          <UntieForm />
          {/* Rule: PM-SEC-001 — the municipality's read-only access */}
          <div style={BODY}>
            <div className="acct-title">Достъпи на общината</div>
            {!accesses && <div className="as-refused" role="alert">Бекендът не отговаря на <code>{API_URL}</code>.</div>}
            {accesses && !accesses.data && <div className="as-refused" role="alert">{unansweredBy(accesses, "достъпите на общината")}</div>}
            {accesses?.data?.length === 0 && <div>Няма вписан достъп.</div>}
            <ul>
              {accesses?.data?.map((g) => <li key={g.accessId} data-access={g.accessId}>лице <code>{g.partyId}</code> · {grantLine(g)}</li>)}
            </ul>
            <ActForm act={grantAccess} hidden={{ entrance: view.entrance.id }} title="Достъп на общината" button="Впиши достъпа"
              hint="Общината вижда само приетата справка по ЗМДТ. Лицето се регистрира в „Регистър на входове и лица“."
              fields={[{ name: "party", label: "Номер на лицето на общината" }, { name: "validFrom", label: "От (първи ден)", type: "date" }, { name: "lastDay", label: "До (последен ден, ако има)", type: "date" }]} />
            <ActForm act={endAccess} hidden={{ entrance: view.entrance.id }} title="Приключване на достъпа на общината" button="Приключи достъпа"
              fields={[{ name: "access", label: "Достъп", options: endable(accesses?.data ?? []) }, { name: "lastDay", label: "Последен ден", type: "date" }]} />
          </div>
          {pro && (
            <div style={BODY}>
              <div className="acct-title">Договор с фирмата и застраховка на управителя</div>
              {!term && <div className="as-refused" role="alert">Бекендът не отговаря на <code>{API_URL}</code>.</div>}
              {term && !term.data && <div className="as-refused" role="alert">{unansweredBy(term, "договора с фирмата")}</div>}
              {contractNow && "none" in contractNow && <div>{contractNow.none}</div>}
              {contractNow && "term" in contractNow && (
                <ul data-firm-contract>
                  <li>{contractNow.term}</li>
                  {contractNow.cap && <li>{contractNow.cap}</li>}
                  {contractNow.warnings.map((w) => <li key={w} className="as-refused" role="alert">{w}</li>)}
                  <li>{contractNow.renewal}</li>
                </ul>
              )}
              {renewal && <div data-renewal>{renewal.map((l) => <div key={l}>{l}</div>)}</div>}   {/* Rule: PM-PMC-002 */}
              {insurance && (
                <ul data-insurance>
                  <li style={insurance.compliant ? undefined : { color: "#8E2318" }}>{insurance.status}</li>
                  {insurance.policies.map((p) => <li key={p}>{p}</li>)}
                </ul>
              )}
            </div>
          )}
          {pro && <InsuranceForm entrance={view.entrance.id} mandate={term?.data?.mandateId ?? firm?.data?.mandateId} />}
        </>
      ) : (
        <div style={BODY}>
          {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>. Стартирайте го (<code>app/</code>) и опреснете страницата.</>}
          {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
          {view.kind === "none" && <NoEntrance />}
          {view.kind === "unknown" && <>Входът <code>{view.id}</code> не е регистриран.</>}
        </div>
      )}
    </>
  );
}
