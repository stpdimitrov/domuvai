import type { Metadata } from "next";
import Link from "next/link";
import { Fragment } from "react";
import { api, API_URL, type Schemas } from "@/lib/api/client";
import { entrances, eur, inTurn, isDay, reach } from "@/lib/console";
import { unanswered, unansweredBy } from "@/lib/refusal";
import NoEntrance from "@/app/(console)/NoEntrance";
import { passedDecisions } from "@/app/(console)/entrance/charges/decisions";
import { randomUUID } from "node:crypto";
import RemissionForm from "./RemissionForm";
import DunningForm from "./DunningForm";
import CertificateForm from "./CertificateForm";
import { unitCertificates } from "./certificates";
import PacketForm from "./PacketForm";
import { unitPackets } from "./packets";
import { nextStep, STEP_LABEL, type DunningLine, type Step } from "@/lib/dunning";

export const metadata: Metadata = { title: "Задължения — Етаж" };

type Entrance = Schemas["EntranceView"];
type Owing = Schemas["UnitArrears"];

type Group =
  | { entrance: Entrance; kind: "ok"; arrears: Schemas["EntranceArrears"]; units: Map<string, string>; owners: Map<string, string>; namesFailed?: string }
  | { entrance: Entrance; kind: "failed"; message: string };

type Loaded =
  | { kind: "ok"; asOf: string; groups: Group[]; entranceCount: number }
  | { kind: "down" }
  | { kind: "unlisted"; status: number; message: string }
  | { kind: "none" };


/**
 * One screen, one server-side aggregation (ADR-011): every entrance's arrears as of a date (PM-DEBT-001, PM-DEBT-002 —
 * money ages them), joined to its units and to their owners on that date — a few entrances at a time. Every amount is
 * the API's — what is unpaid, the advance held and what is owed after it — and the page subtracts none of its own.
 * An entrance where nothing is unpaid is left out; one that failed is shown.
 */
async function load(asOf: string): Promise<Loaded> {
  const listed = await entrances();
  if (listed.kind !== "ok") return listed;
  if (listed.entrances.length === 0) return { kind: "none" };

  const groups = await inTurn(listed.entrances, async (entrance): Promise<Group | null> => {
    const path = { entranceId: entrance.id };
    const arrears = await reach(() => api.GET("/api/money/entrances/{entranceId}/arrears", { params: { path, query: { asOf } } }));
    if (!arrears?.data) return { entrance, kind: "failed", message: unansweredBy(arrears, "задълженията на входа") };
    if (arrears.data.units.length === 0) return null;

    const [units, owners] = await Promise.all([
      reach(() => api.GET("/api/registry/entrances/{entranceId}/units", { params: { path } })),
      reach(() => api.GET("/api/registry/entrances/{entranceId}/owners", { params: { path, query: { on: asOf } } })),
    ]);
    const names = new Map<string, string[]>();
    for (const o of owners?.data ?? []) {
      if (o.titleRole === "OWN") names.set(o.unitId, [...(names.get(o.unitId) ?? []), o.partyName]);   // an owner, not a user
    }
    return {
      entrance,
      kind: "ok",
      arrears: arrears.data,
      units: new Map((units?.data ?? []).map((u) => [u.id, u.designation])),
      owners: new Map([...names].map(([unit, list]) => [unit, list.sort((a, b) => a.localeCompare(b, "bg")).join(", ")])),
      // The amounts are money's and stay; a name the registry did not give is said to be refused, never left as a dash.
      namesFailed: [
        !units?.data && unansweredBy(units, "обектите на входа"),
        !owners?.data && unansweredBy(owners, "собствениците на входа"),
      ].filter(Boolean).join(" ") || undefined,
    };
  });
  return { kind: "ok", asOf, groups: groups.filter((g): g is Group => g !== null), entranceCount: listed.entrances.length };
}

/**
 * The band of a unit's oldest open debt: the most overdue band holding an amount. Money bands each debt, charge and
 * credits together, so a band holds an amount exactly when a debt in it is still open — the most overdue one is the
 * oldest. CURRENT means nothing is overdue yet.
 */
