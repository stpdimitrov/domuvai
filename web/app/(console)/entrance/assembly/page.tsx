import { randomUUID } from "node:crypto";
import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL, type Schemas } from "@/lib/api/client";
import { entranceAt, isProfessional, reach, type EntranceAt } from "@/lib/console";
import { nameFor } from "@/lib/partyName";
import { postingRead } from "@/lib/protocol";
import { FORM, SCOPE } from "@/lib/proxy";
import { refused, unanswered, type Refused } from "@/lib/refusal";
import { noticeDeadline } from "@/lib/gaWizard";
import { sofiaLocal, sofiaTime } from "@/lib/sofia";
import { remissionMarkLine } from "@/lib/remission";
import { spendingLine } from "@/lib/spending";
import { stepsOf } from "@/lib/expulsion";
import { ballotLine } from "@/lib/assemblyRecords";
import AgendaForm from "./AgendaForm";
import BallotForm from "./BallotForm";
import QesBallotForm from "./QesBallotForm";
import MergeForm from "./MergeForm";
import ProtocolForm from "./ProtocolForm";
import AttendanceForm from "./AttendanceForm";
import CloseForm from "./CloseForm";
import ExpulsionForms from "./ExpulsionForms";
import ConveneForm from "./ConveneForm";
import NoticeForm from "./NoticeForm";
import NoticeHistory from "./NoticeHistory";
import NoticeSendForm from "./NoticeSendForm";
import ProxyForm from "./ProxyForm";
import ScheduleForm from "./ScheduleForm";
import SittingForm from "./SittingForm";
import VerifyForm from "./VerifyForm";
import VoteForm from "./VoteForm";
import { ActForm } from "@/app/(console)/ActForm";
import { custodianOf, draftRow } from "@/lib/assemblyNotices";
import { archiveProtocol, releaseNotice, removeItem } from "./noticeActions";
import NoEntrance from "@/app/(console)/NoEntrance";
import PartyName from "@/app/(console)/PartyName";
import PartyPicker from "../PartyPicker";

export const metadata: Metadata = { title: "Общи събрания — Етаж" };

type Entrance = Schemas["EntranceView"];

/** One answer of the API: what it served, or how it did not (null: the backend did not answer). */
type Part<T> = { ok: true; data: T } | { ok: false; by: Refused | null };
const part = <T,>(answer: { data?: T; error?: unknown; response: Response } | null): Part<T> =>
  answer?.data !== undefined ? { ok: true, data: answer.data } : { ok: false, by: answer ? refused(answer) : null };

type Shown = {
  assembly: Part<Schemas["AssemblyView"]>;
  quorum: Part<Schemas["QuorumView"]>;
  attendance: Part<Schemas["AttendanceView"][]>;
  proxies: Part<Schemas["ProxyView"][]>;
  /** Each agenda item's vote record, by item id — read on an OPEN assembly only: before it opens there is none. */
  votes: Record<string, Part<Schemas["VoteView"][]>>;
  /** Each agenda item's decision, by item id — read on an OPEN assembly only; the API's 404 is an item not closed yet. */
  decisions: Record<string, Part<Schemas["DecisionView"]>>;
  /** The protocol's posting, read on an OPEN assembly only; the API's 404 is a protocol not posted yet. */
  posting: Part<Schemas["ProtocolPostingView"]>;
  /** The book's units, read on an OPEN assembly only: the remission mark is picked from them and shown by them (PM-DEBT-010). */
  units: Part<Schemas["UnitView"][]>;
  /** A passed expulsion's execution, by item id — read for an EXPULSION item whose decision passed only (PM-DEBT-005). */
  expulsions: Record<string, Part<Schemas["ExpulsionView"]>>;
  /** The ballots received after the sitting, by item id — read for a tagged item once it is closed (PM-GA-017). */
  ballots: Record<string, Part<Schemas["AbsenteeBallotView"][]>>;
  /** Every notice the assembly posted, with its delivery record (PM-PMC-018) — read in every state. */
  deliveries: Part<Schemas["NoticeDeliveryRecord"][]>;
  /** Where the protocol's paper original is kept, read on an OPEN assembly only (PM-DOC-007). */
  archive: Part<Schemas["ProtocolArchiveView"]>;
  /** The agent's notice draft the address names, read on a DRAFT assembly only (PM-AI-010); none asked, none read. */
  draft: Part<Schemas["NoticeDraftView"]> | null;
  /** The assembly's notice drafts with their releases (PM-AI-002) — read in every state. */
  drafts: Part<Schemas["ListedNoticeDraft"][]>;
};
type Loaded =
  | {
      kind: "ok"; entrance: Entrance; mandates: Part<Schemas["StandingMandate"][]>; shown: Shown | null; asked: string | null;
      listed: Part<Schemas["AssemblySummaryView"][]>; year: Part<Schemas["HeldInYearView"]>; myself?: string;
    }
  | Exclude<EntranceAt, { kind: "ok" }>;

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * One screen, one server-side aggregation (ADR-011): the entrance's offices in force today and how each stands
 * (identity, PM-GOV-005), and — opened by its link — one assembly: what it is, its agenda, the quorum meter of the
 * sitting it is at (PM-GA-012) and the register and proxies behind it. Every figure is the API's: the page computes
 * no deadline, no share, no threshold and no majority. Each answer fails alone. The entrance's assemblies are listed
 * as the API orders them, each a link (PM-GA-002), under whether this year's was held (PM-GA-001) — the year Sofia's
 * calendar is in; whether it was held is the API's to say.
 */
