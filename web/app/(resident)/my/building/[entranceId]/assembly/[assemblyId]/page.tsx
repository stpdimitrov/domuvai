import { connection } from "next/server";
import { api } from "@/lib/api/client";
import { assemblyFacts, notShown, protocolNotice } from "@/lib/myBuilding";

/**
 * Rule: PM-SEC-002, PM-GA-020, PM-BOOK-011, PM-SYS-015 — one assembly as the resident reads it: when, where, how, its
 * agenda, and the notice that its minutes were drawn up — the day it was posted and the last day to challenge its
 * decisions, both the API's. Nothing about another person. Server-rendered, no client script.
 */
// Rule: PM-SEC-002, PM-GA-020, PM-BOOK-011, PM-SYS-015
export default async function MyAssembly({ params }: { params: Promise<{ entranceId: string; assemblyId: string }> }) {
  await connection();
  const { entranceId, assemblyId } = await params;
  const path = { params: { path: { entranceId, assemblyId } } };
  const [assembly, posting] = await Promise.all([
    api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}", path).catch(() => null),
    api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/protocol-posting", path).catch(() => null),
  ]);
  const back = <p><a href={`/my/building/${encodeURIComponent(entranceId)}`}>← Моят вход</a></p>;
  if (!assembly?.data) return <>{back}<h1>Общо събрание</h1><p>{notShown(assembly, "събранието")}</p></>;
  const { facts, agenda } = assemblyFacts(assembly.data);
  const notice = protocolNotice(posting);
  return (
    <>
      {back}
      <h1>Общо събрание</h1>
      <section className="period">
        <ul>{facts.map(([k, v]) => <li key={k}><span>{k}</span><b>{v}</b></li>)}</ul>
      </section>
      <section className="period">
        <h2>Дневен ред</h2>
        {agenda.length === 0 ? <p>Дневният ред още е празен.</p>
          : <ol>{agenda.map((i) => <li key={i.ordinal}>{i.text}</li>)}</ol>}
      </section>
      <section className="period">
        <h2>Протокол</h2>
        {"said" in notice ? <p>{notice.said}</p>
          : <ul>{notice.facts.map(([k, v]) => <li key={k}><span>{k}</span><b>{v}</b></li>)}</ul>}
      </section>
    </>
  );
}
