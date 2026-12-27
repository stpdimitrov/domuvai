import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL } from "@/lib/api/client";
import { entranceAt, isProfessional, reach } from "@/lib/console";
import NoEntrance from "@/app/(console)/NoEntrance";
import PartyName from "@/app/(console)/PartyName";
import { unanswered, unansweredBy } from "@/lib/refusal";
import { assignmentDates } from "@/lib/staffDelegation";
import { AssignForm, EndAssignmentForm, PowersForm } from "./StaffForms";

export const metadata: Metadata = { title: "Екип и правомощия — Етаж" };

const BODY = { margin: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" } as const;
const date = (iso: string) => iso.split("-").reverse().join(".");

/**
 * The firm's staff on this entrance and the powers the general assembly delegated to the firm (WEB-140). Both reads are the
 * API's; a refusal is shown in its words. Only the deployment's administrator may record — every form is offered, and the
 * API's refusal is shown. A self-managed deployment has no firm (Rule: PM-PMC-014), so nothing is offered there.
 */
// Rule: PM-PMC-005, PM-PMC-007, PM-PMC-017, PM-PMC-014
export default async function StaffPage({ searchParams }: { searchParams: Promise<{ entrance?: string }> }) {
  const { entrance: asked } = await searchParams;
  const view = await entranceAt(asked);
  const pro = await isProfessional();
  const path = view.kind === "ok" && pro ? { params: { path: { entranceId: view.entrance.id } } } : null;
  const staff = path ? await reach(() => api.GET("/api/identity/entrances/{entranceId}/staff-assignments", path)) : null;
  const lists = path ? await reach(() => api.GET("/api/identity/entrances/{entranceId}/mandates/delegated-powers", path)) : null;
  const contract = path ? await reach(() => api.GET("/api/identity/entrances/{entranceId}/mandates/firm-contract", path)) : null;
  const firm = contract?.data?.mandateId;                  // the firm's mandate in force, as the API names it
  const down = <div className="as-refused" role="alert">Бекендът не отговаря на <code>{API_URL}</code>.</div>;
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill"><span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span></span>
          <span className="meta">Екип и правомощия</span>
        </div>
      </div>
      {view.kind === "ok" && pro ? (
        <>
          <div style={BODY}>
            <div className="acct-title">Служители на фирмата в този вход</div>
            {!staff && down}
            {staff && !staff.data && <div className="as-refused" role="alert">{unansweredBy(staff, "назначаванията")}</div>}
            {staff?.data?.length === 0 && <div>Няма вписано назначаване.</div>}
            <ul>
              {staff?.data?.map((a) => (
                <li key={a.id} data-assignment={a.id}>
                  лице <PartyName id={a.personId} /> · {assignmentDates(a)} · {a.assignmentRef} · номер <code>{a.id}</code>
                </li>
              ))}
            </ul>
          </div>
          <div style={BODY}>
            <div className="acct-title">Правомощия, възложени на фирмата</div>
            <div className="as-hint">Всичко извън списъка остава за избрания председател.</div>
            {!lists && down}
            {lists && !lists.data && <div className="as-refused" role="alert">{unansweredBy(lists, "списъка с правомощия")}</div>}
            {lists?.data?.length === 0 && <div>Няма вписан списък с правомощия.</div>}
            <ul>
              {lists?.data?.map((l) => (
                <li key={l.id} data-checklist={l.id}>
                  в сила от {date(l.inForceFrom)} · {l.powers.length ? l.powers.map((p) => <code key={p} style={{ marginRight: 6 }}>{p}</code>) : "не се възлага нищо"} · {l.decisionRef} · мандат <code>{l.mandateId}</code>
                </li>
              ))}
            </ul>
          </div>
          <AssignForm entrance={view.entrance.id} mandate={firm} />
          <EndAssignmentForm entrance={view.entrance.id} />
          <PowersForm entrance={view.entrance.id} mandate={firm} />
        </>
      ) : (
        <div style={BODY}>
          {view.kind === "ok" && <>В самоуправляван вход няма фирма — няма служители и възложени правомощия.</>}
          {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>. Стартирайте го (<code>app/</code>) и опреснете страницата.</>}
          {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
          {view.kind === "none" && <NoEntrance />}
          {view.kind === "unknown" && <>Входът <code>{view.id}</code> не е регистриран.</>}
        </div>
      )}
    </>
  );
}
