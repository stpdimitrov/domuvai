import { randomUUID } from "node:crypto";
import type { Metadata } from "next";
import Link from "next/link";
import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { entranceAt, isProfessional, reach } from "@/lib/console";
import { deadlineOf, stepOf, STEPS, type StepId, type Wizard } from "@/lib/gaWizard";
import { nameFor } from "@/lib/partyName";
import { postingRead } from "@/lib/protocol";
import { refused, unanswered } from "@/lib/refusal";
import { sofiaTime } from "@/lib/sofia";
import NoEntrance from "@/app/(console)/NoEntrance";
import PartyName from "@/app/(console)/PartyName";
import PartyPicker from "../../PartyPicker";
import AgendaForm from "../AgendaForm";
import AttendanceForm from "../AttendanceForm";
import CloseForm from "../CloseForm";
import ConveneForm from "../ConveneForm";
import NoticeForm from "../NoticeForm";
import ProtocolForm from "../ProtocolForm";
import ProxyForm from "../ProxyForm";
import SittingForm from "../SittingForm";
import VerifyForm from "../VerifyForm";
import VoteForm from "../VoteForm";

export const metadata: Metadata = { title: "Водач за общо събрание — Етаж" };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const STATUS: Record<string, string> = { DRAFT: "чернова", NOTICED: "обявено", OPEN: "открито" };
const CHOICE: Record<string, string> = { FOR: "за", AGAINST: "против", ABSTAIN: "въздържал се" };
const date = (iso: string) => iso.split("-").reverse().join(".");
const DIM = { color: "#6B6F6C" };
const FAILED = { color: "#8E2318" };
const HEADING = { font: "500 10px/1 'IBM Plex Sans'", letterSpacing: ".14em", textTransform: "uppercase" as const, color: "#6B6F6C", margin: "20px 0 0" };
const failed = (answer: Parameters<typeof refused>[0] | null, what: string) => <div className="as-note" style={FAILED}>{unanswered(answer ? refused(answer) : null, what)}</div>;

type Query = { entrance?: string | string[]; assembly?: string | string[] };

/**
 * One assembly, one step at a time (Rule: PM-PMC-015), for an owner-manager who has not read the statute. The step is
 * read off the API's answers (`lib/gaWizard`), every act is the assembly screen's own form and server action, and every
 * refusal, deadline and majority is the API's. A professional deployment has the assembly screen only.
 */
// Rule: PM-PMC-015
export default async function WizardPage({ searchParams }: { searchParams: Promise<Query> }) {
  if (await isProfessional()) redirect("/entrance/assembly");
  const query = await searchParams;
  const at = await entranceAt(typeof query.entrance === "string" ? query.entrance : undefined);
  if (at.kind !== "ok") {
    return (
      <div className="as-note" style={{ padding: "16px 24px" }}>
        {at.kind === "none" ? <NoEntrance /> : <Link href="/entrance/assembly">Входът не може да бъде прочетен — към общите събрания</Link>}
      </div>
    );
  }
  const entrance = at.entrance.id;
  const asked = typeof query.assembly === "string" && UUID.test(query.assembly) ? query.assembly : undefined;
  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href={`/entrance/assembly?entrance=${entrance}${asked ? `&assembly=${asked}` : ""}`} className="crumb">Общи събрания /</Link>
          <span className="entrance-pill"><span className="name">{at.entrance.label}</span></span>
          <span className="meta">Водач</span>
        </div>
      </div>
      <div style={{ padding: "0 24px 24px" }}>
        {asked ? <Guided entrance={entrance} assembly={asked} /> : <Start entrance={entrance} />}
      </div>
    </>
  );
}

/** The steps, the one at hand marked, with what to do now and the deadline the API reports for it. */
function Progress({ wizard }: { wizard: Wizard }) {
  const step = stepOf(wizard), now = STEPS.findIndex((s) => s.id === step);
  const deadline = deadlineOf(wizard, date, sofiaTime);
  return (
    <>
      <ol style={{ display: "flex", flexWrap: "wrap", gap: "6px 22px", margin: "20px 0 0", paddingLeft: 18 }}>
        {STEPS.map((s, n) => (
          <li key={s.id} aria-current={n === now ? "step" : undefined} style={n === now ? { fontWeight: 600 } : DIM}>{n < now ? "✓ " : ""}{s.title}</li>
        ))}
      </ol>
      <div className="co-card" style={{ marginTop: 12 }}>
        <div><b>Сега: {STEPS[now].title}.</b> {STEPS[now].next}</div>
        {deadline && <div style={{ color: "#7A5210", marginTop: 6 }}>{deadline}</div>}
      </div>
    </>
  );
}

