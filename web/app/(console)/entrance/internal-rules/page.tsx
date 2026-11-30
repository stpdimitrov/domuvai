import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL } from "@/lib/api/client";
import { entranceAt, reach } from "@/lib/console";
import { dayAsked, dayShown, inPlaceOfVersions } from "@/lib/houseRules";
import { unanswered } from "@/lib/refusal";
import NoEntrance from "@/app/(console)/NoEntrance";
import HouseRulesForm from "./HouseRulesForm";
import VersionRecord from "./VersionRecord";

export const metadata: Metadata = { title: "Правилник за вътрешния ред — Етаж" };

const BODY = { margin: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" } as const;

/**
 * The versions of the entrance's internal rules — or, with `?on=<day>`, the one the API answers as in force that day —
 * and the form that records one (WEB-68). The web resolves no version and no date of its own (Rule: PM-GOV-017). Who
 * may read and who may record are the API's (Rule: PM-SEC-001): the form is offered to everyone, and a refusal is
 * shown in the API's words.
 */
// Rule: PM-GOV-017, PM-SEC-001
export default async function InternalRulesPage({ searchParams }: { searchParams: Promise<{ entrance?: string; on?: string | string[] }> }) {
  const { entrance: asked, on: askedOn } = await searchParams;
  const on = dayAsked(askedOn);
  const view = await entranceAt(asked);
  const read = view.kind === "ok"
    ? await reach(() => api.GET("/api/identity/entrances/{entranceId}/internal-rules", { params: { path: { entranceId: view.entrance.id }, query: { on } } }))
    : null;
  const versions = read?.data ?? [];
  const instead = inPlaceOfVersions(read, on, versions.length);
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill"><span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span></span>
          <span className="meta">Правилник за вътрешния ред</span>
        </div>
      </div>
      {view.kind === "ok" ? (
        <>
          <div style={BODY}>
            <div className="acct-title">Правилник за вътрешния ред</div>
            <form method="get" style={{ display: "flex", flexWrap: "wrap", alignItems: "center", gap: 10, margin: "8px 0" }}>
              <input type="hidden" name="entrance" value={view.entrance.id} />
              <label>Действаща към <input type="date" name="on" key={on} defaultValue={on} required /></label>
              <button type="submit" className="chip">Покажи</button>
              {on && <Link href={`/entrance/internal-rules?entrance=${view.entrance.id}`}>Всички редакции</Link>}
            </form>
            {on && !instead && <div className="as-hint">Редакцията, действала на {dayShown(on)}:</div>}
            {instead && "failed" in instead && (
              <div className="as-refused" role="alert">{read ? instead.failed : <>Бекендът не отговаря на <code>{API_URL}</code>.</>}</div>
            )}
            {instead && "plain" in instead && <div>{instead.plain}</div>}
            <ul>
              {versions.map((version) => <li key={version.versionId}><VersionRecord version={version} /></li>)}
            </ul>
          </div>
          <HouseRulesForm entrance={view.entrance.id} />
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
