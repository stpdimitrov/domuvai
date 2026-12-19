import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL, type Schemas } from "@/lib/api/client";
import { entranceAt, reach } from "@/lib/console";
import { unanswered, unansweredBy } from "@/lib/refusal";
import { awaitsAnswer, KIND, stateText } from "@/lib/declaration";
import { DecisionForm, DeclarationForm, RetentionForm } from "./DeclarationForm";
import PartyPicker from "../PartyPicker";
import NoEntrance from "@/app/(console)/NoEntrance";

export const metadata: Metadata = { title: "Декларации за книгата — Етаж" };

const BODY = { margin: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" } as const;

/**
 * A declaration filed for the book, and the retention run (WEB-47). The page reads only the entrance's units, for the
 * choice; who is past the deadline is on the entrance's own page and what was filed is read through the book (WEB-44).
 * Who may file, record or run the retention is the API's (Rule: PM-SEC-001): both forms are offered whatever the list
 * said, and a refusal is shown in its words.
 */
// Rule: PM-BOOK-003, PM-BOOK-004, PM-BOOK-005, PM-BOOK-009, PM-BOOK-010, PM-SEC-001
export default async function DeclarationsPage({ searchParams }: { searchParams: Promise<{ entrance?: string }> }) {
  const view = await entranceAt((await searchParams).entrance);
  const listed = view.kind === "ok"
    ? await reach(() => api.GET("/api/registry/entrances/{entranceId}/units", { params: { path: { entranceId: view.entrance.id } } }))
    : null;
  const filed = view.kind === "ok"
    ? await reach(() => api.GET("/api/registry/entrances/{entranceId}/book/declarations", { params: { path: { entranceId: view.entrance.id } } }))
    : null;
  const units = (listed?.data ?? []).map((u) => ({ id: u.id, designation: u.designation }))
    .sort((a, b) => a.designation.localeCompare(b.designation, "bg", { numeric: true }) || a.id.localeCompare(b.id));
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill">
            <span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span>
          </span>
          <span className="meta">Декларации за книгата</span>
        </div>
      </div>
      {view.kind === "ok" ? (
        <>
          {!listed && <div className="as-refused" role="alert" style={{ margin: "16px 24px" }}>Бекендът не отговаря на <code>{API_URL}</code>.</div>}
          {listed && !listed.data && <div className="as-refused" role="alert" style={{ margin: "16px 24px" }}>{unansweredBy(listed, "обектите на входа")}</div>}
          <Answers entrance={view.entrance.id} filed={filed} units={units} />
          <PartyPicker id="parties-declarant" entrance={view.entrance.id} margin="16px 24px 0" />
          <DeclarationForm entrance={view.entrance.id} units={units} parties="parties-declarant" />
          <RetentionForm entrance={view.entrance.id} />
          <div style={BODY} className="as-hint">
            Кой е просрочил декларацията си е на <Link href={`/entrance?entrance=${view.entrance.id}`}>страницата на входа</Link>; подаденото се чете в{" "}
            <Link href={`/entrance/book?entrance=${view.entrance.id}`}>книгата</Link> — с цел на четенето.
          </div>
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

type Filed = { data?: Schemas["DeclarationView"][]; error?: unknown; response: { status: number } } | null;

/**
 * Declarations residents filed online (WEB-113): the ones waiting for the answer, each with its approve/reject form, and
 * the ones answered, with what was decided, when and why — read-only. One entered as filed by the manager or the board
 * is in the book and not listed here. Rule: PM-BOOK-009 — the state is the API's; Rule: PM-SEC-004 — an answer is shown,
 * never edited. Rule: PM-BOOK-006 — the list is read by the manager, the board and the controller: a refusal in its words.
 */
// Rule: PM-BOOK-009, PM-SEC-004, PM-BOOK-006
function Answers({ entrance, filed, units }: { entrance: string; filed: Filed; units: { id: string; designation: string }[] }) {
  if (!filed?.data) return <div className="as-refused" role="alert" style={{ margin: "16px 24px" }}>{unansweredBy(filed, "декларациите, подадени от живущите")}</div>;
  const unit = new Map(units.map((u) => [u.id, u.designation]));
  const online = filed.data.filter((d) => d.state !== "ENTERED");
  const waiting = online.filter(awaitsAnswer);
  const answered = online.filter((d) => !awaitsAnswer(d));
  return (
    <div style={BODY}>
      <div className="acct-title">Подадени от живущите · чакат одобрение: {waiting.length}</div>
      {online.length === 0 && <div className="as-hint">Няма декларация, подадена от живущ през портала.</div>}
      {waiting.map((d) => (
        <div key={d.id} style={{ padding: "8px 0", borderBottom: "1px solid #E4E2DC" }}>
          <div>{unit.get(d.unitId) ?? d.unitId} · {KIND[d.kind] ?? d.kind} · подадена на {d.filedOn} · {stateText(d)}</div>
          <DecisionForm entrance={entrance} declaration={d.id} />
        </div>
      ))}
      {answered.map((d) => (
        <div key={d.id} style={{ padding: "8px 0", borderBottom: "1px solid #E4E2DC" }}>
          {unit.get(d.unitId) ?? d.unitId} · {KIND[d.kind] ?? d.kind} · подадена на {d.filedOn} · {stateText(d)}{d.decidedOn ? ` (решено на ${d.decidedOn})` : ""}
        </div>
      ))}
    </div>
  );
}
