import type { Metadata } from "next";
import { cookies } from "next/headers";
import { api } from "@/lib/api/client";
import { MATTER, mattersOf, readRefusal, REFUSAL_COOKIE } from "@/lib/caseFile";
import { docLabel } from "@/lib/compliance";
import { entranceAt, reach } from "@/lib/console";
import { unansweredBy } from "@/lib/refusal";
import EntranceShell, { CARD, NOTE } from "../EntranceShell";
import ValidationReport from "../ValidationReport";

export const metadata: Metadata = { title: "Преписки за съд — Етаж" };

/** The case file of one matter (WEB-146): every stored document of it, oldest first, with an index, downloaded as a zip. */
// Rule: PM-DOC-006
export default async function CaseFilesPage({ searchParams }: { searchParams: Promise<{ entrance?: string; failed?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const entranceId = view.kind === "ok" ? view.entrance.id : "";
  const stored = view.kind === "ok"
    ? await reach(() => api.GET("/api/evidence/entrances/{entranceId}/documents", { params: { path: { entranceId } } }))
    : null;
  const failed = asked.failed ? readRefusal((await cookies()).get(REFUSAL_COOKIE)?.value, entranceId) : null;
  return (
    <EntranceShell view={view} title="Преписки за съд">
      <div style={NOTE}>Преписката съдържа всички съхранени документи по един въпрос, подредени по време на записване, с опис и хеш на всеки файл (PM-DOC-006). Всяко изтегляне се записва в дневника (PM-SEC-004).</div>
      {view.kind === "ok" && !stored?.data && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(stored, "съхранените документи")}</div>}
      {stored?.data?.some((d) => d.signatureReport) && (   // Rule: PM-DOC-008 — every signed document, of any kind
        <div className="co-card as-facts" style={CARD}>
          <div className="acct-title">Документи с електронен подпис</div>
          <ul>{stored.data.filter((d) => d.signatureReport).map((d) => <li key={d.id}>{docLabel(d)}<ValidationReport entrance={entranceId} doc={d} /></li>)}</ul>
        </div>
      )}
      <form method="post" action="/entrance/case-files/export" className="as-form" style={CARD}>
        <input type="hidden" name="entrance" value={entranceId} />
        <label className="wide">Вид на преписката
          <select name="matter" defaultValue={failed?.matter ?? "ARREARS"}>
            {Object.entries(MATTER).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
          </select>
        </label>
        <label className="wide">Предмет на преписката (вид:идентификатор)
          <input type="text" name="entityRef" list="matters" defaultValue={failed?.entityRef ?? ""} />
        </label>
        <datalist id="matters">{mattersOf(stored?.data ?? []).map((ref) => <option key={ref} value={ref} />)}</datalist>
        {failed && <div className="wide as-refused" role="alert">{failed.refused}</div>}
        <div className="wide"><button type="submit" className="chip active">Изтегли преписката</button></div>
      </form>
    </EntranceShell>
  );
}
