import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL } from "@/lib/api/client";
import { entranceAt, reach } from "@/lib/console";
import { exportFailed, newestFirst, partsIn } from "@/lib/handoverPack";
import { unanswered, unansweredBy } from "@/lib/refusal";
import { sofiaTime } from "@/lib/sofia";
import NoEntrance from "@/app/(console)/NoEntrance";

export const metadata: Metadata = { title: "Предавателен пакет — Етаж" };

const NOTE = { padding: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" };
const CARD = { margin: "16px 24px" };
const day = (iso: string) => iso.split("-").reverse().join(".");

/**
 * The entrance's handover pack (WEB-115): one action that downloads it, and the trail of what was handed over — who
 * exported each pack, when, of which day, with its hashes. The page holds none of the pack's content; a refusal is shown
 * in the API's words, never as "nothing was exported". The person is the id the API gives: no read names it.
 */
// Rule: PM-PMC-010
export default async function HandoverPackPage({ searchParams }: { searchParams: Promise<{ entrance?: string; failed?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const read = view.kind === "ok"
    ? await reach(() => api.GET("/api/evidence/entrances/{entranceId}/handover-packs", { params: { path: { entranceId: view.entrance.id } } }))
    : null;
  const failed = exportFailed(asked.failed);
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill">
            <span className="name">{view.kind === "ok" ? view.entrance.label : "—"}</span>
          </span>
          <span className="meta">Предавателен пакет</span>
        </div>
      </div>
      {view.kind === "ok" ? (
        <>
          <div style={NOTE}>Пакетът за предаване на входа съдържа книгата, протоколите, счетоводните дневници, наличността на фонда, договорите и историята на изпълнението на задълженията по закон. Изтегля се като един архив (zip) с опис и хеш на всеки файл (PM-PMC-010). Всяко изтегляне се записва.</div>
          {failed && <div className="as-refused" role="alert" style={CARD}>{failed}</div>}
          <form method="post" action="/entrance/handover-pack/export" className="as-form" style={CARD}>
            <input type="hidden" name="entrance" value={view.entrance.id} />
            <div className="wide"><button type="submit" className="chip">Изтегли предавателния пакет</button></div>
          </form>
          {!read?.data && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(read, "списъка на изготвените пакети")}</div>}
          {read?.data?.length === 0 && <div style={NOTE}>Още не е изготвен предавателен пакет за този вход.</div>}
          {newestFirst(read?.data ?? []).map((p) => (
            <section key={p.id} className="co-card as-facts" style={CARD}>
              <div className="acct-title">Пакет към {day(p.onDate)}</div>
              <div><span className="k">Изготвен на</span><span className="num">{sofiaTime(p.exportedAt)}</span></div>
              <div><span className="k">От</span>{p.exportedBy ? <span className="mono" title={p.exportedBy}>{p.exportedBy.slice(0, 8)}</span> : "вход без вписано лице"}</div>
              <div><span className="k">Хеш на архива</span><code>{p.contentHash}</code></div>
              <div><span className="k">Хеш на описа</span><code>{p.basisHash}</code></div>
              <div><span className="k">Основание</span>закон {p.lawVersion} · изчисление {p.engineVersion}</div>
              <details>
                <summary>Опис: {p.manifest.length} файла</summary>
                {partsIn(p.manifest).map((g) => (
                  <div key={g.part}>
                    <div>{g.label}</div>
                    <ul>{g.files.map((f) => <li key={f.path}><span className="mono">{f.path}</span> · <code>{f.sha256}</code></li>)}</ul>
                  </div>
                ))}
              </details>
            </section>
          ))}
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
