import { connection } from "next/server";
import { LOGOUT } from "@/lib/auth/gate";
import { currentSession } from "@/lib/auth/server";
import { api } from "@/lib/api/client";
import { blocks, occupiedEntrances, owes } from "@/lib/mine";
import { notShown } from "@/lib/myBuilding";
import Notices from "./Notices";

/**
 * Rule: PM-SEC-002, PM-SYS-015 — Начало: the units the api says this person holds, nothing more. An OWN block shows
 * the balance of its statement and links to it; a USR block shows no figure. An OCC block shows and links the same
 * statement, and no page of the entrance; the posted notices of an entrance only occupied are shown here (WEB-172).
 * Rule: PM-BOOK-003 — an OWN or a USR block links to its declaration for the book (WEB-110). Rule: PM-ORG-012 — every
 * other block links to its entrance's page: assemblies, binding decisions, fund and house rules (WEB-111). The api decides every read. Server-rendered,
 * no client script, so the route stays under the payload budget.
 */
// Rule: PM-SEC-002, PM-SEC-001, PM-SYS-015, PM-BOOK-003, PM-ORG-012
export default async function ResidentHome() {
  await connection();                          // per request: who is signed in is the request's, not the build's
  const session = await currentSession();
  const mine = session ? await api.GET("/api/registry/me/units", {}).catch(() => null) : null;
  const list = blocks(mine?.data ?? []);
  const balances = await Promise.all(list.map(async (b) => {
    if (!b.statementHref) return null;
    const r = await api.GET("/api/money/units/{unitId}/statement", { params: { path: { unitId: b.unitId } } }).catch(() => null);
    return r?.data?.balanceMinor != null ? owes(r.data.balanceMinor) : null;   // no balance: the api shows this reader none (PM-SEC-002)
  }));
  const posted = await Promise.all(occupiedEntrances(mine?.data ?? []).map(async (e) => ({
    ...e, answer: await api.GET("/api/assembly/entrances/{entranceId}/posted-notices", { params: { path: { entranceId: e.entranceId } } }).catch(() => null),
  })));
  return (
    <>
      <h1>Начало</h1>
      {!session ? <p>Тук не се влиза с профил.</p>
        : !mine?.data ? <p>Обектите ви не са налични. Опитайте отново по-късно.</p>
        : list.length === 0 ? <p>Нямате вписани обекти. Обърнете се към управителя.</p>
        : list.map((b, i) => (
          <section key={`${b.unitId}-${b.roleLabel}`} className="unit-block">
            <h2>{b.where}</h2>
            <p>{b.roleLabel}{b.share ? ` · вашият дял: ${b.share}` : ""}</p>
            {b.statementHref && <p className="amount">{balances[i] ?? "Сметката още не е налична"}</p>}
            {b.statementHref && <a className="primary" href={b.statementHref}>Моята сметка</a>}
            {b.declarationHref && <p><a href={b.declarationHref}>Декларация за книгата</a></p>}
            {b.buildingHref && <p><a href={b.buildingHref}>Моят вход: събрания, решения, фонд, правилник</a></p>}
          </section>
        ))}
      {posted.map((p) => (
        <section key={p.entranceId} className="period">
          <h2>Обявени съобщения · {p.label}</h2>
          {p.answer?.data ? <Notices posted={p.answer.data} /> : <p>{notShown(p.answer, "обявените съобщения")}</p>}
        </section>
      ))}
      {session && (
        <form method="post" action={LOGOUT}>
          <p>Влезли сте като {session.name ?? "потребител без име"}.</p>
          <button type="submit">Изход</button>
        </form>
      )}
    </>
  );
}
