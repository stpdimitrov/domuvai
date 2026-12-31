import { connection } from "next/server";
import { cookies } from "next/headers";
import { api } from "@/lib/api/client";
import { assemblyLines, decisionHistory, fundFacts, notShown, planSummary, postedLines, rulesInForce } from "@/lib/myBuilding";
import { ANSWER_COOKIE, decodeSaid } from "@/lib/myParticipation";
import { openPetition } from "./actions";
import Units from "./Units";

/**
 * Rule: PM-SEC-002, PM-ORG-012, PM-FUND-009, PM-BOOK-011, PM-SYS-015 — Моят вход: what the resident may read of the
 * entrance they hold a unit in — the notices posted there, the plan and open works, its assemblies, the full history of the decisions that bind them, the fund with its
 * balance and what is available apart, and the house rules in force. The entranceId in the path is never trusted:
 * the API decides every read, and a refused one is said in its words with nothing of what it would have shown.
 * Nothing about another person. Server-rendered, no client script.
 * Rule: PM-GA-003 — an owner opens a petition to convene, or finds one by its number to read and sign it (WEB-112);
 * whether they may is the API's, its refusal said here in its words.
 */
// Rule: PM-SEC-002, PM-ORG-012, PM-FUND-009, PM-BOOK-011, PM-SYS-015, PM-GA-003, PM-GA-004, PM-GA-006, PM-GA-020
export default async function MyBuilding({ params }: { params: Promise<{ entranceId: string }> }) {
  await connection();
  const { entranceId } = await params;
  const path = { params: { path: { entranceId } } };
  const [assemblies, decisions, fund, standing, rules, summary, posted] = await Promise.all([
    api.GET("/api/assembly/entrances/{entranceId}/assemblies", path).catch(() => null),
    api.GET("/api/registry/entrances/{entranceId}/binding-decisions", path).catch(() => null),
    api.GET("/api/money/entrances/{entranceId}/fund", path).catch(() => null),
    api.GET("/api/identity/entrances/{entranceId}/internal-rules/standing", path).catch(() => null),
    api.GET("/api/identity/entrances/{entranceId}/internal-rules", path).catch(() => null),
    api.GET("/api/maintenance/entrances/{entranceId}/plan-summary", path).catch(() => null),
    api.GET("/api/assembly/entrances/{entranceId}/posted-notices", path).catch(() => null),
  ]);
  const works = summary?.data ? planSummary(summary.data) : null;
  const notices = posted?.data ? postedLines(posted.data) : null;
  const inForce = !standing?.data ? { said: notShown(standing, "правилника за вътрешния ред") }
    : standing.data.missing || rules?.data ? rulesInForce(standing.data, rules?.data ?? [])
    : { said: notShown(rules, "правилника за вътрешния ред") };
  const said = decodeSaid((await cookies()).get(ANSWER_COOKIE)?.value, `/my/building/${entranceId}`);
  return (
    <>
      <p><a href="/my">← Начало</a></p>
      <h1>Моят вход</h1>
      <p><a href={`/my/building/${encodeURIComponent(entranceId)}/defects`}>Сигнали за дефекти: подайте и следете</a></p>
      <p><a href={`/my/building/${encodeURIComponent(entranceId)}/fund`}>Фонд и документи: сметки, приходи, предаване, документи, общи части</a></p>
      <p><a href={`/my/building/${encodeURIComponent(entranceId)}/finances`}>Финансови отчети: месечен отчет, книга, бюджет, годишен отчет, фонд</a></p>
      <p><a href={`/my/building/${encodeURIComponent(entranceId)}/execution`}>Изпълнение на решенията</a></p>
      <p><a href={`/my/assistant?entrance=${encodeURIComponent(entranceId)}`}>Попитайте асистента на входа</a></p>

      <section className="period">
        <h2>Обявени съобщения</h2>
        {!notices ? <p>{notShown(posted, "обявените съобщения")}</p>
          : <>
              <h3>Покани за общо събрание</h3>
              {notices.invitations.length === 0 ? <p>Няма обявена покана.</p>
                : <ul>{notices.invitations.map((i) => <li key={i.key}><span>{i.when}<small className="rules-text">{i.agenda}</small></span></li>)}</ul>}
              <h3>Обявени протоколи</h3>
              {notices.protocols.length === 0 ? <p>Няма обявен протокол.</p>
                : <ul>{notices.protocols.map((p) => <li key={p.key}><span>{p.title}{p.decisions.map((d) => <small key={d}>{d}</small>)}</span></li>)}</ul>}
            </>}
      </section>

      <section className="period">
        <h2>Общи събрания</h2>
        {!assemblies?.data ? <p>{notShown(assemblies, "събранията на входа")}</p>
          : assemblies.data.length === 0 ? <p>Няма свикани общи събрания.</p>
          : <ul>{assemblyLines(assemblies.data, entranceId).map((a) => (
              <li key={a.id}><span><a href={a.href}>{a.when}</a><small>{a.status}</small></span></li>
            ))}</ul>}
      </section>

      <section className="period">
        <h2>Петиция за свикване на общо събрание</h2>
        <p>Собствениците могат да поискат свикване на общото събрание, а когато подписалите притежават изисквания от закона дял и искането не бъде уважено — да го свикат сами (чл. 12 ЗУЕС). Прагът и дали подписите стигат показва системата.</p>
        {said && <p className="said" role="alert">{"done" in said ? said.done : said.refused}</p>}
        <form action={openPetition}>
          <input type="hidden" name="entrance" value={entranceId} />
          <label className="field">Какво да обсъди събранието<input type="text" name="subject" required maxLength={500} /></label>
          <button type="submit">Открий и подпиши петиция</button>
        </form>
        <form method="get" action={`/my/building/${encodeURIComponent(entranceId)}/petition`}>
          <label className="field">Номер на петиция, за да я прочетете и подпишете<input type="text" name="id" required autoComplete="off" /></label>
          <button type="submit">Покажи петицията</button>
        </form>
      </section>

      <section className="period">
        <h2>Решения на общото събрание</h2>
        <p>Решенията задължават и новите собственици и ползватели (чл. 11, ал. 4 ЗУЕС).</p>
        {!decisions?.data ? <p>{notShown(decisions, "решенията на общото събрание")}</p>
          : decisions.data.length === 0 ? <p>Няма вписани решения.</p>
          : <ul>{decisionHistory(decisions.data).map((d) => (
              <li key={d.id}><span>{d.text}<small>{d.day} · {d.source} · {d.adopted}</small></span><b>{d.standing.text}</b></li>
            ))}</ul>}
      </section>

      <section className="period">
        <h2>Планове и ремонти</h2>
        {!works ? <p>{notShown(summary, "плана и ремонтите")}</p>
          : <>
              <h3>План за ремонти в сила</h3>
              {!works.plan ? <p>Няма приет план за ремонти.</p>
                : <><p><small>{works.plan.title}</small></p><ul>{works.plan.items.map((i, n) => <li key={n}><span>{i}</span></li>)}</ul></>}
              <h3>Незавършени ремонти</h3>
              {works.open.length === 0 ? <p>Няма незавършени ремонти.</p>
                : <ul>{works.open.map((w, n) => <li key={n}><span>{w}</span></li>)}</ul>}
            </>}
      </section>

      <section className="period">
        <h2>Фонд „Ремонт и обновяване“</h2>
        {!fund?.data ? <p>{notShown(fund, "фонда")}</p>
          : <ul>{fundFacts(fund.data).map(([k, v]) => <li key={k}><span>{k}</span><b>{v}</b></li>)}</ul>}
      </section>

      <Units entranceId={entranceId} />

      <section className="period">
        <h2>Правилник за вътрешния ред</h2>
        {"said" in inForce ? <p>{inForce.said}</p>
          : <><p><small>{inForce.since}</small></p><p className="rules-text">{inForce.text}</p></>}
      </section>
    </>
  );
}
