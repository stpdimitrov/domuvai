import { connection } from "next/server";
import { cookies } from "next/headers";
import { api } from "@/lib/api/client";
import { notShown } from "@/lib/myBuilding";
import { ANSWER_COOKIE, decodeSaid, petitionHref, petitionStanding } from "@/lib/myParticipation";
import { petitionIdOf } from "@/lib/petition";
import { signPetition } from "../actions";

/**
 * Rule: PM-GA-003, PM-BOOK-011, PM-SYS-015 — one petition to convene, as the API weighed it today: how many signed, the
 * share they own against the threshold, and whether it is unlocked — the API's figures, no percentage typed here; who
 * signed is not shown. The resident signs it with one plain form; the API decides whether they may, and its answer is
 * said in its words. No list is served, so a petition is found by its number. Server-rendered, no client script.
 */
// Rule: PM-GA-003, PM-BOOK-011, PM-SYS-015
export default async function MyPetition({ params, searchParams }: { params: Promise<{ entranceId: string }>; searchParams: Promise<{ id?: string | string[] }> }) {
  await connection();
  const { entranceId } = await params;
  const { id: typed } = await searchParams;
  const id = petitionIdOf(typeof typed === "string" ? typed : undefined);
  const back = <p><a href={`/my/building/${encodeURIComponent(entranceId)}`}>← Моят вход</a></p>;
  if (!id) return <>{back}<h1>Петиция</h1><p>Номерът на петицията не е във вида, в който го дава системата.</p></>;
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
    </>
  );
}