const oldestBand = (u: Owing) => [...u.buckets].reverse().find((b) => b.amountMinor > 0)?.band ?? "CURRENT";
/** Its advance covers all it has unpaid: the API's own figure after the advance is nothing. It stays listed, and owes nothing. */
const covered = (u: Owing) => u.netMinor === 0;
const overdue = (u: Owing) => !covered(u) && oldestBand(u) !== "CURRENT";
const TONE: Record<string, string | undefined> = { "90+": "#8E2318", "61-90": "#8E2318", "31-60": "#7A5210" };

const count = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;
const today = () => new Intl.DateTimeFormat("en-CA", { timeZone: "Europe/Sofia" }).format(new Date());
const date = (iso: string) => iso.split("-").reverse().join(".");

// The чл. 38 ЗУЕС → чл. 410 ГПК ladder (PM-DEBT-009), in the rule's words; the colours are the design's.
const TONE_OF: Record<Step, string> = { REMINDER: "#17191A", FORMAL_NOTICE: "#7A5210", DECISION: "#A32B23", ART_410: "#5B1B14" };
const LEGEND = (Object.keys(TONE_OF) as Step[]).map((s, i) => ({ c: TONE_OF[s], t: `${i + 1} ${STEP_LABEL[s]}` }));
const DIM = { color: "#6B6F6C" };
const FAILED = { color: "#8E2318" };

/** The unit whose remission form is open (`?entrance=&remit=`), with the entrance's passed decisions to cite — read only then. */
type Remit = { entrance: string; unit: string; decisions: { id: string; label: string }[]; unread?: string };
/** The unit whose dunning form is open (`?entrance=&dun=`): its history as the API lists it, and the decisions a DECISION may cite. */
type Dun = Remit & { history: DunningLine[]; unreadHistory?: string };

export default async function DebtsPage({ searchParams }: { searchParams: Promise<{ asOf?: string | string[]; entrance?: string | string[]; remit?: string | string[]; dun?: string | string[]; cert?: string | string[]; pkt?: string | string[] }> }) {
  const query = await searchParams;
  const asOf = isDay(query.asOf) ? query.asOf : today();   // a repeated parameter is a list, and no date
  const view = await load(asOf);
  const asked = typeof query.entrance === "string" && typeof query.remit === "string" ? { entrance: query.entrance, unit: query.remit } : null;
  const listedHere = asked && view.kind === "ok" && view.groups.some((g) => g.entrance.id === asked.entrance && g.kind === "ok" && g.arrears.units.some((u) => u.unitId === asked.unit));
  const decisions = asked && listedHere ? await passedDecisions(asked.entrance) : null;
  const remit: Remit | null = asked && decisions
    ? { ...asked, decisions: "passed" in decisions ? decisions.passed : [], unread: "refused" in decisions ? decisions.refused : undefined }
    : null;

  const dun = await dunning(view, query.entrance, query.dun);
  const cert = await certificates(view, query.entrance, query.cert);
  const pkt = await packets(view, query.entrance, query.pkt);

  const ok = view.kind === "ok" ? view.groups.filter((g) => g.kind === "ok") : [];
  const failed = view.kind === "ok" ? view.groups.length - ok.length : 0;
  const listed = ok.flatMap((g) => g.arrears.units);
  const owing = listed.filter((u) => !covered(u)).length;
  const late = listed.filter(overdue).length;

  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <span className="title">Задължения</span>
          <span className="divider" />
          <span className="meta">
            {view.kind === "ok" && (
              <>
                {count(owing, "обект дължи", "обекта дължат")}, {late} в просрочие ·{" "}
                {count(ok.length, "вход", "входа")} от {view.entranceCount} ·{" "}
                {failed > 0 && <span style={FAILED}>{count(failed, "вход не се зареди", "входа не се заредиха")} · </span>}
              </>
            )}
            към <span style={{ fontVariantNumeric: "tabular-nums" }}>{date(asOf)}</span>
          </span>
        </div>
        <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
          <button type="button" className="chip" disabled title="Поканите още не се водят в системата." style={{ opacity: 0.5, cursor: "not-allowed" }}>Генерирай покани</button>
        </div>
      </div>

      {view.kind !== "ok" ? (
        <div style={{ padding: "16px 24px" }}>
          <div style={{ background: "#FFFFFF", border: "1px solid #DEDDD9", padding: "16px 18px", font: "400 13px/1.6 'IBM Plex Sans'" }}>
            {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>. Стартирайте го (<code>app/</code>) и опреснете страницата.</>}
            {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
            {view.kind === "none" && <NoEntrance />}
          </div>
        </div>
      ) : (
        <Debts view={view} listed={listed.length} owing={owing} failed={failed} remit={remit} dun={dun} cert={cert} pkt={pkt} />
      )}
    </>
  );
}

