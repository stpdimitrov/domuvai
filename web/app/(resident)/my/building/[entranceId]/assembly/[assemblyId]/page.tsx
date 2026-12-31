import { randomUUID } from "node:crypto";
import { connection } from "next/server";
import { cookies } from "next/headers";
import { api } from "@/lib/api/client";
import { occupantOnly, occupantRefusal } from "@/lib/occupant";
import { assemblyFacts, attendanceLines, notShown, protocolNotice, proxyLines, quorumFacts } from "@/lib/myBuilding";
import { ABSENTEE_HOW, absenteeItems, absenteeStanding, AGENT_KIND, ANSWER_COOKIE, decodeSaid, FORM, PROXY_WHY, SCOPE } from "@/lib/myParticipation";
import { appointMyProxy } from "../../actions";

/**
 * Rule: PM-SEC-002, PM-GA-020, PM-BOOK-011, PM-SYS-015 — one assembly as the resident reads it: when, where, how, its
 * agenda, and the notice that its minutes were drawn up — the day it was posted and the last day to challenge its
 * decisions, both the API's. Nothing about another person. Server-rendered, no client script.
 * Rule: PM-GA-012 — the quorum, the register and the proxies as the API keeps them, no person named (WEB-158).
 * Rule: PM-GA-009 — the resident appoints their own proxy for it with one plain form (WEB-112), the API's answer said
 * in its words. Rule: PM-GA-017, PM-GA-018 — each item the API tagged for absentee ballots, with the window's last day
 * as the API's decision names it, and how such a ballot is cast: a signed declaration, never a click here.
 */
// Rule: PM-SEC-002, PM-GA-020, PM-BOOK-011, PM-SYS-015, PM-GA-009, PM-GA-012, PM-GA-017, PM-GA-018
export default async function MyAssembly({ params }: { params: Promise<{ entranceId: string; assemblyId: string }> }) {
  await connection();
  const { entranceId, assemblyId } = await params;
  // Rule: PM-SEC-002 — an occupant of this entrance and nothing more asks for none of what follows
  const held = await api.GET("/api/registry/me/units", {}).catch(() => null);
  if (occupantOnly(held?.data, { entranceId })) return <><p><a href="/my">← Начало</a></p><h1>Общо събрание</h1><p>{occupantRefusal("събранието")}</p></>;
  const path = { params: { path: { entranceId, assemblyId } } };
  const [assembly, posting, quorum, attendance, proxies] = await Promise.all([
    api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}", path).catch(() => null),
    api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/protocol-posting", path).catch(() => null),
    api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/quorum", path).catch(() => null),
    api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/attendance", path).catch(() => null),
    api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/proxies", path).catch(() => null),
  ]);
  const back = <p><a href={`/my/building/${encodeURIComponent(entranceId)}`}>← Моят вход</a></p>;
  if (!assembly?.data) return <>{back}<h1>Общо събрание</h1><p>{notShown(assembly, "събранието")}</p></>;
  const { facts, agenda } = assemblyFacts(assembly.data);
  const notice = protocolNotice(posting);
  const meter = quorum?.data ? quorumFacts(quorum.data) : null;
  const tagged = absenteeItems(assembly.data);
  const windows = await Promise.all(tagged.map((i) =>
    api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/decision", { params: { path: { entranceId, assemblyId, itemId: i.id } } }).catch(() => null)));
  const said = decodeSaid((await cookies()).get(ANSWER_COOKIE)?.value, `/my/building/${entranceId}/assembly/${assemblyId}`);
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
        <h2>Кворум</h2>
        {!meter ? <p>{notShown(quorum, "кворума")}</p>
          : <><ul>{meter.facts.map(([k, v]) => <li key={k}><span>{k}</span><b>{v}</b></li>)}</ul>
              {meter.cannotWeigh.map((why) => <p key={why} className="said">Не може да се претегли: {why}</p>)}
              {meter.recorded.length > 0 && <ul>{meter.recorded.map((s) => <li key={s.key}><span>{s.text}<small>{s.note}</small></span></li>)}</ul>}</>}
        <h3>Присъстващи</h3>
        {!attendance?.data ? <p>{notShown(attendance, "присъствения списък")}</p>
          : attendance.data.length === 0 ? <p>Още никой не е вписан.</p>
          : <ul>{attendanceLines(attendance.data).map((l) => <li key={l.key}><span>{l.text}<small>{l.note}</small></span></li>)}</ul>}
        <h3>Вписани пълномощни</h3>
        {!proxies?.data ? <p>{notShown(proxies, "пълномощните")}</p>
          : proxies.data.length === 0 ? <p>Няма вписани пълномощни.</p>
          : <ul>{proxyLines(proxies.data).map((l) => <li key={l.key}><span>{l.text}<small>{l.note}</small></span></li>)}</ul>}
      </section>
      {tagged.length > 0 && (
        <section className="period">
          <h2>Неприсъствено гласуване</h2>
          <ul>{tagged.map((i, n) => <li key={i.id}><span>{i.ordinal}. {i.text}<small>{absenteeStanding(windows[n])}</small></span></li>)}</ul>
          <p>{ABSENTEE_HOW}</p>
        </section>
      )}
      <section className="period">
        <h2>Пълномощно</h2>
        <p>{PROXY_WHY}</p>
        {said && ("done" in said ? <p className="said" role="status">{said.done}</p> : <p className="said" role="alert">{said.refused}</p>)}
        <form action={appointMyProxy}>
          <input type="hidden" name="entrance" value={entranceId} />
          <input type="hidden" name="assembly" value={assemblyId} />
          <input type="hidden" name="key" value={randomUUID()} />
          <fieldset><legend>Кого упълномощавате</legend>
            {Object.entries(AGENT_KIND).map(([v, l]) => <label key={v}><input type="radio" name="agentKind" value={v} required />{l}</label>)}
          </fieldset>
          <label className="field">Идентификатор на пълномощника в системата<input type="text" name="agent" required maxLength={36} autoComplete="off" /></label>
          <fieldset><legend>Форма на пълномощното</legend>
            {Object.entries(FORM).map(([v, l]) => <label key={v}><input type="radio" name="form" value={v} required />{l}</label>)}
          </fieldset>
          <label className="field">Адвокатска регистрация (само за адвокатско пълномощно)<input type="text" name="bar" maxLength={100} /></label>
          <fieldset><legend>За какво</legend>
            {Object.entries(SCOPE).map(([v, l]) => <label key={v}><input type="radio" name="scope" value={v} required />{l}</label>)}
          </fieldset>
          <label className="field">Точки от дневния ред (само за „точки“), например 1, 3<input type="text" name="items" maxLength={100} /></label>
          <button type="submit">Впиши пълномощното</button>
        </form>
      </section>
      <section className="period">
        <h2>Протокол</h2>
        {"said" in notice ? <p>{notice.said}</p>
          : <ul>{notice.facts.map(([k, v]) => <li key={k}><span>{k}</span><b>{v}</b></li>)}</ul>}
      </section>
    </>
  );
}