async function load(entranceId: string | undefined, assemblyId: string | undefined, proposalId: string | undefined): Promise<Loaded> {
  const at = await entranceAt(entranceId);
  if (at.kind !== "ok") return at;
  const { entrance } = at;
  const path = { entranceId: entrance.id };
  const asked = assemblyId ?? null;
  const shownFor = async (id: string): Promise<Shown> => {
    const of = { params: { path: { ...path, assemblyId: id } } };
    const [assembly, quorum, attendance, proxies, deliveries, drafts] = await Promise.all([
      reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}", of)),
      reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/quorum", of)),
      reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/attendance", of)),
      reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/proxies", of)),
      reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/notice-deliveries", of)),   // Rule: PM-PMC-018
      reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/notice-drafts", of)),   // Rule: PM-AI-002
    ]);
    const open = assembly?.data?.status === "OPEN" ? assembly.data : undefined;
    const items = open?.agenda ?? [];
    const ofItem = (itemId: string) => ({ params: { path: { ...of.params.path, itemId } } });
    const [votes, decisions, posting, units] = await Promise.all([
      Promise.all(items.map((i) => reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/votes", ofItem(i.id))))),
      Promise.all(items.map((i) => reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/decision", ofItem(i.id))))),
      open ? reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/protocol-posting", of)) : null,   // Rule: PM-GA-020
      open ? reach(() => api.GET("/api/registry/entrances/{entranceId}/units", { params: { path } })) : null,   // Rule: PM-DEBT-010
    ]);
    const expelled = items.flatMap((i, n) => {   // Rule: PM-DEBT-005 — only a passed expulsion is executed
      const d = decisions[n]?.data;
      return i.itemType === "EXPULSION" && d?.outcome === "PASSED" ? [{ item: i.id, decisionId: d.id }] : [];
    });
    const expulsions = await Promise.all(expelled.map(({ decisionId }) =>
      reach(() => api.GET("/api/assembly/entrances/{entranceId}/decisions/{decisionId}/expulsion", { params: { path: { ...path, decisionId } } }))));
    const [archive, draft] = await Promise.all([
      open ? reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/protocol-archive", of)) : null,   // Rule: PM-GA-022
      assembly?.data?.status === "DRAFT" && proposalId && UUID.test(proposalId)
        ? reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/notice-drafts/{proposalId}", { params: { path: { ...of.params.path, proposalId } } }))   // Rule: PM-AI-010
        : undefined,
    ]);
    const held = items.filter((i, n) => decisions[n]?.data?.absenteeHeld);   // Rule: PM-GA-017 — ballots only where the sitting decided to hold them
    const ballots = await Promise.all(held.map((i) =>
      reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/absentee-ballots", ofItem(i.id)))));
    return {
      ballots: Object.fromEntries(held.map((i, n) => [i.id, part(ballots[n])])),
      expulsions: Object.fromEntries(expelled.map(({ item }, n) => [item, part(expulsions[n])])),
      assembly: part(assembly), quorum: part(quorum), attendance: part(attendance), proxies: part(proxies),
      votes: Object.fromEntries(items.map((i, n) => [i.id, part(votes[n])])),
      decisions: Object.fromEntries(items.map((i, n) => [i.id, part(decisions[n])])),
      posting: part(posting), units: part(units), deliveries: part(deliveries), archive: part(archive), draft: draft === undefined ? null : part(draft), drafts: part(drafts),
    };
  };
  const year = Number(sofiaTime(new Date().toISOString()).slice(6, 10));   // the calendar year in Sofia (PM-SYS-004), not this server's
  const [mandates, shown, listed, held, me] = await Promise.all([
    reach(() => api.GET("/api/identity/entrances/{entranceId}/mandates", { params: { path } })),   // "today" is the api's own: Sofia's, not this server's clock
    asked && UUID.test(asked) ? shownFor(asked) : Promise.resolve(null),
    reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies", { params: { path } })),
    reach(() => api.GET("/api/assembly/entrances/{entranceId}/years/{year}", { params: { path: { ...path, year } } })),
    reach(() => api.GET("/api/identity/me")),                       // for "myself" in a picker: no read of the book (WEB-52b)
  ]);
  return { kind: "ok", entrance, mandates: part(mandates), shown, asked, listed: part(listed), year: part(held), myself: me?.data?.partyId };
}

// The words for the API's codes. Any code not here is shown as it came, never guessed.
const OFFICE: Record<string, string> = { MB: "член на управителния съвет", BM: "управител", CTL: "контролен съвет / контрольор", CSH: "касиер" };
/** Who convened: an office, or the owners on their petition (PM-GA-003). */
const CONVENED: Record<string, string> = { ...OFFICE, OWNERS: "собствениците по искане" };
const STATUS: Record<string, { text: string; kind: "calm" | "warn" | "crit" }> = {
  DRAFT: { text: "чернова — поканата не е обявена", kind: "warn" },
  NOTICED: { text: "обявено", kind: "calm" },
  OPEN: { text: "открито", kind: "calm" },
};
const MODE: Record<string, string> = { IN_PERSON: "присъствено", VIDEO: "видеоконферентно", HYBRID: "смесено" };
const CHANNEL: Record<string, string> = { IN_PERSON: "лично", VIDEO: "видео", PROXY: "чрез пълномощник" };
const OUTCOME: Record<string, { text: string; kind: "calm" | "warn" | "crit" }> = { PASSED: { text: "прието", kind: "calm" }, NOT_PASSED: { text: "неприето", kind: "crit" } };
const STANDING: Record<string, string> = { PROVISIONAL: "предварително", FINAL: "окончателно" };
const DENOMINATOR: Record<string, string> = { REPRESENTED: "от представените идеални части", TOTAL: "от всички идеални части" };
const COMPARISON: Record<string, string> = { MORE_THAN: "повече от", AT_LEAST: "поне" };
const CHOICE: Record<string, string> = { FOR: "за", AGAINST: "против", ABSTAIN: "въздържал се" };
const word = (table: Record<string, string>, code: string) => table[code] ?? code;

const date = (iso: string) => iso.split("-").reverse().join(".");
/** A party as the API gives it where no read names it (a unit, an actor — Q4): its id. The whole id is on hover. */
const Party = ({ id }: { id: string | undefined }) => (id ? <span className="mono" title={id}>{id.slice(0, 8)}</span> : <>—</>);
const DIM = { color: "#6B6F6C" };
const FAILED = { color: "#8E2318" };
const HEADING = { font: "500 10px/1 'IBM Plex Sans'", letterSpacing: ".14em", textTransform: "uppercase" as const, color: "#6B6F6C" };

function Standing({ s }: { s: Schemas["Standing"] }) {
  if (s.kind === "IN_TERM") return <>в мандат{s.until && <> до {date(s.until)}</>}</>;
  if (s.kind === "ELECTION_DUE") return <span style={{ color: "#7A5210" }}>изборът се дължи{s.electBy && <> до {date(s.electBy)}</>}</span>;
  if (s.kind === "EXPIRED_ACTING") return <span style={FAILED}>мандатът е изтекъл — изпълнява{s.actingSince && <> от {date(s.actingSince)}</>}</span>;
  return <>{s.kind}</>;
}

export default async function AssemblyPage({ searchParams }: { searchParams: Promise<{ entrance?: string | string[]; assembly?: string | string[]; voided?: string | string[]; moved?: string | string[]; removed?: string | string[]; draft?: string | string[]; release?: string | string[] }> }) {
  const query = await searchParams;
  const view = await load(
    typeof query.entrance === "string" ? query.entrance : undefined,
    typeof query.assembly === "string" ? query.assembly : undefined,   // a repeated parameter is a list, and no assembly
    typeof query.draft === "string" ? query.draft : undefined,
  );
  const entrance = view.kind === "ok" ? view.entrance : undefined;
  const professional = await isProfessional();   // Rule: PM-PMC-015 — the guide is the self-managed mode's

  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill"><span className="name">{entrance?.label ?? "—"}</span></span>
          <span className="meta">Общи събрания</span>
          {!professional && entrance && <Link href={`/entrance/assembly/wizard?entrance=${entrance.id}${typeof query.assembly === "string" ? `&assembly=${encodeURIComponent(query.assembly)}` : ""}`} className="chip active">Водач стъпка по стъпка</Link>}
        </div>
      </div>

      {view.kind !== "ok" ? (
        <div style={{ padding: "16px 24px" }}>
          <div style={{ background: "#FFFFFF", border: "1px solid #DEDDD9", padding: "16px 18px", font: "400 13px/1.6 'IBM Plex Sans'" }}>
            {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>. Стартирайте го (<code>app/</code>) и опреснете страницата.</>}
            {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
            {view.kind === "none" && <NoEntrance />}
            {view.kind === "unknown" && <>Входът <code>{view.id}</code> не е регистриран.</>}
          </div>
        </div>
      ) : (
        <Body view={view} voided={query.voided === "1" ? "agenda" : query.moved === "1" ? "moved" : query.removed === "1" ? "removed" : null} release={typeof query.release === "string" && UUID.test(query.release) ? query.release : undefined} />
      )}
    </>
  );
}

/** Why the api voided a posted notice, as the act that did it answered (PM-GA-006): an item added, or the meeting moved. */
type Voided = "agenda" | "moved" | "removed" | null;

function Body({ view, voided, release }: { view: Extract<Loaded, { kind: "ok" }>; voided: Voided; release?: string }) {
  const { entrance, mandates, shown, asked, listed, year, myself } = view;
  return (
    <div style={{ padding: "0 24px 24px" }}>
      <div style={{ margin: "20px 0 0", ...HEADING }}>Управа на входа днес</div>
      <div className="pf-card cp-card" style={{ margin: "12px 0 0" }}>
        <div className="as-mandates pf-head">
          <div>Длъжност</div><div>Лице</div><div className="num">От</div><div className="num">До</div><div>Положение</div>
        </div>
        {!mandates.ok && <div className="as-mandates pf-row"><div style={{ ...FAILED, gridColumn: "1 / -1" }}>{unanswered(mandates.by, "мандатите на входа")}</div></div>}
        {mandates.ok && mandates.data.length === 0 && (
          <div className="as-mandates pf-row"><div style={{ ...DIM, gridColumn: "1 / -1" }}>Няма вписан мандат в сила днес — входът няма управа, която да свика събрание.</div></div>
        )}
        {mandates.ok && mandates.data.map((m) => (
          <div key={m.mandateId} className="as-mandates pf-row">
            <div>{word(OFFICE, m.role)}</div>
            <div><PartyName id={m.partyId} name={m.partyName} /></div>
            <div className="num">{date(m.validFrom)}</div>
            <div className="num">{date(m.validTo)}</div>
            <div><Standing s={m.standing} /></div>
          </div>
        ))}
      </div>

      <Listed entrance={entrance.id} listed={listed} year={year} asked={asked} />
      {asked && !shown && (
        <div className="as-note" style={FAILED}>„{asked}“ не е събрание — връзката към събранието съдържа неговия идентификатор.</div>
      )}
      {shown && <Assembly shown={shown} entrance={entrance.id} voided={voided} myself={myself} release={release} />}

      <div style={{ margin: "24px 0 0", ...HEADING }}>Свикване на общо събрание</div>
      <div className="co-card" style={{ marginTop: 12 }}>
        <ConveneForm entrance={entrance.id} />
      </div>
    </div>
  );
}

/**
 * Rule: PM-GA-002 — the entrance's assemblies, as the API orders them (the one meeting latest first), each opening by
 * its link; above them, whether this year's was held (PM-GA-001), in the API's count against the law's.
 */
function Listed({ entrance, listed, year, asked }: {
  entrance: string; listed: Part<Schemas["AssemblySummaryView"][]>; year: Part<Schemas["HeldInYearView"]>; asked: string | null;
}) {
  const link = (id: string) => `/entrance/assembly?entrance=${encodeURIComponent(entrance)}&assembly=${encodeURIComponent(id)}`;
  return (
    <>
      <div style={{ margin: "24px 0 0", ...HEADING }}>Общи събрания на входа</div>
      <div className="co-card as-facts" style={{ marginTop: 12 }}>
        {!year.ok ? (
          <div style={FAILED}>{unanswered(year.by, "дали годишното събрание е проведено")}</div>
        ) : (
          <div>
            <span className="k">През {year.data.year}</span>
            проведени <b className="mono">{year.data.held}</b> от <b className="mono">{year.data.required}</b> по <span className="mono">{year.data.requiredSource}</span>{" "}
            <span className={`badge ${year.data.met ? "calm" : "warn"}`}>{year.data.met ? "годишното е проведено" : "годишното не е проведено"}</span>
            {year.data.firstAssemblyId && year.data.firstHeldOn && (
              <> · първото — <Link href={link(year.data.firstAssemblyId)}>{date(year.data.firstHeldOn)}</Link></>
            )}
          </div>
        )}
      </div>
      <div className="pf-card cp-card" style={{ margin: "12px 0 0" }}>
        <div className="as-list pf-head"><div>Кога</div><div>Състояние</div><div>Свикано от</div><div></div></div>
        {!listed.ok && <div className="as-list pf-row"><div style={{ ...FAILED, gridColumn: "1 / -1" }}>{unanswered(listed.by, "събранията на входа")}</div></div>}
        {listed.ok && listed.data.length === 0 && (
          <div className="as-list pf-row"><div style={{ ...DIM, gridColumn: "1 / -1" }}>Няма свикано събрание. Новото се отваря веднага след свикването.</div></div>
        )}
        {listed.ok && listed.data.map((a) => (
          <div key={a.id} className={`as-list pf-row${a.id === asked ? " picked" : ""}`}>
            <div className="num">{sofiaTime(a.scheduledAt)}</div>
            <div>{(STATUS[a.status] ?? { text: a.status }).text}</div>
            <div>{word(CONVENED, a.convenedAs)}</div>
            <div>{a.id === asked ? <span style={DIM}>отворено</span> : <Link href={link(a.id)}>отвори</Link>}</div>
          </div>
        ))}
      </div>
    </>
  );
}

// Rule: PM-GA-020
// Rule: PM-GA-023
// Rule: PM-SEC-001
// Rule: PM-VOTE-008 (the agenda row shows a works item's necessary and urgent mark)
function Assembly({ shown, entrance, voided, myself, release }: { shown: Shown; entrance: string; voided: Voided; myself?: string; release?: string }) {
  const { assembly, quorum, attendance, proxies, votes, decisions, expulsions } = shown;
  const protocol = postingRead(shown.posting);
  if (!assembly.ok) return <div className="as-note" style={FAILED}>{unanswered(assembly.by, "събранието")}</div>;
  const a = assembly.data;
  const status = STATUS[a.status] ?? { text: a.status, kind: "warn" as const };
  return (
    <>
      <div style={{ margin: "24px 0 0", display: "flex", alignItems: "center", gap: 10 }}>
        <span style={HEADING}>Общо събрание</span>
        <span className={`badge ${status.kind}`}>{status.text}</span>
        <Link href={`/entrance/assembly/papers?entrance=${entrance}&assembly=${a.id}`}>документи за печат</Link>   {/* Rule: PM-GA-026 */}
        {a.status === "OPEN" && <Link href={`/entrance/assembly/minutes?entrance=${entrance}&assembly=${a.id}`}>протокол</Link>}   {/* Rule: PM-GA-021 */}
        {a.status === "OPEN" && <> · <Link href={`/entrance/assembly/documents?entrance=${entrance}&assembly=${a.id}`}>документи за печат</Link></>}   {/* Rule: PM-GA-026 */}
      </div>
      <div className="co-card as-facts" style={{ marginTop: 12 }}>
        <div><span className="k">Кога</span>{sofiaTime(a.scheduledAt)}</div>
        <div><span className="k">Къде</span>{a.place}</div>
        <div><span className="k">Начин</span>{word(MODE, a.mode)}</div>
        <div><span className="k">Свикано от</span>{word(CONVENED, a.convenedAs)} · <Party id={a.convenedBy} /></div>
        <div><span className="k">Покана</span>{a.noticePostedAt ? <>обявена на {sofiaTime(a.noticePostedAt)}</> : <span style={DIM}>не е обявена</span>}</div>
        <div><span className="k">Неотложно</span>{a.urgent ? <>да — {a.urgencyReason ?? <span style={FAILED}>без записана причина</span>}</> : "не"}</div>
      </div>

      <div style={{ margin: "20px 0 0", ...HEADING }}>Доставка на поканите</div>   {/* Rule: PM-PMC-018, PM-SYS-007 — the posting act first, the sends beside it */}
      <div className="co-card" style={{ marginTop: 12 }}>
        <NoticeHistory records={shown.deliveries.ok ? shown.deliveries.data : undefined} failed={shown.deliveries.ok ? undefined : unanswered(shown.deliveries.by, "историята на доставката")} />
        <NoticeSendForm key={a.id} entrance={entrance} assembly={a.id} notices={["NOTICE", "PROTOCOL"]} mintedKey={randomUUID()} />
      </div>

      <div style={{ margin: "20px 0 0", ...HEADING }}>Дневен ред</div>
      <div className="pf-card cp-card" style={{ margin: "12px 0 0" }}>
        <div className="as-agenda pf-head"><div>№</div><div>Точка</div><div>Вид</div><div>Мнозинство по</div></div>
        {a.agenda.length === 0 && <div className="as-agenda pf-row"><div style={{ ...DIM, gridColumn: "1 / -1" }}>Дневният ред е празен.</div></div>}
        {[...a.agenda].sort((x, y) => x.ordinal - y.ordinal).map((i) => (
          <div key={i.id} className="as-agenda pf-row">
            <div className="num">{i.ordinal}</div>
            <div className="ellipsis" title={i.text}>{i.text}</div>
            <div><span className="mono">{i.itemType}</span>{i.absenteeEligible && " · и неприсъствено"}{i.respondentPartyId && <> · за <Party id={i.respondentPartyId} /></>}{i.necessaryReason && <> · необходим и неотложен: {i.necessaryReason}</>}</div>
            <div className="mono">{i.majorityRuleId}</div>
          </div>
        ))}
      </div>
      {(a.status === "DRAFT" || a.status === "NOTICED") && a.agenda.filter((i) => i.templateRef).map((i) => (   // Rule: PM-GOV-007 — only the template's item is taken off, with why
        <div key={i.id} className="co-card" style={{ marginTop: 12 }}>
          <ActForm act={removeItem} hidden={{ entrance, assembly: a.id, item: i.id, ...(a.status === "NOTICED" && { noticed: "1" }) }}
            title={`Махане на точка ${i.ordinal} от дневния ред`} fields={[{ name: "reason", label: "Причина" }]} button="Махни точката"
            hint={a.status === "NOTICED" ? "Поканата е обявена: след махането тя отпада и трябва да се обяви отново." : "Причината се запазва."} />
        </div>
      ))}
      {a.removedItems.length > 0 && (   // Rule: PM-GOV-007 — what was taken off, why and when, as the api keeps it
        <div className="co-card as-facts" style={{ marginTop: 12 }}>
          {a.removedItems.map((r) => (
            <div key={r.agendaItemId}><span className="k">Махната точка {r.ordinal}</span>{r.text} — {r.reason} · {sofiaTime(r.removedAt)} · <Party id={r.removedBy} /></div>
          ))}
        </div>
      )}
      {voided && a.status === "DRAFT" && (   // the api answered with the notice void: the assembly is a draft again; a typed ?voided=1 on a noticed one says nothing
        <div className="as-note" style={{ color: "#7A5210" }}>
          {voided === "agenda" ? "Точката е добавена след обявяването на поканата" : voided === "removed" ? "Точка е махната след обявяването на поканата" : "Събранието е преместено след обявяването на поканата"} — поканата
          отпада и събранието трябва да се обяви отново.
        </div>
      )}
      {(a.status === "DRAFT" || a.status === "NOTICED") && (   // the agenda the api keeps open; adding after notice voids it (PM-GA-006)
        <div className="co-card" style={{ marginTop: 12 }}>
          <PartyPicker id={`parties-respondent-${a.id}`} entrance={entrance} />   {/* Rule: PM-VOTE-006 — an expulsion's respondent, any party of the book */}
          <AgendaForm entrance={entrance} assembly={a.id} parties={`parties-respondent-${a.id}`} />
        </div>
      )}

      <NoticeDrafts drafts={shown.drafts} entrance={entrance} assembly={a.id} draft={a.status === "DRAFT"} />

      {(a.status === "DRAFT" || a.status === "NOTICED") && (   // the acts the api allows before the meeting opens; who may do them is the api's (PM-SEC-001)
        <>
          {a.status === "DRAFT" && (   // only a recorded posting act makes it NOTICED (PM-GA-007, PM-SYS-013)
            <>
              <div style={{ margin: "20px 0 0", ...HEADING }}>Обявяване на поканата</div>
              {(a.latestNoticeDay || a.latestNoticeAt) && <div className="as-note" style={{ color: "#7A5210" }}>{noticeDeadline(a, date, sofiaTime)}</div>}   {/* Rule: PM-GA-004, PM-GA-005 — the api's */}
              <NoticeDraft draft={shown.draft} entrance={entrance} assembly={a.id} released={release} />
              <div className="co-card" style={{ marginTop: 12 }}>
                <PartyPicker id="parties-notice" entrance={entrance} role="OWN" dayField="postedAt" />
                <NoticeForm entrance={entrance} assembly={a.id} parties="parties-notice" releaseId={release} />
              </div>
            </>
          )}
          <div style={{ margin: "20px 0 0", ...HEADING }}>Преместване</div>
          <div className="co-card" style={{ marginTop: 12 }}>
            <ScheduleForm entrance={entrance} assembly={a.id} noticed={a.status === "NOTICED"} scheduledAt={sofiaLocal(a.scheduledAt)} place={a.place} />
          </div>
        </>
      )}

      <Quorum quorum={quorum} />
      {a.status === "NOTICED" && (   // a sitting is weighed only on a noticed assembly; which one, when and who may weigh it are the api's (PM-GA-013, PM-GA-014, PM-SEC-001)
        <div className="co-card" style={{ marginTop: 12 }}>
          <SittingForm entrance={entrance} assembly={a.id} at={quorum.ok ? quorum.data : undefined} />
        </div>
      )}
      <Register attendance={attendance} proxies={proxies} entrance={entrance} assembly={a.id} />
      {(a.status === "DRAFT" || a.status === "NOTICED") && (   // the proxies the api takes; who may, how many and in what form are the api's (PM-GA-009, PM-GA-010, PM-GA-011)
        <>
          <div style={{ margin: "20px 0 0", ...HEADING }}>Вписване на пълномощно</div>
          <div className="co-card" style={{ marginTop: 12 }}>
            <PartyPicker id="parties-proxy" entrance={entrance} />
            <ProxyForm entrance={entrance} assembly={a.id} parties="parties-proxy" mintedKey={randomUUID()} />
          </div>
        </>
      )}
      {(a.status === "NOTICED" || a.status === "OPEN") && (   // the register is kept for these; on which day, for which sitting and by whom are the api's (PM-GA-012, PM-SEC-001)
        <div className="co-card" style={{ marginTop: 12 }}>
          <PartyPicker id="parties-attendance" entrance={entrance} myself={myself} />
          <AttendanceForm entrance={entrance} assembly={a.id} mode={a.mode} parties="parties-attendance" mintedKey={randomUUID()} />
        </div>
      )}
      {a.status === "OPEN" && [...a.agenda].sort((x, y) => x.ordinal - y.ordinal).map((i) => (
        <Votes key={i.id} item={i} ballots={shown.ballots[i.id]} votes={votes[i.id]} decision={decisions[i.id]} entrance={entrance} assembly={a.id} myself={myself} units={shown.units} expulsion={expulsions[i.id]} />
      ))}
      {a.status === "OPEN" && (   // the posting as the api reads it, or the form while it answers 404. On which day, by whom and who may read it are the api's (PM-GA-023, PM-SEC-001)
        <>
          <div style={{ margin: "20px 0 0", ...HEADING }}>Обявяване на протокола</div>
          {protocol.failed && <div className="as-note" style={FAILED}>{protocol.failed}</div>}
          <ProtocolForm key={a.id} entrance={entrance} assembly={a.id} mintedKey={randomUUID()} read={protocol.posted} open={protocol.open} />
          <Archive archive={shown.archive} entrance={entrance} assembly={a.id} />
        </>
      )}
    </>
  );
}

/**
 * Rule: PM-AI-002, PM-AI-010 — the agent's notice draft, opened from the list: read only, as the api offers it (a draft lacking a
 * mandatory field is refused, in the api's words). A person releases it by the button; nothing releases it by itself. The
 * released notice is then posted by the form below, which names the release.
 */
// Rule: PM-AI-002
// Rule: PM-AI-010
function NoticeDraft({ draft, entrance, assembly, released }: { draft: Shown["draft"]; entrance: string; assembly: string; released?: string }) {
  return (
    <div className="co-card" style={{ marginTop: 12 }}>
      {!draft && !released && <div className="as-hint">Чернова от асистента се отваря от списъка „Чернови на поканата“ по-горе.</div>}
      {released && <div className="as-note" role="status">Поканата е освободена. Обявете я с формата по-долу — тя ще посочи това освобождаване.</div>}
      {draft && !draft.ok && <div className="as-refused" role="alert">{unanswered(draft.by, "черновата")}</div>}
      {draft?.ok && (
        <>
          <pre style={{ whiteSpace: "pre-wrap", margin: "12px 0" }}>{draft.data.content}</pre>
          <div className="as-hint">Черновата е предложена от асистента. Отпечатък: <span className="mono">{draft.data.contentHash}</span></div>
          <ActForm act={releaseNotice} hidden={{ entrance, assembly, proposal: draft.data.proposalId }} button="Освободи поканата"
            hint="Освобождавате точно този текст от свое име; записват се кой, кога и с каква длъжност." />
        </>
      )}
    </div>
  );
}

/**
 * Rule: PM-AI-002 — the assembly's notice drafts as the API lists them, newest first: each one's validation and, once
 * released, who released it, in which office, when and whether the text differs from the proposed one. The release's
 * hashes are compared, not shown: they are keyed (PM-SEC-010), so they would not match the draft's own fingerprint.
 * A draft is opened only while the assembly is a draft; whether it may be released is the API's.
 */
// Rule: PM-AI-002
function NoticeDrafts({ drafts, entrance, assembly, draft }: { drafts: Shown["drafts"]; entrance: string; assembly: string; draft: boolean }) {
  return (
    <>
      <div style={{ margin: "20px 0 0", ...HEADING }}>Чернови на поканата</div>
      <div className="co-card as-facts" style={{ marginTop: 12 }}>
        {!drafts.ok && <div style={FAILED}>{unanswered(drafts.by, "черновите на поканата")}</div>}
        {drafts.ok && drafts.data.length === 0 && <div style={DIM}>Няма чернови на поканата.</div>}
        {drafts.ok && drafts.data.map(draftRow).map((d) => (
          <div key={d.id} data-draft={d.id}>
            <span className="k">Чернова <span className="mono" title={d.id}>{d.id.slice(0, 8)}</span></span>{d.proposed} · {d.validation}
            {d.release ? (
              <> · освободена от <Party id={d.release.by} /> ({word(OFFICE, d.release.role)}) на {d.release.at}
                {d.release.hash !== d.release.proposedHash && <> · освободеният текст се различава от предложения</>}</>
            ) : " · не е освободена"}
            {draft && <> · <Link href={`/entrance/assembly?entrance=${entrance}&assembly=${assembly}&draft=${d.id}`}>отвори</Link></>}
          </div>
        ))}
      </div>
    </>
  );
}

/**
 * Rule: PM-GA-022, PM-DOC-007 — where the paper original of the protocol is kept and by whom: the current record, its
 * history oldest first as the api lists it, and the form that records the next one. Nothing is edited.
 */
// Rule: PM-GA-022
// Rule: PM-DOC-007
// Rule: PM-SEC-002
function Archive({ archive, entrance, assembly }: { archive: Shown["archive"]; entrance: string; assembly: string }) {
  return (
    <>
      <div style={{ margin: "20px 0 0", ...HEADING }}>Оригиналът на протокола на хартия</div>
      <div className="co-card as-facts" style={{ marginTop: 12 }}>
        {!archive.ok && <div style={FAILED}>{unanswered(archive.by, "архива на протокола")}</div>}
        {archive.ok && archive.data.missing && <div style={{ color: "#7A5210" }}>Не е вписано къде се пази оригиналът.</div>}
        {archive.ok && archive.data.history.map((e) => (
          <div key={e.id}><span className="k">{sofiaTime(e.recordedAt)}</span>{e.location} · пази: {custodianOf(e)}{e.id === archive.data.current?.id && <b> (сегашно)</b>}</div>
        ))}
      </div>
      <div className="co-card" style={{ marginTop: 12 }}>
        <ActForm act={archiveProtocol} hidden={{ entrance, assembly, key: randomUUID() }} button="Впиши мястото"
          fields={[{ name: "location", label: "Къде се пази" }, { name: "custodian", label: "Кой го пази" }]}
          hint="Сканираното копие не е оригиналът. Всяко преместване е нов запис; старите остават." />
      </div>
    </>
  );
}

/** Rule: PM-GA-012 — the meter as the API weighs it: the share present against the threshold in force, never one of the page's. */
function Quorum({ quorum }: { quorum: Shown["quorum"] }) {
  return (
    <>
      <div style={{ margin: "20px 0 0", ...HEADING }}>Кворум</div>
      <div className="co-card as-facts" style={{ marginTop: 12 }}>
        {!quorum.ok ? (
          <div style={FAILED}>{unanswered(quorum.by, "кворума")}</div>
        ) : (
          <>
            <div>
              <span className="k">Заседание</span>№ {quorum.data.sessionNo} · може да започне от {sofiaTime(quorum.data.opensFrom)}
            </div>
            <div>
              <span className="k">Присъстват</span>
              <b className="mono">{quorum.data.representedPct}%</b> от идеалните части · праг <b className="mono">{quorum.data.thresholdPct}%</b>{" "}
              <span className={`badge ${quorum.data.met ? "calm" : "warn"}`}>{quorum.data.met ? "има кворум" : "няма кворум"}</span>
            </div>
            <div>
              <span className="k">Прагът</span>
              <span className="mono">{quorum.data.thresholdSource}</span>
              {!quorum.data.thresholdVerified && <span style={{ color: "#7A5210" }}> · числото чака потвърждение от юрист</span>} · към {date(quorum.data.weighedOn)}
            </div>
            {quorum.data.concentratedPct && (
              <div>
                <span className="k">Концентрация</span>
                {quorum.data.concentratedBy ? <Party id={quorum.data.concentratedBy} /> : <>един собственик</>} притежава {quorum.data.concentratedPct}%
                {!quorum.data.concentratedBy && <span style={DIM}> · кой е — виждат управителят, управителният и контролният съвет</span>}
              </div>
            )}
            {quorum.data.derivedParts && <div style={{ color: "#7A5210" }}>Част от тежестта стои на идеални части, изведени от площта.</div>}
            {quorum.data.cannotWeigh.map((why) => <div key={why} style={FAILED}>Не може да се претегли: {why}</div>)}
            {quorum.data.sittings.map((s) => (
              <div key={s.id}>
                <span className="k">Заседание № {s.sessionNo}</span>
                {s.quorumMet ? <>открито{s.openedAt && <> в {sofiaTime(s.openedAt)}</>}</> : "без кворум"} · {s.representedPct}% при праг {s.thresholdPct}% · претеглено {sofiaTime(s.weighedAt)}
              </div>
            ))}
          </>
        )}
      </div>
    </>
  );
}

/** Rule: PM-GA-012, PM-GA-016 — the register as the API serves it: whether a line counts is its `counted`; an unverified video line offers the verification. */
function Register({ attendance, proxies, entrance, assembly }: { attendance: Shown["attendance"]; proxies: Shown["proxies"]; entrance: string; assembly: string }) {
  return (
    <>
      <div style={{ margin: "20px 0 0", display: "flex", justifyContent: "space-between", alignItems: "center" }}>
        <span style={HEADING}>Присъствен списък и пълномощни</span>
        <span style={{ font: "400 11.5px/1 'IBM Plex Mono', monospace", ...DIM }}>лицата са с идентификатор; името стои до него, когато системата го дава</span>
      </div>
      <div className="pf-card cp-card" style={{ margin: "12px 0 0" }}>
        <div className="as-register pf-head"><div>Лице</div><div>Заседание</div><div>Начин</div><div>Брои се</div><div>Представлява</div></div>
        {!attendance.ok && <div className="as-register pf-row"><div style={{ ...FAILED, gridColumn: "1 / -1" }}>{unanswered(attendance.by, "присъствения списък")}</div></div>}
        {attendance.ok && attendance.data.length === 0 && <div className="as-register pf-row"><div style={{ ...DIM, gridColumn: "1 / -1" }}>Никой не е вписан.</div></div>}
        {attendance.ok && attendance.data.map((l) => (
          <div key={l.id} className="as-register pf-row">
            <div><PartyName id={l.attendeePartyId} name={nameFor(l.attendeePartyId, l.names)} /></div>
            <div className="num">{l.sessionNo}</div>
            <div>{word(CHANNEL, l.channel)}{l.channel === "VIDEO" && (l.identityVerified ? " · самоличността е проверена" : " · самоличността не е проверена")}</div>
            <div>{l.counted ? "да" : <span style={DIM}>не</span>}</div>
            <div>{l.represents.length ? l.represents.map((p, i) => <span key={p}>{i > 0 && ", "}<PartyName id={p} name={nameFor(p, l.names)} /></span>) : "—"}</div>
            {l.channel === "VIDEO" && !l.identityVerified && (   // Rule: PM-GA-016 — counted only once the api records the verification
              <VerifyForm entrance={entrance} assembly={assembly} attendance={l.id} />
            )}
          </div>
        ))}
      </div>
      <div className="pf-card cp-card" style={{ margin: "12px 0 0" }}>
        <div className="as-register pf-head"><div>Упълномощител</div><div>Пълномощник</div><div>Форма</div><div>За</div><div>Вписано</div></div>
        {!proxies.ok && <div className="as-register pf-row"><div style={{ ...FAILED, gridColumn: "1 / -1" }}>{unanswered(proxies.by, "пълномощните")}</div></div>}
        {proxies.ok && proxies.data.length === 0 && <div className="as-register pf-row"><div style={{ ...DIM, gridColumn: "1 / -1" }}>Няма вписано пълномощно.</div></div>}
        {proxies.ok && proxies.data.map((p) => (
          <div key={p.id} className="as-register pf-row">
            <div><PartyName id={p.principalPartyId} name={nameFor(p.principalPartyId, p.names)} /></div>
            <div><PartyName id={p.agentPartyId} name={nameFor(p.agentPartyId, p.names)} /></div>
            <div>{word(FORM, p.form)}</div>
            <div>{word(SCOPE, p.scope)}{p.scope === "LISTED_ITEMS" && ` ${p.items.join(", ")}`}</div>
            <div className="num">{sofiaTime(p.registeredAt)}</div>
          </div>
        ))}
      </div>
    </>
  );
}

/**
 * One item's vote record as the API serves it, row by row in its order:
 * each row's weight is the API's, a correction shows what it reverses and why, a reversed row is marked not in
 * effect. Who may read it is the API's; a refusal stands in place of the rows. Below it, while the API has no decision
 * on the item (its 404), the forms to record a vote and to close the item; once closed, the decision instead.
 */
// Rule: PM-VOTE-014
// Rule: PM-VOTE-016
// Rule: PM-ORG-005
// Rule: PM-SEC-001
// Rule: PM-SEC-002
// Rule: PM-GA-017
function Votes({ item, ballots, votes, decision, entrance, assembly, myself, units, expulsion }: {
  item: Schemas["AgendaItemView"]; ballots?: Part<Schemas["AbsenteeBallotView"][]>; votes: Part<Schemas["VoteView"][]> | undefined; decision: Part<Schemas["DecisionView"]> | undefined; entrance: string; assembly: string; myself?: string;
  units: Shown["units"]; expulsion?: Part<Schemas["ExpulsionView"]>;
}) {
  const book = units.ok ? units.data.map((u) => ({ id: u.id, designation: u.designation })) : null;   // Rule: PM-DEBT-010 — the mark's units
  const unread = units.ok ? undefined : `${unanswered(units.by, "обектите на входа")} Обектът за опрощаване се посочва с идентификатора му.`;
  const open = decision !== undefined && !decision.ok && decision.by?.status === 404;   // the API's word for an item not closed yet
  return (
    <>
      <div style={{ margin: "20px 0 0", ...HEADING }}>Гласуване — точка {item.ordinal}</div>
      <div className="pf-card cp-card" style={{ margin: "12px 0 0" }}>
        <div className="as-votes pf-head"><div>Собственик</div><div>Обект</div><div>Тежест</div><div>Глас</div><div>Начин · засед.</div><div>Записан</div></div>
        {votes && !votes.ok && <div className="as-votes pf-row"><div style={{ ...FAILED, gridColumn: "1 / -1" }}>{unanswered(votes.by, "гласовете по точката")}</div></div>}
        {votes?.ok && votes.data.length === 0 && <div className="as-votes pf-row"><div style={{ ...DIM, gridColumn: "1 / -1" }}>Няма записани гласове.</div></div>}
        {votes?.ok && votes.data.map((r) => (
          <div key={r.id} className="as-votes pf-row" style={r.inEffect ? undefined : DIM}>
            <div><PartyName id={r.ownerPartyId} name={nameFor(r.ownerPartyId, r.names)} /></div>
            <div><Party id={r.unitId} /></div>
            <div className="num">{r.weight}</div>
            <div>{word(CHOICE, r.choice)}{!r.inEffect && " · поправен"}</div>
            <div>{word(CHANNEL, r.channel)} · {r.sessionNo}</div>
            <div>{sofiaTime(r.castAt)} · <Party id={r.recordedBy} />{r.reverses && <> · поправя <Party id={r.reverses} />: {r.correction}</>}</div>
          </div>
        ))}
      </div>
      {open && (   // once closed, no vote is taken and no second close (PM-VOTE-014); who may do either is the API's (PM-SEC-001)
        <div className="co-card" style={{ marginTop: 12 }}>
          <PartyPicker id={`parties-vote-${item.id}`} entrance={entrance} role="OWN" myself={myself} />
          <VoteForm entrance={entrance} assembly={assembly} item={item.id} parties={`parties-vote-${item.id}`} mintedKey={randomUUID()} by={myself} />
          <CloseForm entrance={entrance} assembly={assembly} item={item.id} mintedKey={randomUUID()} eligible={item.absenteeEligible} units={book} unread={unread} />
        </div>
      )}
      {decision && !open && <Decided decision={decision} designation={(id) => book?.find((u) => u.id === id)?.designation} />}
      {expulsion && decision?.ok && <Expulsion expulsion={expulsion} entrance={entrance} assembly={assembly} decision={decision.data.id} />}
      {ballots && (   // Rule: PM-GA-017 — the ballots received after the sitting, as the API keeps them
        <div className="co-card" style={{ marginTop: 12 }}>
          <div style={HEADING}>Неприсъствени бюлетини — точка {item.ordinal}</div>
          {!ballots.ok && <div style={FAILED}>{unanswered(ballots.by, "неприсъствените бюлетини")}</div>}
          {ballots.ok && ballots.data.length === 0 && <div style={DIM}>Няма получени неприсъствени бюлетини.</div>}
          {ballots.ok && <ul>{ballots.data.map((b) => <li key={b.id}><Party id={b.ownerPartyId} /> · {ballotLine(b)}</li>)}</ul>}
        </div>
      )}
      {decision?.ok && decision.data.absenteeHeld && !decision.data.supersedes && (   // held at the sitting, not merged (PM-GA-017, PM-VOTE-013); the window and who may act are the API's
        <div className="co-card" style={{ marginTop: 12 }}>
          <PartyPicker id={`parties-ballot-${item.id}`} entrance={entrance} role="OWN" />
          <BallotForm entrance={entrance} assembly={assembly} item={item.id} parties={`parties-ballot-${item.id}`} mintedKey={randomUUID()} />
          <QesBallotForm entrance={entrance} assembly={assembly} item={item.id} parties={`parties-ballot-${item.id}`} />
          <MergeForm entrance={entrance} assembly={assembly} item={item.id} mintedKey={randomUUID()} />
        </div>
      )}
    </>
  );
}

/** A passed expulsion's execution: its steps and forms, or the refusal in place of them (WEB-99). */
// Rule: PM-DEBT-005
function Expulsion({ expulsion, entrance, assembly, decision }: { expulsion: Part<Schemas["ExpulsionView"]>; entrance: string; assembly: string; decision: string }) {
  if (!expulsion.ok) return <div className="as-note" style={FAILED}>{unanswered(expulsion.by, "изпълнението на изключването")}</div>;
  const { steps, warningOpen, filingOpen } = stepsOf(expulsion.data);
  return <ExpulsionForms entrance={entrance} assembly={assembly} decision={decision} steps={steps} warningOpen={warningOpen} filingOpen={filingOpen} mintedKey={randomUUID()} />;
}

/**
 * An item's decision as the API stored and derives it: the majority rule applied, its denominator and threshold, the
 * represented share, the tally on ideal parts and the result line to 2 decimals, as written by the API — the page
 * computes none of them — and the status on the API's legal today, PROVISIONAL or FINAL, with the last day of each
 * window. A decision merged with absentee ballots names the one it supersedes. A refusal stands in its place.
 */
// Rule: PM-VOTE-011
// Rule: PM-VOTE-012
// Rule: PM-VOTE-013
// Rule: PM-VOTE-016
// Rule: PM-GA-017
// Rule: PM-GA-023
// Rule: PM-FUND-006
// Rule: PM-DEBT-010
function Decided({ decision, designation }: { decision: Part<Schemas["DecisionView"]>; designation: (unitId: string) => string | undefined }) {
  if (!decision.ok) return <div className="as-note" style={FAILED}>{unanswered(decision.by, "решението по точката")}</div>;
  const d = decision.data;
  const outcome = OUTCOME[d.outcome] ?? { text: d.outcome, kind: "warn" as const };
  return (
    <>
      <div style={{ margin: "16px 0 0", display: "flex", alignItems: "center", gap: 10 }}>
        <span style={HEADING}>Решение</span>
        <span className={`badge ${outcome.kind}`}>{outcome.text}</span>
        <span className={`badge ${d.status === "FINAL" ? "calm" : "warn"}`}>{word(STANDING, d.status)}</span>
      </div>
      <div className="co-card as-facts" style={{ marginTop: 12 }}>
        <div className="mono" style={{ gridColumn: "1 / -1" }}>{d.result}</div>
        <div><span className="k">Мнозинство</span>{word(COMPARISON, d.comparison)} {d.thresholdPct}% {word(DENOMINATOR, d.denominator)} · <span className="mono">{d.majorityRuleId}</span></div>
        <div><span className="k">Представени</span><span className="num">{d.represented}%</span> · заседание {d.sessionNo}</div>
        <div><span className="k">За · против · възд.</span><span className="num">{d.tallyFor}% · {d.tallyAgainst}% · {d.tallyAbstain}%</span></div>
        <div><span className="k">Приключено</span>{sofiaTime(d.decidedAt)} · <Party id={d.closedBy} /></div>
        {d.absenteeHeld   // Rule: PM-GA-017
          ? <div><span className="k">Гласуване неприсъствено до</span>{date(d.absenteeCloses)}</div>
          : <div><span className="k">Неприсъствено гласуване</span>няма — събранието не е решило да се проведе</div>}
        <div><span className="k">Протокол обявен</span>{d.protocolPostedOn ? date(d.protocolPostedOn) : <span style={DIM}>не е обявен — срокът за обжалване не тече</span>}</div>
        {d.annulmentCloses && <div><span className="k">Обжалване до</span>{date(d.annulmentCloses)}</div>}
        {d.finalOn && <div><span className="k">Окончателно от</span>{date(d.finalOn)}</div>}
        {d.supersedes && <div><span className="k">Слято с неприсъствените</span>{d.mergedAt && sofiaTime(d.mergedAt)} · <Party id={d.mergedBy} /> · заменя <Party id={d.supersedes} /></div>}
        {d.spending && <div><span className="k">Разход от фонда</span>{spendingLine(d.spending)}</div>}   {/* Rule: PM-FUND-006 — the mark as stored */}
        {d.remission && <div><span className="k">Опрощава дълга на</span>{remissionMarkLine(d.remission, designation)}</div>}   {/* Rule: PM-DEBT-010 — the mark as stored */}
        <div><span className="k">Основание</span><span className="mono" title={d.basisHash}>{d.basisHash.slice(0, 12)}</span></div>
      </div>
    </>
  );
}
