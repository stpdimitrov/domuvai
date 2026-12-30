import type { Metadata } from "next";
import { randomUUID } from "node:crypto";
import Link from "next/link";
import { api } from "@/lib/api/client";
import { entrances, reach } from "@/lib/console";
import { unansweredBy } from "@/lib/refusal";
import { announcementLine, claimRows, debtorGroups, debtorLine, groupHeading, groupRows, periodLine, tallyLines, totalRows } from "@/lib/enforcement";
import DebtorOnlyForm from "./DebtorOnlyForm";

export const metadata: Metadata = { title: "Пакет по чл. 410 ГПК — Етаж" };

const date = (iso: string) => iso.split("-").reverse().join(".");
// Printed, the packet alone: the console around it is left off the page.
const PRINT = "@media print { body * { visibility: hidden } .packet, .packet * { visibility: visible } .packet { position: absolute; inset: 0 auto auto 0; margin: 0 !important; border: 0 !important } .no-print { display: none } }";
const H2 = { font: "600 14px/1.3 'IBM Plex Sans'", margin: "20px 0 6px" };

function Rows({ rows }: { rows: [string, string][] }) {
  return (
    <table style={{ borderCollapse: "collapse" }}>
      <tbody>
        {rows.map(([what, amount], i) => (
          <tr key={i}>
            <td style={{ padding: "3px 24px 3px 0" }}>{what}</td>
            <td style={{ padding: "3px 0", textAlign: "right", fontVariantNumeric: "tabular-nums", fontWeight: 500 }}>{amount}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

/**
 * One чл. 410 ал. 1 т. 1 ГПК application packet, printable (WEB-91). Rule: PM-DEBT-003 — the decision the debtor did not
 * comply with, and its tally. Rule: PM-DEBT-004 — the act of its announcement, the debtors and the itemised claim. All of
 * it the API's as issued, read back by its id (the read is the API's to log); never the unit's arrears of today. What
 * pins its basis is printed with it. A refusal is shown in the API's words. Rule: PM-DEBT-012 — where the claim is
 * against more than one debtor, each is a section of its own, and a packet for one of them alone may be issued (WEB-163).
 */
// Rule: PM-DEBT-003, PM-DEBT-004, PM-DEBT-012
export default async function PacketPage({ searchParams }: { searchParams: Promise<{ entrance?: string | string[]; unit?: string | string[]; id?: string | string[] }> }) {
  const { entrance, unit, id } = await searchParams;
  if (typeof entrance !== "string" || typeof unit !== "string" || typeof id !== "string") {
    return <div style={{ padding: "16px 24px" }}>Пакетът не е посочен. <Link href="/debts">Към задълженията</Link></div>;
  }
  const [answer, units, listed] = await Promise.all([
    reach(() => api.GET("/api/money/entrances/{entranceId}/units/{unitId}/enforcement-packets/{packetId}", { params: { path: { entranceId: entrance, unitId: unit, packetId: id } } })),
    reach(() => api.GET("/api/registry/entrances/{entranceId}/units", { params: { path: { entranceId: entrance } } })),
    entrances(),
  ]);
  if (!answer?.data) {
    return <div style={{ padding: "16px 24px" }} role="alert">{unansweredBy(answer, "пакета по чл. 410 ГПК")} <Link href="/debts">Към задълженията</Link></div>;
  }
  const p = answer.data;
  const c = p.contents;
  const groups = debtorGroups(c);
  const designation = units?.data?.find((u) => u.id === c.unitId)?.designation ?? `обект ${c.unitId}`;
  const label = listed.kind === "ok" ? listed.entrances.find((e) => e.id === c.entranceId)?.label : undefined;

  return (
    <>
      <style>{PRINT}</style>
      <div className="topbar no-print">
        <span className="title">Пакет по чл. 410 ГПК</span>
        <Link href={`/debts?entrance=${entrance}&pkt=${unit}#pkt`} className="chip">← пакетите на обекта</Link>
      </div>
      <article className="packet" data-packet={p.packetId}
        style={{ margin: "16px 24px", background: "#FFFFFF", border: "1px solid #DEDDD9", padding: "28px 32px", maxWidth: 760, font: "400 13px/1.6 'IBM Plex Sans'" }}>
        <h1 style={{ font: "600 17px/1.3 'IBM Plex Sans'", margin: "0 0 4px" }}>Приложения към заявление за издаване на заповед за изпълнение</h1>
        <div style={{ color: "#5C605E" }}>по чл. 410 ал. 1 т. 1 ГПК във връзка с чл. 38 ал. 2 ЗУЕС · №&nbsp;{p.packetId} · към {date(c.issuedOn)}</div>
        <p>Заявител: етажната собственост {label ? `„${label}“` : c.entranceId}. Обект: <strong>{designation}</strong>.</p>

        <h2 style={H2}>1. Решение на общото събрание</h2>
        <p style={{ margin: 0 }}>{c.decision.decisionId} от {date(c.decision.takenOn)}{c.decision.protocolRef && <>, протокол {c.decision.protocolRef}</>}: {c.decision.text}</p>
        {tallyLines(c.tally).map((l) => <div key={l}>{l}</div>)}

        <h2 style={H2}>2. Обявяване на решението</h2>
        <p style={{ margin: 0 }}>{announcementLine(c.announcement)}</p>

        <h2 style={H2}>3. Длъжници</h2>
        {c.debtorPartyId && (
          <p style={{ margin: "0 0 4px" }}>
            Пакетът е само за един длъжник, не за целия дълг на обекта.
            {groups.length === 0 && c.groups?.[0] && <> {periodLine(c.groups[0])}.</>}
          </p>
        )}
        {groups.length === 0 ? (
          <ul style={{ margin: 0 }} data-debtors="">{c.debtors.map((d) => <li key={d.partyId}>{debtorLine(d)}</li>)}</ul>
        ) : groups.map((g, i) => (
          <section key={i} data-group="">
            <h3 style={{ font: "600 13px/1.4 'IBM Plex Sans'", margin: "14px 0 2px" }}>{groupHeading(g, i + 1, groups.length)}</h3>
            <div style={{ color: "#5C605E" }}>{periodLine(g)}</div>
            <ul style={{ margin: "0 0 4px" }}>{g.debtors.map((d) => <li key={d.partyId}>{debtorLine(d)}</li>)}</ul>
            <Rows rows={groupRows(g)} />
          </section>
        ))}

        <h2 style={H2}>4. Претенция{groups.length > 0 && " общо"}</h2>
        <Rows rows={groups.length === 0 ? claimRows(c) : totalRows(c)} />
        {groups.length > 0 && !c.debtorPartyId && (
          <div className="no-print" style={{ marginTop: 12 }}>
            <div style={{ color: "#5C605E" }}>Нов пакет само за един длъжник: с всички негови периоди и съсобствениците му в тях.</div>
            {c.debtors.map((d) => (
              <DebtorOnlyForm key={`${p.packetId}-${d.partyId}`} entrance={c.entranceId} unit={c.unitId} decision={c.decision.decisionId}
                debtor={d.partyId} name={d.name ?? `страна ${d.partyId}`} mintedKey={randomUUID()} />
            ))}
          </div>
        )}
        <p>Съдържанието е замразено при издаването: плащане или начисление след {date(c.issuedOn)} не го променя.</p>
        <div style={{ marginTop: 24, font: "400 11px/1.5 'IBM Plex Mono', monospace", color: "#6B6F6C" }}>
          {c.rule} · основание {p.basisHash} · закон {p.lawVersion} · изчислител {p.engineVersion}
          {p.issuedAt && <> · издадено {p.issuedAt.slice(0, 16).replace("T", " ")} UTC</>}
        </div>
      </article>
    </>
  );
}
