import { connection } from "next/server";
import { api } from "@/lib/api/client";
import { occupantOnly, occupantRefusal } from "@/lib/occupant";
import { entryLine } from "@/lib/commonIncome";
import { NOT_QUALIFIED } from "@/lib/handoverSigning";
import { notShown } from "@/lib/myBuilding";
import { accountLines, documentLines, paperActLine, partHistoryLines, partLines, signingFacts, statementFacts, statementLines } from "@/lib/myFund";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * Фонд и документи: the fund's accounts, the common parts' income, the handover statements (one opened by
 * `?statement=<id>`), the documents the reader may see and the common parts with their history. Read-only. The API
 * decides every read, and a refused or missing one is said in its words. Nothing about another person is shown: no
 * party id (PM-BOOK-011). Server-rendered, no client script.
 */
// Rule: PM-FUND-004, PM-FUND-010, PM-FEE-020, PM-DOC-001, PM-ORG-008, PM-SEC-002
export default async function MyFund({ params, searchParams }: { params: Promise<{ entranceId: string }>; searchParams: Promise<{ statement?: string }> }) {
  await connection();
  const { entranceId } = await params;
  // Rule: PM-SEC-002 — an occupant of this entrance and nothing more asks for none of what follows
  const held = await api.GET("/api/registry/me/units", {}).catch(() => null);
  if (occupantOnly(held?.data, { entranceId })) return <><p><a href="/my">← Начало</a></p><h1>Фонд и документи</h1><p>{occupantRefusal("фонда и документите")}</p></>;
  const asked = (await searchParams).statement;
  const statementId = asked && UUID.test(asked) ? asked : undefined;
  const path = { params: { path: { entranceId } } };
  const one = statementId ? { params: { path: { entranceId, statementId } } } : null;
  const [accounts, income, statements, documents, parts, history, opened, signing, paper] = await Promise.all([
    api.GET("/api/money/entrances/{entranceId}/fund-accounts", path).catch(() => null),
    api.GET("/api/money/entrances/{entranceId}/common-income", path).catch(() => null),
    api.GET("/api/money/entrances/{entranceId}/fund/handover-statements", path).catch(() => null),
    api.GET("/api/evidence/entrances/{entranceId}/documents", path).catch(() => null),
    api.GET("/api/registry/entrances/{entranceId}/common-parts", path).catch(() => null),
    api.GET("/api/registry/entrances/{entranceId}/common-parts/history", path).catch(() => null),
    one && api.GET("/api/money/entrances/{entranceId}/fund/handover-statements/{statementId}", one).catch(() => null),
    one && api.GET("/api/money/entrances/{entranceId}/fund/handover-statements/{statementId}/signatures", one).catch(() => null),
    one && api.GET("/api/money/entrances/{entranceId}/fund/handover-statements/{statementId}/paper-act", one).catch(() => null),
  ]);
  const here = `/my/building/${encodeURIComponent(entranceId)}/fund`;
  const signed = signing?.data ? signingFacts(signing.data) : null;
  return (
    <>
      <p><a href={`/my/building/${encodeURIComponent(entranceId)}`}>← Моят вход</a></p>
      <h1>Фонд и документи</h1>

      <section className="period">
        <h2>Банкови сметки</h2>
        {!accounts?.data ? <p>{notShown(accounts, "сметките на входа")}</p>
          : accounts.data.length === 0 ? <p>Няма регистрирана сметка.</p>
          : <ul>{accountLines(accounts.data).map((a) => <li key={a.key}><span>{a.what}<small>{a.iban}</small><small>{a.holder}</small></span></li>)}</ul>}
      </section>

      <section className="period">
        <h2>Приходи от общи части</h2>
        {!income?.data ? <p>{notShown(income, "приходите от общите части")}</p>
          : income.data.entries.length === 0 ? <p>Няма записан приход или разход.</p>
          : <ul>{income.data.entries.map((e) => <li key={e.id}><span>{entryLine(e)}</span></li>)}</ul>}
      </section>

      <section className="period">
        <h2>Предаване на фонда</h2>
        {!statements?.data ? <p>{notShown(statements, "отчетите при предаване")}</p>
          : statements.data.length === 0 ? <p>Няма издадени отчети при предаване.</p>
          : <ul>{statementLines(statements.data, here).map((s) => <li key={s.id}><span><a href={s.href}>{s.text}</a></span></li>)}</ul>}
        {asked && !statementId && <p>Това не е идентификатор на отчет.</p>}
        {statementId && (
          <>
            <h3>Отчет</h3>
            {!opened?.data ? <p>{notShown(opened, "отчета")}</p>
              : <ul>{statementFacts(opened.data).map(([k, v]) => <li key={k}><span>{k}<small className="rules-text">{v}</small></span></li>)}</ul>}
            <h3>Подписи на страните</h3>
            {!signed ? <p>{notShown(signing, "подписите на отчета")}</p>
              : <><p>{signed.summary}</p><ul>{signed.sides.map((s) => <li key={s.side}><span>{s.line}</span></li>)}</ul></>}
            <p>{NOT_QUALIFIED}</p>
            <h3>Хартиен акт за предаване</h3>
            <p className="rules-text">{paper?.data ? paperActLine(paper.data) : notShown(paper, "хартиения акт")}</p>
          </>
        )}
      </section>

      <section className="period">
        <h2>Документи</h2>
        {!documents?.data ? <p>{notShown(documents, "документите на входа")}</p>
          : documents.data.length === 0 ? <p>Няма документи, които да виждате.</p>
          : <ul>{documentLines(documents.data).map((d) => <li key={d.key}><span>{d.title}<small>{d.detail}</small><small className="rules-text">хеш {d.hash}</small></span></li>)}</ul>}
      </section>

      <section className="period">
        <h2>Общи части</h2>
        {!parts?.data ? <p>{notShown(parts, "общите части на входа")}</p>
          : parts.data.length === 0 ? <p>Регистърът на общите части е празен.</p>
          : <ul>{partLines(parts.data).map((p) => <li key={p.key}><span>{p.name}<small>{p.detail}</small></span></li>)}</ul>}
        <h3>История на регистъра</h3>
        {!history?.data ? <p>{notShown(history, "историята на регистъра")}</p>
          : history.data.length === 0 ? <p>Няма записи.</p>
          : <ul>{partHistoryLines(history.data).map((h) => <li key={h.key}><span>{h.text}</span></li>)}</ul>}
      </section>
    </>
  );
}