/** No assembly yet: one already convened is continued, or a new one is convened. */
async function Start({ entrance }: { entrance: string }) {
  const listed = await reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies", { params: { path: { entranceId: entrance } } }));
  return (
    <>
      <Progress wizard={{}} />
      <div style={HEADING}>Продължете свикано събрание</div>
      {!listed?.data && failed(listed, "събранията на входа")}
      {listed?.data?.length === 0 && <div className="as-note" style={DIM}>Още няма свикано събрание.</div>}
      {listed?.data?.map((a) => (
        <div key={a.id} className="as-note">
          <Link href={`/entrance/assembly/wizard?entrance=${entrance}&assembly=${a.id}`}>{sofiaTime(a.scheduledAt)}</Link> · {STATUS[a.status] ?? a.status}
        </div>
      ))}
      <div style={HEADING}>Или свикайте ново</div>
      <div className="co-card" style={{ marginTop: 12 }}><ConveneForm entrance={entrance} /></div>
    </>
  );
}

async function Guided({ entrance, assembly }: { entrance: string; assembly: string }) {
  const path = { entranceId: entrance, assemblyId: assembly };
  const of = { params: { path } };
  const read = await reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}", of));
  if (!read?.data) return failed(read, "събранието");
  const a = read.data;
  const open = a.status === "OPEN";
  const items = [...a.agenda].sort((x, y) => x.ordinal - y.ordinal);
  const [votes, quorum, attendance, decisions, posting, units, me] = await Promise.all([
    Promise.all((open ? items : []).map((i) =>
      reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/votes", { params: { path: { ...path, itemId: i.id } } })))),
    reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/quorum", of)),
    reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/attendance", of)),
    Promise.all((open ? items : []).map((i) =>
      reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/decision", { params: { path: { ...path, itemId: i.id } } })))),
    open ? reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/protocol-posting", of)) : null,
    open ? reach(() => api.GET("/api/registry/entrances/{entranceId}/units", { params: { path: { entranceId: entrance } } })) : null,
    reach(() => api.GET("/api/identity/me")),
  ]);
  const protocol = postingRead(posting?.data ? { ok: true, data: posting.data } : { ok: false, by: posting ? refused(posting) : null });
  const wizard: Wizard = {
    assembly: a,
    quorum: quorum?.data,
    closed: items.filter((_, n) => decisions[n]?.data).map((i) => i.id),   // an item whose read failed counts as not closed
    posted: protocol.posted,
  };
  const step: StepId = stepOf(wizard);
  const myself = me?.data?.partyId;
  const book = units?.data?.map((u) => ({ id: u.id, designation: u.designation })) ?? null;
  const unread = units?.data ? undefined : "Обектите на входа не са прочетени — обектът за опрощаване се посочва с идентификатора му.";
  const full = `/entrance/assembly?entrance=${entrance}&assembly=${assembly}`;
  return (
    <>
      <Progress wizard={wizard} />
      <div className="as-note">
        {sofiaTime(a.scheduledAt)} · {a.place} · <Link href={full}>всички подробности и други действия</Link>
      </div>

      {(step === "agenda" || step === "notice" || step === "sitting") && (
        <>
          <div style={HEADING}>Точки в дневния ред</div>
          {items.length === 0 && <div className="as-note" style={DIM}>Дневният ред е празен.</div>}
          <ol>{items.map((i) => <li key={i.id}>{i.text}{i.templateRef && <span style={DIM}> · добавена от шаблона на системата</span>}</li>)}</ol>
        </>
      )}
      {(step === "agenda" || step === "notice") && (
        <div className="co-card" style={{ marginTop: 12 }}>
          <PartyPicker id="parties-respondent" entrance={entrance} />
          <AgendaForm entrance={entrance} assembly={assembly} parties="parties-respondent" />
        </div>
      )}
      {step === "notice" && (
        <>
          <div style={HEADING}>Обявяване на поканата</div>
          <div className="as-note"><Link href={`/entrance/assembly/papers?entrance=${entrance}&assembly=${assembly}`}>Разпечатайте готовата покана</Link></div>
          <div className="co-card" style={{ marginTop: 12 }}>
            <PartyPicker id="parties-notice" entrance={entrance} role="OWN" dayField="postedAt" />
            <NoticeForm entrance={entrance} assembly={assembly} parties="parties-notice" />
          </div>
        </>
      )}

      {step === "sitting" && (
        <>
          <div style={HEADING}>Пълномощни</div>
          <div className="co-card" style={{ marginTop: 12 }}>
            <PartyPicker id="parties-proxy" entrance={entrance} />
            <ProxyForm entrance={entrance} assembly={assembly} parties="parties-proxy" mintedKey={randomUUID()} />
          </div>
          <div style={HEADING}>Присъстващи</div>
          {!attendance?.data && failed(attendance, "присъствения списък")}
          {attendance?.data?.map((l) => (
            <div key={l.id} className="as-note">
              <PartyName id={l.attendeePartyId} name={nameFor(l.attendeePartyId, l.names)} />{!l.counted && <span style={DIM}> · не се брои</span>}
              {l.channel === "VIDEO" && !l.identityVerified && <VerifyForm entrance={entrance} assembly={assembly} attendance={l.id} />}
            </div>
          ))}
          <div className="co-card" style={{ marginTop: 12 }}>
            <PartyPicker id="parties-attendance" entrance={entrance} myself={myself} />
            <AttendanceForm entrance={entrance} assembly={assembly} mode={a.mode} parties="parties-attendance" mintedKey={randomUUID()} />
          </div>
          <div style={HEADING}>Кворум</div>
          {!quorum?.data && failed(quorum, "кворума")}
          {quorum?.data && (
            <div className="as-note">
              Присъстват <b>{quorum.data.representedPct}%</b> от идеалните части; нужни са <b>{quorum.data.thresholdPct}%</b> — {quorum.data.met ? "има кворум" : "няма кворум"}.
              {quorum.data.cannotWeigh.map((why) => <div key={why} style={FAILED}>Не може да се претегли: {why}</div>)}
            </div>
          )}
          <div className="co-card" style={{ marginTop: 12 }}><SittingForm entrance={entrance} assembly={assembly} at={quorum?.data} /></div>
        </>
      )}

      {step === "votes" && items.map((i, n) => {
        const decision = decisions[n];
        return (
          <div key={i.id}>
            <div style={HEADING}>Точка {i.ordinal}: {i.text}</div>
            {decision?.data ? <div className="as-note">Приключена: {decision.data.result}</div>
              : decision?.response.status !== 404 ? failed(decision ?? null, "решението по точката")
              : (
                <div className="co-card" style={{ marginTop: 12 }}>
                  {!votes[n]?.data && failed(votes[n], "гласовете по точката")}
                  {votes[n]?.data?.filter((r) => r.inEffect).map((r) => (
                    <div key={r.id}><PartyName id={r.ownerPartyId} name={nameFor(r.ownerPartyId, r.names)} /> — {CHOICE[r.choice] ?? r.choice}</div>
                  ))}
                  <PartyPicker id={`parties-vote-${i.id}`} entrance={entrance} role="OWN" myself={myself} />
                  <VoteForm entrance={entrance} assembly={assembly} item={i.id} parties={`parties-vote-${i.id}`} mintedKey={randomUUID()} by={myself} />
                  <CloseForm entrance={entrance} assembly={assembly} item={i.id} mintedKey={randomUUID()} eligible={i.absenteeEligible} units={book} unread={unread} />
                </div>
              )}
          </div>
        );
      })}

      {(step === "protocol" || step === "done") && (
        <>
          <div style={HEADING}>Протокол</div>
          <div className="as-note"><Link href={`/entrance/assembly/minutes?entrance=${entrance}&assembly=${assembly}`}>Отворете протокола</Link></div>
          {decisions.map((d, n) => d?.data?.absenteeHeld && !d.data.supersedes && (   // Rule: PM-GA-017 — the window is the API's; ballots and merge are the full screen's
            <div key={items[n].id} className="as-note">
              Точка {items[n].ordinal}: неприсъствено гласуване до {date(d.data.absenteeCloses)} — <Link href={full}>впишете бюлетините и ги слейте</Link>.
            </div>
          ))}
          {protocol.failed && <div className="as-note" style={FAILED}>{protocol.failed}</div>}
          <ProtocolForm entrance={entrance} assembly={assembly} mintedKey={randomUUID()} read={protocol.posted} open={protocol.open} />
        </>
      )}
    </>
  );
}
