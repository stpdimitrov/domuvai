import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL } from "@/lib/api/client";
import { entranceAt, eur, reach } from "@/lib/console";
import { CLASS, STATUS, options } from "@/lib/maintenance";
import { dayOf } from "@/lib/registers";
import { unanswered, unansweredBy } from "@/lib/refusal";
import NoEntrance from "@/app/(console)/NoEntrance";
import { ActForm } from "@/app/(console)/ActForm";
import OrderDetail from "./OrderDetail";
import { raise, recordTenderSetting } from "./actions";

export const metadata: Metadata = { title: "Ремонтни поръчки — Етаж" };

const NOTE = { padding: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" };
const CARD = { margin: "16px 24px" };

/** The entrance's work orders, one of them opened by `?order=`, and its tender setting (WEB-116). */
// Rule: PM-MNT-001, PM-MNT-013
export default async function WorkOrdersPage({ searchParams }: { searchParams: Promise<{ entrance?: string; order?: string; done?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const path = { entranceId: view.kind === "ok" ? view.entrance.id : "" };
  const [listed, settings] = view.kind === "ok"
    ? await Promise.all([
        reach(() => api.GET("/api/maintenance/entrances/{entranceId}/work-orders", { params: { path } })),
        reach(() => api.GET("/api/maintenance/entrances/{entranceId}/tender-settings", { params: { path } })),
      ])
    : [null, null];
  const opened = listed?.data?.find((o) => o.workOrderId === asked.order);
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill"><span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span></span>
          <span className="meta">Ремонтни поръчки</span>
        </div>
      </div>
      {view.kind === "ok" ? (
        <>
          {asked.done === "1" && <div role="status" style={NOTE}>Записано.</div>}
          {!listed?.data && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(listed, "ремонтните поръчки")}</div>}
          {listed?.data?.length === 0 && <div style={NOTE}>Няма ремонтни поръчки.</div>}
          {!!listed?.data?.length && (
            <ul style={NOTE}>
              {listed.data.map((o) => (
                <li key={o.workOrderId}>
                  <Link href={`/entrance/work-orders?entrance=${view.entrance.id}&order=${o.workOrderId}`}>{o.description}</Link>
                  {" "}· {CLASS[o.workClass]} · <span className={`badge ${o.status === "ESCALATED" ? "crit" : "calm"}`}>{STATUS[o.status]}</span> · {dayOf(o.raisedOn)}
                </li>
              ))}
            </ul>
          )}
          {opened && <OrderDetail entrance={view.entrance.id} order={opened} />}
          <div style={CARD}>
            <ActForm act={raise} hidden={{ entrance: view.entrance.id }} title="Нова ремонтна поръчка" button="Заяви ремонта"
              fields={[{ name: "workClass", label: "Клас на ремонта", options: options(CLASS) }, { name: "description", label: "Какво трябва да се направи", type: "textarea" }]} />
          </div>
          <section className="co-card as-facts" style={CARD}>
            <div className="acct-title">Правило за офертите</div>
            {!settings?.data && <div className="as-refused" role="alert">{unansweredBy(settings, "правилата за офертите")}</div>}
            {settings?.data?.length === 0 && <div>Входът не е определил праг и брой оферти.</div>}
            {settings?.data?.map((s) => <div key={s.settingId}>От {dayOf(s.effectiveFrom)}: над {eur(s.thresholdMinor)} — {s.quotesRequired} оферти</div>)}
            <ActForm act={recordTenderSetting} hidden={{ entrance: view.entrance.id }} button="Запиши правилото"
              fields={[{ name: "threshold", label: "Праг, €" }, { name: "quotes", label: "Брой оферти над прага" }, { name: "from", label: "В сила от", type: "date" }]} />
          </section>
        </>
      ) : (
        <div style={NOTE}>
          {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>.</>}
          {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
          {view.kind === "none" && <NoEntrance />}
          {view.kind === "unknown" && <>Входът <code>{view.id}</code> не е регистриран.</>}
        </div>
      )}
    </>
  );
}