/**
 * The unit whose dunning form is asked for, if it is listed here: its complete escalation history, as the API keeps it
 * (Rule: PM-DEBT-009), and the entrance's passed decisions a DECISION may cite — read only then.
 */
// Rule: PM-DEBT-009
async function dunning(view: Loaded, entrance: unknown, unit: unknown): Promise<Dun | null> {
  if (typeof entrance !== "string" || typeof unit !== "string" || view.kind !== "ok") return null;
  if (!view.groups.some((g) => g.entrance.id === entrance && g.kind === "ok" && g.arrears.units.some((u) => u.unitId === unit))) return null;
  const [history, decisions] = await Promise.all([
    reach(() => api.GET("/api/money/entrances/{entranceId}/units/{unitId}/dunning-steps", { params: { path: { entranceId: entrance, unitId: unit } } })),
    passedDecisions(entrance),
  ]);
  return {
    entrance, unit,
    history: (history?.data ?? []).map((s) => ({ step: s.step, stepDate: s.stepDate, decisionId: s.decisionId, documentId: s.documentId, recordedAt: s.recordedAt })),
    unreadHistory: history?.data ? undefined : unansweredBy(history, "стъпките по събирането"),
    decisions: "passed" in decisions ? decisions.passed : [],
    unread: "refused" in decisions ? decisions.refused : undefined,
  };
}

/** The unit whose certificates are asked for (`?entrance=&cert=`), if it is listed here: those issued, as the API lists them (Rule: PM-DEBT-007). */
type Cert = { entrance: string; unit: string; issued: { id: string; line: string }[]; unread?: string };

// Rule: PM-DEBT-007
async function certificates(view: Loaded, entrance: unknown, unit: unknown): Promise<Cert | null> {
  if (typeof entrance !== "string" || typeof unit !== "string" || view.kind !== "ok") return null;
  if (!view.groups.some((g) => g.entrance.id === entrance && g.kind === "ok" && g.arrears.units.some((u) => u.unitId === unit))) return null;
  return { entrance, unit, ...(await unitCertificates(entrance, unit)) };
}

/** The unit whose чл. 410 packets are asked for (`?entrance=&pkt=`): those issued, and the passed decisions one may be issued under. */
type Pkt = { entrance: string; unit: string; issued: { id: string; line: string }[]; unreadPackets?: string; decisions: { id: string; label: string }[]; unread?: string };

// Rule: PM-DEBT-003
async function packets(view: Loaded, entrance: unknown, unit: unknown): Promise<Pkt | null> {
  if (typeof entrance !== "string" || typeof unit !== "string" || view.kind !== "ok") return null;
  if (!view.groups.some((g) => g.entrance.id === entrance && g.kind === "ok" && g.arrears.units.some((u) => u.unitId === unit))) return null;
  const [listed, decisions] = await Promise.all([unitPackets(entrance, unit), passedDecisions(entrance)]);
  return {
    entrance, unit, issued: listed.issued, unreadPackets: listed.unread,
    decisions: "passed" in decisions ? decisions.passed : [],
    unread: "refused" in decisions ? decisions.refused : undefined,
  };
}

