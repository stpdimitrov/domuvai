import { connection } from "next/server";
import { cookies } from "next/headers";
import { api } from "@/lib/api/client";
import { occupantOnly, occupantRefusal } from "@/lib/occupant";
import { notShown } from "@/lib/myBuilding";
import { ANSWER_COOKIE, decodeSaid, mayConvene, petitionHref, petitionStanding } from "@/lib/myParticipation";
import { MODE, petitionIdOf } from "@/lib/petition";
import { conveneOnPetition, signPetition } from "../actions";

/**
 * Rule: PM-GA-003, PM-BOOK-011, PM-SYS-015 — one petition to convene, as the API weighed it today: how many signed, the
 * share they own against the threshold, and whether it is unlocked — the API's figures, no percentage typed here; who
 * signed is not shown. The resident signs it with one plain form; the API decides whether they may, and its answer is
 * said in its words. No list is served, so a petition is found by its number. Once the API says it is unlocked, a
 * signatory may convene the assembly here (WEB-159). Server-rendered, no client script.
 */
// Rule: PM-GA-003, PM-BOOK-011, PM-SYS-015
export default async function MyPetition({ params, searchParams }: { params: Promise<{ entranceId: string }>; searchParams: Promise<{ id?: string | string[] }> }) {
  await connection();
  const { entranceId } = await params;
  const { id: typed } = await searchParams;
  const id = petitionIdOf(typeof typed === "string" ? typed : undefined);
  const back = <p><a href={`/my/building/${encodeURIComponent(entranceId)}`}>← Моят вход</a></p>;
  if (!id) return <>{back}<h1>Петиция</h1><p>Номерът на петицията не е във вида, в който го дава системата.</p></>;
  // Rule: PM-SEC-002 — an occupant of this entrance and nothing more asks for none of what follows
  const held = await api.GET("/api/registry/me/units", {}).catch(() => null);
  if (occupantOnly(held?.data, { entranceId })) return <><p><a href="/my">← Начало</a></p><h1>Петиция</h1><p>{occupantRefusal("петицията")}</p></>;
  const read = await api.GET("/api/assembly/entrances/{entranceId}/petitions/{petitionId}", { params: { path: { entranceId, petitionId: id } } }).catch(() => null);
  if (!read?.data) return <>{back}<h1>Петиция</h1><p>{notShown(read, "петицията")}</p></>;
  const said = decodeSaid((await cookies()).get(ANSWER_COOKIE)?.value, petitionHref(entranceId, id)!);
  const { facts, unlocked, cannotWeigh } = petitionStanding(read.data);
  return (
    <>
      {back}
      <h1>Петиция за свикване на общо събрание</h1>
      {said && ("done" in said ? <p className="said" role="status">{said.done}</p> : <p className="said" role="alert">{said.refused}</p>)}
      <p className="said">{read.data.subject}</p>
      <section className="period">
        <ul>{facts.map(([k, v]) => <li key={k}><span>{k}</span><b>{v}</b></li>)}</ul>
        <p className="said">{unlocked}</p>
        {cannotWeigh.length > 0 && <p>Не може да се претегли: {cannotWeigh.join("; ")}</p>}
      </section>
      <p>Номер на петицията, за да я намерят и другите собственици: {id}</p>
      <form action={signPetition}>
        <input type="hidden" name="entrance" value={entranceId} />
        <input type="hidden" name="petition" value={id} />
        <button type="submit">Подпиши петицията</button>
      </form>
      {read.data.assemblyId && <p><a href={`/my/building/${encodeURIComponent(entranceId)}/assembly/${read.data.assemblyId}`}>Към събранието</a></p>}
      {mayConvene(read.data) && (
        <section className="period">
          <h2>Свикване по петицията</h2>
          <p>Ако искането не е уважено, подписалите могат да свикат събранието сами, след като изтече срокът на управителния съвет (управителя) от връчването. Ако е рано, системата казва до кога тече срокът.</p>
          <form action={conveneOnPetition}>
            <input type="hidden" name="entrance" value={entranceId} />
            <input type="hidden" name="petition" value={id} />
            <label className="field">Как искането не е било уважено<input type="text" name="demandUnmet" maxLength={1000} required /></label>
            <label className="field">Искането е връчено на<input type="date" name="demandServedOn" required /></label>
            <label className="field">Дата и час (София)<input type="datetime-local" name="scheduledAt" required /></label>
            <label className="field">Начин
              <select name="mode" defaultValue="IN_PERSON">{Object.entries(MODE).map(([value, label]) => <option key={value} value={value}>{label}</option>)}</select>
            </label>
            <label className="field">Място<input type="text" name="place" maxLength={300} required /></label>
            <label className="field"><input type="checkbox" name="urgent" /> Неотложно</label>
            <label className="field">Защо е неотложно<input type="text" name="urgencyReason" maxLength={1000} /></label>
            <button type="submit">Свикай събранието</button>
          </form>
        </section>
      )}
    </>
  );
}
