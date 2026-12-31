import { api } from "@/lib/api/client";
import { archiveLines, deliveryLines } from "@/lib/myResults";

type Lines = ReturnType<typeof deliveryLines>;

function Delivered({ what }: { what: Lines }) {
  if ("said" in what) return <p>{what.said}</p>;
  if (what.lines.length === 0) return <p>Няма записано връчване.</p>;
  return <ul>{what.lines.map((l) => <li key={l.key}><span>{l.text}{l.sends.map((s, n) => <small key={n}>{s}</small>)}</span></li>)}</ul>;
}

/**
 * Rule: PM-ORG-012, PM-GA-022, PM-SEC-002 — what stays of an assembly and of the decisions taken on paper: where the
 * protocol's original is kept, and how the notices were delivered. No person named. The API decides every read.
 */
// Rule: PM-ORG-012, PM-GA-022, PM-SEC-002
export default async function History({ entranceId, assemblyId, papers }: { entranceId: string; assemblyId: string; papers: { id: string; title: string }[] }) {
  const path = { params: { path: { entranceId, assemblyId } } };
  const [archive, delivered, onPaper] = await Promise.all([
    api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/protocol-archive", path).catch(() => null),
    api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/notice-deliveries", path).catch(() => null),
    Promise.all(papers.map((p) =>
      api.GET("/api/assembly/entrances/{entranceId}/paper-decisions/{paperDecisionId}/notice-deliveries", { params: { path: { entranceId, paperDecisionId: p.id } } }).catch(() => null))),
  ]);
  const kept = archiveLines(archive);
  return (
    <section className="period">
      <h2>Архив и връчване</h2>
      <h3>Къде се пази оригиналът на протокола</h3>
      {"said" in kept ? <p>{kept.said}</p> : <ul>{kept.lines.map((l) => <li key={l.key}><span>{l.text}</span></li>)}</ul>}
      <h3>Връчване на съобщенията за събранието</h3>
      <Delivered what={deliveryLines(delivered)} />
      {papers.map((p, n) => (
        <div key={p.id}>
          <h3>{p.title}</h3>
          <Delivered what={deliveryLines(onPaper[n])} />
        </div>
      ))}
    </section>
  );
}
