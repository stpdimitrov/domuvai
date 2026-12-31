import { connection } from "next/server";
import { api } from "@/lib/api/client";
import { actWords, day, dueOf, statusOf } from "@/lib/execution";
import { stepsOf } from "@/lib/expulsion";
import { notShown } from "@/lib/myBuilding";
import { expulsionsOf } from "@/lib/myExecution";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * Изпълнение на решенията: the entrance's execution tasks by due day, in the API's order, with the court's acts, and —
 * opened by `?expulsion=<decisionId>` — the recorded execution of an expulsion. Read-only. Who may read is the API's
 * (PM-SEC-001): a refusal is said in its words. No party id is shown (PM-BOOK-011). Server-rendered, no client script.
 */
// Rule: PM-GA-025, PM-GA-024, PM-DEBT-005, PM-SEC-001
export default async function MyExecution({ params, searchParams }: { params: Promise<{ entranceId: string }>; searchParams: Promise<{ expulsion?: string }> }) {
  await connection();
  const { entranceId } = await params;
  const asked = (await searchParams).expulsion;
  const decisionId = asked && UUID.test(asked) ? asked : undefined;
  const path = { params: { path: { entranceId } } };
  const [tasks, expulsion] = await Promise.all([
    api.GET("/api/assembly/entrances/{entranceId}/execution-tasks", path).catch(() => null),
    decisionId
      ? api.GET("/api/assembly/entrances/{entranceId}/decisions/{decisionId}/expulsion", { params: { path: { entranceId, decisionId } } }).catch(() => null)
      : null,
  ]);
  const here = `/my/building/${encodeURIComponent(entranceId)}/execution`;
  // a task carries no item type: it is read on its assembly's agenda, each assembly once
  const sittings = await Promise.all([...new Set((tasks?.data ?? []).flatMap((t) => t.assemblyId ?? []))].map((assemblyId) =>
    api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}", { params: { path: { entranceId, assemblyId } } }).catch(() => null)));
  const unread = sittings.find((s) => !s?.data);
  const expulsions = expulsionsOf(tasks?.data ?? [], sittings.flatMap((s) => s?.data ?? []));
  return (
    <>
      <p><a href={`/my/building/${encodeURIComponent(entranceId)}`}>← Моят вход</a></p>
      <h1>Изпълнение на решенията</h1>

      {asked && (
        <section className="period">
          <h2>Изпълнение на решение за изключване</h2>
          {!decisionId ? <p>Това не е идентификатор на решение.</p>
            : !expulsion?.data ? <p role="alert">{notShown(expulsion, "изпълнението на решението за изключване")}</p>
            : <ul>{stepsOf(expulsion.data).steps.map((s) => <li key={s.key}><span>{s.title}<small className="rules-text">{s.line}</small></span></li>)}</ul>}
        </section>
      )}

      <section className="period">
        <h2>Задачи по приетите решения</h2>
        {unread !== undefined && <p>{notShown(unread, "дневния ред на събранието")}</p>}
        {!tasks?.data ? <p role="alert">{notShown(tasks, "задачите за изпълнение")}</p>
          : tasks.data.length === 0 ? <p>Входът няма задачи за изпълнение.</p>
          : <ul>{tasks.data.map((t) => {
              const due = dueOf(t);
              return (
                <li key={t.id}>
                  <span>
                    {t.subject}
                    <small>{due.label} {due.dueOn} · {statusOf(t.status).text}</small>
                    {due.resumed && <small>добавени дни след спиране: {due.resumed.stayedDays} · срок при обявяването: {due.resumed.postedDueOn}</small>}
                    {t.statedTerm && <small>срок по решението: {day(t.statedTerm)}</small>}
                    <small className="rules-text">{due.basis} · каталог {due.lawVersion}</small>
                    {t.courtActs.map((a) => <small key={a.id}>{actWords(a)}</small>)}
                    {expulsions.has(t.decisionId) && <small><a href={`${here}?expulsion=${encodeURIComponent(t.decisionId)}`}>Изпълнение на изключването</a></small>}
                  </span>
                </li>
              );
            })}</ul>}
      </section>
    </>
  );
}