function Debts({ view, listed, owing, failed, remit, dun, cert, pkt }: { view: Extract<Loaded, { kind: "ok" }>; listed: number; owing: number; failed: number; remit: Remit | null; dun: Dun | null; cert: Cert | null; pkt: Pkt | null }) {
  return (
    <>
      <div style={{ padding: "16px 24px 0", display: "flex", alignItems: "center", justifyContent: "space-between", gap: 16 }}>
        <div style={{ display: "flex", alignItems: "center", gap: 14, font: "400 12px/1 'IBM Plex Sans'", color: "#5C605E", opacity: 0.55 }}>
          <span style={{ font: "500 10px/1 'IBM Plex Sans'", letterSpacing: ".14em", textTransform: "uppercase", color: "#6B6F6C" }}>Стълбица</span>
          {LEGEND.map((l) => (
            <span key={l.t} style={{ display: "flex", alignItems: "center", gap: 6 }}>
              <span style={{ width: 26, height: 5, background: l.c }} />
              {l.t}
            </span>
          ))}
        </div>
        <span style={{ font: "400 11.5px/1 'IBM Plex Mono', monospace", color: "#6B6F6C" }}>
          лихвата още не се води · сортирано по неплатено ↓
        </span>
      </div>

      <div className="pf-card" style={{ margin: "14px 24px 24px" }}>
        <div className="dt-grid pf-head">
          <div>Обект</div>
          <div>Собственик към {date(view.asOf)}</div>
          <div className="num">Неплатено</div>
          <div className="num" title="надплатено от обекта, държано като аванс">Аванс</div>
          <div className="num" title="неплатеното след аванса">Дължимо</div>
          <div className="num">Лихва</div>
          <div className="num">Просрочие</div>
          <div>Стъпка</div>
          <div>Следващо действие</div>
        </div>

        {view.groups.length === 0 && (
          <div className="dt-grid pf-row"><div style={{ ...DIM, gridColumn: "1 / -1" }}>Няма неплатени задължения към {date(view.asOf)}.</div></div>
        )}

        {view.groups.map((g, gi) => (
          <div key={g.entrance.id}>
            <div className={`dt-group${gi > 0 ? " mid" : ""}`}>
              <span>
                {g.entrance.label}{" "}
                <span className="gnote">
                  {g.kind === "ok" ? `· ${count(g.arrears.units.length, "обект", "обекта")} с неплатено` : ""}
                  {/* the entrance's advance is only what covers each unit's own debt — less than the units' advances add up to */}
                  {g.kind === "ok" && g.arrears.advanceMinor > 0 && ` ${eur(g.arrears.totalMinor)} − покрито с аванси ${eur(g.arrears.advanceMinor)}`}
                </span>
              </span>
              <span className="gtotal">{g.kind === "ok" ? eur(g.arrears.netMinor) : "—"}</span>
            </div>
            {g.kind === "failed" && (
              <div className="dt-grid pf-row"><div style={{ ...FAILED, gridColumn: "1 / -1" }}>{g.message}</div></div>
            )}
            {g.kind === "ok" && g.namesFailed && (
              <div className="dt-grid pf-row"><div style={{ ...FAILED, gridColumn: "1 / -1" }}>{g.namesFailed} Сумите са от API.</div></div>
            )}
            {g.kind === "ok" && g.arrears.units.map((u) => (
              <Fragment key={u.unitId}>
              <div className="dt-grid pf-row">
                <div style={{ fontWeight: 500 }}>
                  <Link href={`/entrance/statement?entrance=${g.entrance.id}&unit=${u.unitId}&asOf=${view.asOf}`}>{g.units.get(u.unitId) ?? "—"}</Link>
                </div>
                <div className="ellipsis">{g.owners.get(u.unitId) ?? "—"}</div>
                {/* Rule: PM-DEBT-010 — what the assembly remitted is said as remitted, never as paid; the figure is the API's */}
                <div className="num" title={u.remittedMinor > 0 ? `опростено ${eur(u.remittedMinor)} по решение на ОС` : undefined}>
                  {eur(u.totalMinor)}{u.remittedMinor > 0 && <span style={{ ...DIM, display: "block", fontSize: 11 }}>опростено {eur(u.remittedMinor)}</span>}
                </div>
                <div className="num" style={u.advanceMinor > 0 ? undefined : DIM}>{u.advanceMinor > 0 ? eur(u.advanceMinor) : "—"}</div>
                <div className="num" style={covered(u) ? DIM : { fontWeight: 500 }}>{eur(u.netMinor)}</div>
                <div className="num" style={DIM}>—</div>
                <div
                  className="num"
                  style={overdue(u) ? { color: TONE[oldestBand(u)] } : DIM}
                  title={u.oldestDebt ? `падеж ${date(u.oldestDebt.dueOn)} — датата на начислението плюс срока за плащане` : undefined}
                >
                  {covered(u) ? "покрито с аванс" : !u.oldestDebt ? "—" : overdue(u) ? count(u.oldestDebt.overdueDays, "ден", "дни") : "в срок"}
                </div>
                {/* Rule: PM-DEBT-009 — how far the running escalation has come, as money's arrears say */}
                <div style={u.dunningStep ? { color: TONE_OF[u.dunningStep] } : DIM}>{u.dunningStep ? STEP_LABEL[u.dunningStep] : "—"}</div>
                <div className="action">
                  <Link href={`/debts?asOf=${view.asOf}&entrance=${g.entrance.id}&dun=${u.unitId}#dun`} title="стъпки по събирането (PM-DEBT-009)">стъпка</Link>{" · "}
                  <Link href={`/debts?asOf=${view.asOf}&entrance=${g.entrance.id}&remit=${u.unitId}#remit`} title="опрощаване по решение на ОС (PM-DEBT-010)">опрости</Link>{" · "}
                  <Link href={`/debts?asOf=${view.asOf}&entrance=${g.entrance.id}&cert=${u.unitId}#cert`} title="удостоверение за задълженията на обекта (PM-DEBT-007)">удостоверение</Link>{" · "}
                  <Link href={`/debts?asOf=${view.asOf}&entrance=${g.entrance.id}&pkt=${u.unitId}#pkt`} title="заявление по чл. 410 ГПК (PM-DEBT-003)">чл. 410</Link>
                </div>
              </div>
              {remit && remit.entrance === g.entrance.id && remit.unit === u.unitId && (
                <RemissionForm entrance={g.entrance.id} unit={u.unitId} designation={g.units.get(u.unitId) ?? u.unitId}
                  decisions={remit.decisions} unread={remit.unread} today={today()} mintedKey={randomUUID()} />
              )}
              {dun && dun.entrance === g.entrance.id && dun.unit === u.unitId && (
                <DunningForm entrance={g.entrance.id} unit={u.unitId} designation={g.units.get(u.unitId) ?? u.unitId} asOf={view.asOf}
                  history={dun.history} unreadHistory={dun.unreadHistory} next={nextStep(u.dunningStep)}
                  decisions={dun.decisions} unread={dun.unread} today={today()} mintedKey={randomUUID()} />
              )}
              {cert && cert.entrance === g.entrance.id && cert.unit === u.unitId && (
                <CertificateForm entrance={g.entrance.id} unit={u.unitId} designation={g.units.get(u.unitId) ?? u.unitId}
                  issued={cert.issued} unread={cert.unread} mintedKey={randomUUID()} />
              )}
              {pkt && pkt.entrance === g.entrance.id && pkt.unit === u.unitId && (
                <PacketForm entrance={g.entrance.id} unit={u.unitId} designation={g.units.get(u.unitId) ?? u.unitId}
                  issued={pkt.issued} unreadPackets={pkt.unreadPackets} decisions={pkt.decisions} unread={pkt.unread} mintedKey={randomUUID()} />
              )}
              </Fragment>
            ))}
          </div>
        ))}

        <div className="dt-grid pf-foot">
          <div>Общо</div>
          <div style={{ color: "#6B6F6C", fontWeight: 400 }}>
            {count(listed, "обект", "обекта")} с неплатено · {count(owing, "дължи", "дължат")}
            {failed > 0 && <span style={FAILED}> · без {count(failed, "незареден вход", "незаредени входа")}</span>}
          </div>
          <div /><div /><div /><div /><div /><div /><div />
        </div>
      </div>
    </>
  );
}
