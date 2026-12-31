import { connection } from "next/server";
import { api } from "@/lib/api/client";
import { occupantOnly, occupantRefusal } from "@/lib/occupant";
import { stepsOf } from "@/lib/expulsion";
import { notShown } from "@/lib/myBuilding";
import { askedExpulsion, expulsionsOf, rowsOf } from "@/lib/myExecution";

/**
 * Изпълнение на решенията: the entrance's execution tasks by due day, in the API's order, with the court's acts, and —
 * opened by `?expulsion=<decisionId>` for a listed expulsion only — its recorded execution. Read-only. Who may read is the API's
 * (PM-SEC-001): a refusal is said in its words. No party id is shown (PM-BOOK-011). Server-rendered, no client script.
 */
// Rule: PM-GA-025, PM-GA-024, PM-DEBT-005, PM-SEC-001
export default async function MyExecution({ params, searchParams }: { params: Promise<{ entranceId: string }>; searchParams: Promise<{ expulsion?: string }> }) {
  await connection();
  const { entranceId } = await params;
  // Rule: PM-SEC-002 — an occupant of this entrance and nothing more asks for none of what follows
  const held = await api.GET("/api/registry/me/units", {}).catch(() => null);
  if (occupantOnly(held?.data, { entranceId })) return <><p><a href="/my">← Начало</a></p><h1>Изпълнение на решенията</h1><p>{occupantRefusal("изпълнението на решенията")}</p></>;
  const asked = (await searchParams).expulsion;
  const path = { params: { path: { entranceId } } };
  const tasks = await api.GET("/api/assembly/entrances/{entranceId}/execution-tasks", path).catch(() => null);
  // a task carries no item type: it is read on its assembly's agenda, each assembly once
  const sittings = await Promise.all([...new Set((tasks?.data ?? []).flatMap((t) => t.assemblyId ?? []))].map((assemblyId) =>
    api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}", { params: { path: { entranceId, assemblyId } } }).catch(() => null)));
  const unread = sittings.find((s) => !s?.data);
  const expulsions = expulsionsOf(tasks?.data ?? [], sittings.flatMap((s) => s?.data ?? []));
  const decisionId = askedExpulsion(asked, expulsions);
  const expulsion = decisionId
    ? await api.GET("/api/assembly/entrances/{entranceId}/decisions/{decisionId}/expulsion", { params: { path: { entranceId, decisionId } } }).catch(() => null)
    : null;
  const here = `/my/building/${encodeURIComponent(entranceId)}/execution`;
  return (
    <>
      <p><a href={`/my/building/${encodeURIComponent(entranceId)}`}>← Моят вход</a></p>
      <h1>Изпълнение на решенията</h1>

      {asked && (
        <section className="period">
          <h2>Изпълнение на решение за изключване</h2>
          {!decisionId ? <p>Такова изпълнение на изключване не е сред изброените тук.</p>
            : !expulsion?.data ? <p role="alert">{notShown(expulsion, "изпълнението на решението за изключване")}</p>
            : <ul>{stepsOf(expulsion.data).steps.map((s) => <li key={s.key}><span>{s.title}<small className="rules-text">{s.line}</small></span></li>)}</ul>}
        </section>
      )}

      <section className="period">
        <h2>Задачи по приетите решения</h2>
        {unread !== undefined && <p>{notShown(unread, "дневния ред на събранието")}</p>}
        {!tasks?.data ? <p role="alert">{notShown(tasks, "задачите за изпълнение")}</p>
          : tasks.data.length === 0 ? <p>Входът няма задачи за изпълнение.</p>
          : <ul>{rowsOf(tasks.data, expulsions, here).map((r) => (
              <li key={r.key}>
                <span>
                  {r.subject}
                  {r.lines.map((line) => <small key={line}>{line}</small>)}
                  <small className="rules-text">{r.basis}</small>
                  {r.acts.map((a) => <small key={a.key}>{a.text}</small>)}
                  {r.expulsionHref && <small><a href={r.expulsionHref}>Изпълнение на изключването</a></small>}
                </span>
              </li>
            ))}</ul>}
      </section>
    </>
  );
}
