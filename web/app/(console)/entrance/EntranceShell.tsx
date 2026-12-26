import Link from "next/link";
import { API_URL } from "@/lib/api/client";
import type { EntranceAt } from "@/lib/console";
import { unanswered } from "@/lib/refusal";
import NoEntrance from "@/app/(console)/NoEntrance";

export const NOTE = { padding: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" };
export const CARD = { margin: "16px 24px" };

/** The top bar of an entrance's screen, and in place of its content why there is no entrance to show. */
export default function EntranceShell({ view, title, done, children }: { view: EntranceAt; title: string; done?: string; children: React.ReactNode }) {
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill"><span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span></span>
          <span className="meta">{title}</span>
        </div>
      </div>
      {view.kind === "ok" ? (
        <>
          {done === "1" && <div role="status" style={NOTE}>Записано.</div>}
          {children}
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
