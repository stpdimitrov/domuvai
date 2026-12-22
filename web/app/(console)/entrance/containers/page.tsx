import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL } from "@/lib/api/client";
import { entranceAt, reach } from "@/lib/console";
import { citedOf, dayOf, offersOf } from "@/lib/registers";
import { unanswered, unansweredBy } from "@/lib/refusal";
import NoEntrance from "@/app/(console)/NoEntrance";
import { AcknowledgeForm, ApplicationForm } from "./Forms";

export const metadata: Metadata = { title: "Заявления за контейнери — Етаж" };

const NOTE = { padding: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" };
const CARD = { margin: "16px 24px" };

/**
 * The entrance's applications for waste containers (WEB-114): each tracked with its decision, its status and the
 * municipality's acknowledgement slot, and the form that records one. A refusal is shown in the API's words.
 */
// Rule: PM-REG-007
export default async function ContainersPage({ searchParams }: { searchParams: Promise<{ entrance?: string; done?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const path = { entranceId: view.kind === "ok" ? view.entrance.id : "" };
  const [listed, decisions] = view.kind === "ok"
    ? await Promise.all([
        reach(() => api.GET("/api/registry/entrances/{entranceId}/container-applications", { params: { path } })),
        reach(() => api.GET("/api/registry/entrances/{entranceId}/binding-decisions", { params: { path } })),
      ])
    : [null, null];
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill">
            <span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span>
          </span>
          <span className="meta">Заявления за контейнери</span>
        </div>
      </div>
      {view.kind === "ok" ? (
        <>
          {asked.done === "filed" && <div role="status" style={NOTE}>Заявлението е записано.</div>}
          {asked.done === "acknowledged" && <div role="status" style={NOTE}>Потвърждението е вписано.</div>}
          {!listed?.data && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(listed, "заявленията за контейнери")}</div>}
          {listed?.data?.length === 0 && <div style={NOTE}>Няма записани заявления за контейнери.</div>}
          {listed?.data?.map((a) => (
            <section key={a.id} className="co-card as-facts" style={CARD}>
              <div className="acct-title">{a.containers} {a.containers === 1 ? "контейнер" : "контейнера"} · подадено {dayOf(a.submittedOn)}</div>
              <div><span className="k">Решение</span>{citedOf(decisions?.data ?? [], a.decisionId)}</div>
              {a.acknowledgement
                ? <div><span className="badge calm">потвърдено</span> № {a.acknowledgement.reference} от {dayOf(a.acknowledgement.acknowledgedOn)}</div>
                : <><div><span className="badge warn">чака потвърждение от общината</span></div><AcknowledgeForm entrance={view.entrance.id} application={a.id} /></>}
            </section>
          ))}
          {!decisions?.data && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(decisions, "решенията на входа")}</div>}
          {decisions?.data && <ApplicationForm entrance={view.entrance.id} offers={offersOf(decisions.data)} />}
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
