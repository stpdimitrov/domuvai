import type { Metadata } from "next";
import Link from "next/link";
import NoEntrance from "@/app/(console)/NoEntrance";
import { api, API_URL, type Schemas } from "@/lib/api/client";
import { ANNOUNCED, protocolTitle } from "@/lib/assemblyNotices";
import { entranceAt, reach } from "@/lib/console";
import { refused, unanswered, type Refused } from "@/lib/refusal";
import { sofiaTime } from "@/lib/sofia";

export const metadata: Metadata = { title: "Обявени съобщения — Етаж" };

const DIM = { color: "#6B6F6C" };
const HEADING = { font: "500 10px/1 'IBM Plex Sans'", letterSpacing: ".14em", textTransform: "uppercase" as const, color: "#6B6F6C" };
const date = (iso: string) => iso.split("-").reverse().join(".");

/** What the law has posted at the entrance, read by everyone holding a role in it: the API's records, its dates, nothing computed. */
// Rule: PM-GA-004, PM-GA-006, PM-GA-020, PM-SEC-001, PM-SEC-002
export default async function PostedNoticesPage({ searchParams }: { searchParams: Promise<{ entrance?: string | string[] }> }) {
  const query = await searchParams;
  const at = await entranceAt(typeof query.entrance === "string" ? query.entrance : undefined);
  const answer = at.kind === "ok"
    ? await reach(() => api.GET("/api/assembly/entrances/{entranceId}/posted-notices", { params: { path: { entranceId: at.entrance.id } } }))
    : null;
  const notices: Schemas["PostedNoticesView"] | undefined = answer?.data;
  const failed: Refused | null = answer && !notices ? refused(answer) : null;
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill"><span className="name">{at.kind === "ok" ? at.entrance.label : "—"}</span></span>
          <span className="meta">Обявени съобщения</span>
        </div>
      </div>
      <div style={{ padding: "0 24px 24px" }}>
        {at.kind === "down" && <div className="as-note">Бекендът не отговаря на <code>{API_URL}</code>.</div>}
        {at.kind === "unlisted" && <div className="as-note">{unanswered(at, "списъка на входовете")}</div>}
        {at.kind === "none" && <NoEntrance />}
        {at.kind === "unknown" && <div className="as-note">Входът <code>{at.id}</code> не е регистриран.</div>}
        {at.kind === "ok" && !notices && <div className="as-refused" role="alert">{unanswered(failed, "обявените съобщения")}</div>}
        {notices && (
          <>
            <div style={{ margin: "20px 0 0", ...HEADING }}>Покани за общо събрание</div>
            {notices.invitations.length === 0 && <div className="as-note" style={DIM}>Няма обявена покана.</div>}
            {notices.invitations.map((i) => (
              <div key={i.assemblyId} className="co-card as-facts" style={{ marginTop: 12 }}>
                <div><span className="k">Обявена на</span>{sofiaTime(i.postedAt)}</div>
                <div><span className="k">Събранието е на</span>{sofiaTime(i.scheduledAt)}</div>
                <div><span className="k">Къде</span>{i.place}</div>
                <div style={{ whiteSpace: "pre-wrap" }}><span className="k">Дневен ред</span>{i.agenda}</div>
              </div>
            ))}
            <div style={{ margin: "24px 0 0", ...HEADING }}>Обявени протоколи</div>
            {notices.protocols.length === 0 && <div className="as-note" style={DIM}>Няма обявен протокол.</div>}
            {notices.protocols.map((p) => (
              <div key={p.assemblyId ?? p.paperDecisionId} className="co-card as-facts" style={{ marginTop: 12 }}>
                <div><b>{protocolTitle(p)}</b></div>
                <div><span className="k">Обявен на</span>{date(p.postedOn)}{p.place && ` · ${p.place}`}</div>
                {p.decisions.map((d) => (
                  <div key={d.ordinal}>
                    <span className="k">Точка {d.ordinal}</span>{d.text} — <b>{ANNOUNCED[d.status]}</b> ({date(d.takenOn)})
                    {d.statedTerm && ` · посочен срок: ${date(d.statedTerm)}`}
                    {d.mergedAfterPosting && " · резултатът е определен след обявяването"}
                  </div>
                ))}
              </div>
            ))}
          </>
        )}
      </div>
    </>
  );
}
