import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL } from "@/lib/api/client";
import { entranceAt, isProfessional, reach } from "@/lib/console";
import NoEntrance from "@/app/(console)/NoEntrance";
import { breachWords, levelWords, MISSING, ROLE } from "@/lib/firmContract";
import { unanswered, unansweredBy } from "@/lib/refusal";
import { AgreementForm, TierForm } from "./FirmForms";

export const metadata: Metadata = { title: "Договор с фирмата — Етаж" };

const BODY = { margin: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" } as const;
const date = (iso: string) => iso.split("-").reverse().join(".");

/**
 * The firm's onboarding on this entrance (WEB-141): the checklist with its data agreement, the service tiers its mandate
 * names and the breaches of their targets, read-only. Every read is the API's and a refusal is shown in its words; the forms
 * are offered for the firm's mandate in force, and the API decides who may record. A self-managed deployment has no firm
 * (Rule: PM-PMC-014), so nothing is offered there.
 */
// Rule: PM-SEC-006, PM-PMC-012, PM-PMC-014
export default async function FirmContractPage({ searchParams }: { searchParams: Promise<{ entrance?: string }> }) {
  const { entrance: asked } = await searchParams;
  const view = await entranceAt(asked);
  const pro = await isProfessional();
  const id = view.kind === "ok" && pro ? view.entrance.id : null;
  const path = id ? { params: { path: { entranceId: id } } } : null;
  const onboarding = path ? await reach(() => api.GET("/api/identity/entrances/{entranceId}/mandates/firm-onboarding", path)) : null;
  const tiers = path ? await reach(() => api.GET("/api/identity/entrances/{entranceId}/mandates/service-tiers", path)) : null;
  const report = path ? await reach(() => api.GET("/api/identity/entrances/{entranceId}/service-breaches", path)) : null;
  const firm = onboarding?.data?.mandateId;                  // the firm's mandate in force, as the API names it
  const down = <div className="as-refused" role="alert">Бекендът не отговаря на <code>{API_URL}</code>.</div>;
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill"><span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span></span>
          <span className="meta">Договор с фирмата</span>
        </div>
      </div>
      {view.kind === "ok" && id ? (
        <>
          <div style={BODY}>
            <div className="acct-title">Въвеждане на фирмата</div>
            {!onboarding && down}
            {onboarding && !onboarding.data && <div className="as-refused" role="alert">{unansweredBy(onboarding, "списъка за въвеждане на фирмата")}</div>}
            {onboarding?.data && !firm && <div>Няма действащ мандат на фирма в този вход.</div>}
            <ul>
              {onboarding?.data?.items.map((i) => (
                <li key={i.item} data-onboarding={i.item}>
                  {i.item === "DATA_AGREEMENT" ? "Договор за личните данни" : i.item} ({i.rule}) · {i.open
                    ? `не е завършен — липсва: ${i.missing.map((m) => MISSING[m]).join(", ")}`
                    : "завършен"}
                  {i.dataAgreement?.role && ` · фирмата е ${ROLE[i.dataAgreement.role]}`}
                  {i.dataAgreement?.agreementDocumentId && <> · документ <code>{i.dataAgreement.agreementDocumentId}</code></>}
                </li>
              ))}
            </ul>
          </div>
          {firm && <AgreementForm entrance={id} mandate={firm} />}
          <div style={BODY}>
            <div className="acct-title">Нива на обслужване</div>
            {!tiers && down}
            {tiers && !tiers.data && <div className="as-refused" role="alert">{unansweredBy(tiers, "нивата на обслужване")}</div>}
            {tiers?.data?.length === 0 && <div>Няма вписано ниво на обслужване.</div>}
            <ul>
              {tiers?.data?.map((t) => (
                <li key={`${t.mandateId} ${t.inForceFrom}`} data-tier={t.tier}>
                  {t.tier} · в сила от {date(t.inForceFrom)}
                  <ul>{t.levels.map((l, i) => <li key={i}>{levelWords(l)}</li>)}</ul>
                </li>
              ))}
            </ul>
          </div>
          {firm && <TierForm entrance={id} mandate={firm} />}
          <div style={BODY}>
            <div className="acct-title">Просрочени и изтичащи срокове</div>
            {!report && down}
            {report && !report.data && <div className="as-refused" role="alert">{unansweredBy(report, "просрочените срокове")}</div>}
            {report?.data && !report.data.tier && <div>Няма ниво на обслужване в сила днес, затова не се следят срокове.</div>}
            {report?.data?.tier && report.data.breaches.length === 0 && <div>Няма просрочени срокове по ниво „{report.data.tier}“.</div>}
            <ul>
              {report?.data?.breaches.map((b) => <li key={`${b.itemId} ${b.service} ${b.target}`} data-breach={b.state}>{breachWords(b)}</li>)}
            </ul>
          </div>
        </>
      ) : (
        <div style={BODY}>
          {view.kind === "ok" && <>В самоуправляван вход няма фирма — няма договор и нива на обслужване.</>}
          {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>. Стартирайте го (<code>app/</code>) и опреснете страницата.</>}
          {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
          {view.kind === "none" && <NoEntrance />}
          {view.kind === "unknown" && <>Входът <code>{view.id}</code> не е регистриран.</>}
        </div>
      )}
    </>
  );
}
