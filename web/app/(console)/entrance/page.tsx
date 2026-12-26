import type { Metadata } from "next";
import Link from "next/link";
import { api, API_URL, type Schemas } from "@/lib/api/client";
import { STATE } from "@/lib/declaration";
import { entranceAt, eur, isProfessional, reach, type EntranceAt } from "@/lib/console";
import { unanswered, unansweredBy } from "@/lib/refusal";
import { standingNotice, type Notice } from "@/lib/houseRules";
import NoEntrance from "@/app/(console)/NoEntrance";
import PartyName from "@/app/(console)/PartyName";
import { countdowns, type Countdown } from "@/lib/electionCountdown";
import { managerRow, type ManagerRow } from "@/lib/managerRow";
import { catalogueNotice, rows, score, type CatalogueNotice, type Row } from "@/lib/legalHealth";
import { registrationBanner, type Banner } from "@/lib/pmRegistration";

export const metadata: Metadata = { title: "Вход — Етаж" };

type Entrance = Schemas["EntranceView"];
type Failed = { failed: string };
type HealthCard = { score: string; rows: Row[]; catalogue: CatalogueNotice };   // PM-LAW-006: the catalogue's sign-off state

type Loaded =
  | {
      kind: "ok";
      entrance: Entrance;
      units: Schemas["UnitView"][];
      overdue: Schemas["OverdueDeclaration"][] | Failed;
      fund: Schemas["FundView"] | null | Failed;                    // null: none registered
      operating: Schemas["OperatingAccountView"] | null | Failed;
      rules: Notice | null;                                          // null: the API says they are not missing
      register: Banner | null;                                       // PM-PMC-001: null — the firm's entry is valid, or no firm runs the entrance
      elections: Countdown[] | Failed;                               // PM-GOV-005: the board's mandates and when an election is due
      manager: ManagerRow | null | Failed;                           // PM-GOV-004: who manages, until when; null: nobody stands
      health: HealthCard | Failed;                                   // PM-SYS-008: the compliance module's six checks, as it counted them
    }
  | Exclude<EntranceAt, { kind: "ok" }>
  | { kind: "refused"; entrance: Entrance; message: string; rules: Notice | null; register: Banner | null };

const refusal = (r: { error?: { error?: string }; response: Response }) => r.error?.error ?? `HTTP ${r.response.status}`;
const failed = <T,>(value: T | Failed): value is Failed => value !== null && typeof value === "object" && "failed" in value;

/**
 * One screen, one server-side aggregation (ADR-011): the entrance, its units, who is past the deadline to declare
 * for the book (PM-BOOK-003 — the registry's list and its due dates, names only, PM-BOOK-011), and its two accounts
 * (PM-FUND-009) — whether its internal rules are missing today (PM-GOV-016), and when the board's election falls due
 * (PM-GOV-005 — the mandates read's `electionDueBy` and `daysLeft`, WEB-78), and its legal health (PM-SYS-008 — the
 * compliance module's six checks and "N of 6 met", WEB-88), and whether the firm running it has a valid entry in the register
 * of professional managers (PM-PMC-001 — the API's status, WEB-95; read only in a professional deployment, PM-PMC-014, WEB-101). Every date, amount and count is the API's.
 * The declarations, each account and the rules' standing fail alone; without the units there is no entrance to show.
 */
async function load(entranceId: string | undefined): Promise<Loaded> {
  const at = await entranceAt(entranceId);
  if (at.kind !== "ok") return at;
  const { entrance } = at;

  const path = { entranceId: entrance.id };
  const pro = await isProfessional();                                                                          // Rule: PM-PMC-014
  const [units, overdue, fund, operating, standing, mandates, health, entry] = await Promise.all([
    reach(() => api.GET("/api/registry/entrances/{entranceId}/units", { params: { path } })),
    reach(() => api.GET("/api/registry/entrances/{entranceId}/book/declarations/overdue", { params: { path } })),
    reach(() => api.GET("/api/money/entrances/{entranceId}/fund", { params: { path } })),
    reach(() => api.GET("/api/money/entrances/{entranceId}/operating-account", { params: { path } })),
    reach(() => api.GET("/api/identity/entrances/{entranceId}/internal-rules/standing", { params: { path } })),   // Rule: PM-GOV-016
    reach(() => api.GET("/api/identity/entrances/{entranceId}/mandates", { params: { path } })),               // Rule: PM-GOV-005, PM-GOV-004
    reach(() => api.GET("/api/compliance/entrances/{entranceId}/health", { params: { path } })),               // Rule: PM-SYS-008
    pro ? reach(() => api.GET("/api/identity/entrances/{entranceId}/mandates/pm-registration", { params: { path } })) : null,  // Rule: PM-PMC-001
  ]);
  if (!units) return { kind: "down" };
  const rules = standingNotice(standing);
  const register = pro ? registrationBanner(entry) : null;   // no company, no register entry (PM-PMC-014)
  if (!units.data) return { kind: "refused", entrance, message: unansweredBy(units, "обектите на входа"), rules, register };
  return {
    kind: "ok",
    rules,
    register,
    entrance,
    units: units.data,
    overdue: overdue?.data
      ?? { failed: unansweredBy(overdue, "просрочените декларации") },
    elections: mandates?.data ? countdowns(mandates.data) : { failed: unansweredBy(mandates, "мандатите на входа") },
    manager: mandates?.data ? managerRow(mandates.data) : { failed: unansweredBy(mandates, "мандатите на входа") },
    health: health?.data ? { score: score(health.data), rows: rows(health.data), catalogue: catalogueNotice(health.data.catalogue) } : { failed: unansweredBy(health, "правното здраве на входа") },
    // The API's 404 says which account the entrance does not have — a fact about it, said as one. Any other refusal,
    // another 404 among them, is shown as it came.
    fund: fund?.data
      ?? (fund?.response.status === 404 && refusal(fund).includes("PM-FUND-001") ? null
        : { failed: unansweredBy(fund, "фонда") }),
    operating: operating?.data
      ?? (operating?.response.status === 404 && refusal(operating).includes("no operating account") ? null
        : { failed: unansweredBy(operating, "оперативната сметка") }),
  };
}

// The registry keeps a unit's kind as text. The two the seed and the import write get a short word; any other is shown as it is.
const KIND: Record<string, string> = { APARTMENT: "жил.", SHOP: "търг." };
// Rule: PM-GOV-001
const FORM: Record<string, string> = { GA: "общо събрание", ASSOCIATION: "сдружение на собствениците", "GA+ASSOCIATION": "общо събрание и сдружение на собствениците", CLOSED_COMPLEX: "затворен комплекс" };
const ROLE: Record<string, string> = { OWN: "собственик", USR: "ползвател" };   // the registry's TitleRole

const count = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;
const today = () => new Intl.DateTimeFormat("en-CA", { timeZone: "Europe/Sofia" }).format(new Date());
const date = (iso: string) => iso.split("-").reverse().join(".");
const iban = (value: string) => value.replace(/\s+/g, "").replace(/(.{4})(?=.)/g, "$1 ");

/** The units by kind, counted by the word shown — most numerous first. */
const kinds = (units: Schemas["UnitView"][]) => {
  const by = new Map<string, number>();
  for (const u of units) {
    const word = KIND[u.unitType] ?? u.unitType.toLowerCase();
    by.set(word, (by.get(word) ?? 0) + 1);
  }
  return [...by].sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0], "bg")).map(([word, n]) => `${n} ${word}`).join(" / ");
};

const DIM = { color: "#6B6F6C" };
const FAILED = { color: "#8E2318" };
const NOTE = { font: "400 11px/1.5 'IBM Plex Sans'", color: "#6B6F6C", marginTop: 4 };

export default async function EntrancePage({ searchParams }: { searchParams: Promise<{ entrance?: string | string[] }> }) {
  const query = await searchParams;
  const view = await load(typeof query.entrance === "string" ? query.entrance : undefined);
  const entrance = view.kind === "ok" || view.kind === "refused" ? view.entrance : undefined;
  const late = view.kind === "ok" && !failed(view.overdue) ? view.overdue.length : 0;
  const q = entrance ? `?entrance=${entrance.id}` : "";

  // The design's tabs: the ones with a screen behind them are links, and carry the entrance.
  const tabs: { label: string; href?: string }[] = [
    { label: "Календар", href: `/entrance${q}` },
    { label: "Обекти" },
    { label: "Начисления", href: `/entrance/charges${q}` },
    { label: "Каса и фонд", href: `/entrance/fund${q}` },
    { label: "Събрания", href: `/entrance/assembly${q}` },
    { label: "Задължения", href: "/debts" },
    { label: "Документи" },
  ];

  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          {entrance && <span className="entrance-pill"><span className="name">{entrance.label}</span></span>}
          {view.kind === "ok" && <span className="meta">{count(view.units.length, "обект", "обекта")}</span>}
        </div>
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          {late > 0 && <span className="pill-badge">{count(late, "просрочена декларация", "просрочени декларации")}</span>}
          <span className="today">{date(today())}</span>
        </div>
      </div>

      <div className="tabbar">
        {tabs.map((t, i) =>
          t.href ? (
            <Link key={t.label} href={t.href} className={`tab${i === 0 ? " active" : ""}`} style={{ textDecoration: "none" }}>{t.label}</Link>
          ) : (
            <span key={t.label} className="tab" title="Още не се води в системата." style={{ opacity: 0.45, cursor: "not-allowed" }}>{t.label}</span>
          ),
        )}
      </div>

      {(view.kind === "ok" || view.kind === "refused") && view.rules && <RulesNotice notice={view.rules} q={q} />}
      {(view.kind === "ok" || view.kind === "refused") && view.register && <RegisterBanner banner={view.register} q={q} />}

      {view.kind !== "ok" ? (
        <div style={{ padding: "16px 24px" }}>
          <div style={{ background: "#FFFFFF", border: "1px solid #DEDDD9", padding: "16px 18px", font: "400 13px/1.6 'IBM Plex Sans'" }}>
            {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>. Стартирайте го (<code>app/</code>) и опреснете страницата.</>}
            {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
            {view.kind === "none" && <NoEntrance />}
            {view.kind === "unknown" && <>Вход <code>{view.id}</code> не е регистриран. <Link href="/portfolio">Към портфейла</Link></>}
            {view.kind === "refused" && view.message}
          </div>
        </div>
      ) : (
        <Body view={view} q={q} />
      )}
    </>
  );
}

// Rule: PM-GOV-016, PM-SEC-001
function RulesNotice({ notice, q }: { notice: Notice; q: string }) {
  return (
    <div style={{ padding: "12px 24px 0" }}>
      <div role="status" style={{ background: "#FFFFFF", border: "1px solid #DEDDD9", borderLeft: "3px solid #A32B23", padding: "10px 14px", font: "400 13px/1.5 'IBM Plex Sans'" }}>
        {"failed" in notice ? (
          <span style={FAILED}>{notice.failed}</span>
        ) : (
          <>
            <span style={{ ...FAILED, fontWeight: 500 }}>Липсва действащ правилник за вътрешния ред</span> · {notice.missing} ·{" "}
            <Link href={`/entrance/internal-rules${q}`}>Към правилника</Link>
          </>
        )}
      </div>
    </div>
  );
}

/** The firm running the entrance has no valid entry in the register of professional managers: said as the API says it, with the way to record one. */
// Rule: PM-PMC-001, PM-SEC-001
function RegisterBanner({ banner, q }: { banner: Banner; q: string }) {
  return (
    <div style={{ padding: "12px 24px 0" }}>
      <div role="alert" style={{ background: "#FFFFFF", border: "1px solid #DEDDD9", borderLeft: "3px solid #A32B23", padding: "10px 14px", font: "400 13px/1.5 'IBM Plex Sans'" }}>
        {"failed" in banner ? (
          <span style={FAILED}>{banner.failed}</span>
        ) : (
          <>
            <span style={{ ...FAILED, fontWeight: 500 }}>
              {"missing" in banner
                ? "Професионалният управител няма вписване в регистъра на ЕИСЕС"
                : `Вписването на професионалния управител в регистъра на ЕИСЕС (№ ${banner.expired.registerNo}) е изтекло — валидно беше до ${date(banner.expired.validUntil)} включително`}
            </span>{" "}
            · чл. 47а ЗУЕС · PM-PMC-001 · <Link href={`/entrance/mandates${q}`}>Впишете номера и срока</Link>
          </>
        )}
      </div>
    </div>
  );
}

function Body({ view, q }: { view: Extract<Loaded, { kind: "ok" }>; q: string }) {
  const { entrance, units, overdue, fund, operating, elections, manager, health } = view;
  return (
    <div className="entrance-body">
      <div className="panel-card">
        <div className="panel-head">
          <span className="panel-title">Статутен календар</span>
          <span style={{ font: "400 11.5px/1 'IBM Plex Mono', monospace", color: "#6B6F6C" }}>само декларациите за книгата</span>
        </div>

        <div className="panel-scroll">
          {failed(overdue) ? (
            <div style={{ ...FAILED, font: "400 13px/1.5 'IBM Plex Sans'" }}>{overdue.failed}</div>
          ) : (
            <>
              <div className="cal-group" style={{ color: overdue.length > 0 ? "#8E2318" : "#6B6F6C", padding: "0 0 9px" }}>
                Просрочени декларации · {overdue.length}
              </div>
              {overdue.length === 0 && (
                <div style={{ ...DIM, font: "400 13px/1.5 'IBM Plex Sans'", paddingBottom: 10 }}>Няма просрочена декларация за книгата на собствениците.</div>
              )}
              {overdue.map((d, i) => (
                <div className="cal-item" key={`${d.unitId}-${d.partyName}-${d.titleRole}-${d.acquiredOn}-${i}`}>
                  <div className="cal-date" style={{ color: "#8E2318" }} title="срокът за подаване, както го води регистърът">{date(d.dueOn)}</div>
                  <div className="cal-rail">
                    <span className="cal-dot" style={{ background: "#A32B23" }} />
                    {i < overdue.length - 1 && <span className="cal-line" />}
                  </div>
                  <div>
                    <div className="cal-title">Декларация за вписване в книгата — {d.designation}</div>
                    <div className="cal-law">чл. 7, ал. 3 ЗУЕС · {ROLE[d.titleRole] ?? d.titleRole.toLowerCase()} от {date(d.acquiredOn)}
                      {/* Rule: PM-BOOK-009 — filed online, still owed until the manager answers: the API's flag */}
                      {d.pending && <> · <span className="badge calm">{STATE.PENDING}</span></>}
                    </div>
                  </div>
                  <div className="cal-side">
                    <span className="badge crit">Просрочена</span>
                    <span className="cal-note">{d.partyName}</span>
                  </div>
                </div>
              ))}
            </>
          )}
          <div className="rule" />
          <Elections elections={elections} q={q} />
          <div className="rule" />
          <div style={{ ...DIM, font: "400 12px/1.5 'IBM Plex Sans'", paddingTop: 12 }}>
            Останалите срокове по ЗУЕС — отчети, покани, проверки — още не се водят в системата.
          </div>
        </div>
      </div>

      <div className="entrance-aside">
        <div className="kv-card">
          <div className="kv-head">Дело на входа</div>
          <div className="kv-body">
            <div className="kv-row"><span>Обекти</span><span className="v">{units.length}{units.length > 0 && ` · ${kinds(units)}`}</span></div>
            <div className="kv-row"><span>Форма на управление</span><span className="v" style={{ fontVariantNumeric: "normal" }}>{FORM[entrance.managementForm] ?? entrance.managementForm}</span></div>
            <ManagerRows manager={manager} />
            <div className="kv-row"><span>Последно ОС</span><span className="v" style={DIM}>—</span></div>
            <div className="kv-row">
              <span>Книга на собствениците</span>
              {failed(overdue) ? <span style={FAILED}>не е прочетена</span>
                : overdue.length > 0 ? <span style={{ color: "#8E2318", fontWeight: 500 }}>{count(overdue.length, "просрочена декларация", "просрочени декларации")}</span>
                  : <span>без просрочени декларации</span>}
            </div>
          </div>
        </div>

        <Health health={health} />

        <div className="kv-card">
          <div className="kv-head">Сметки на входа</div>
          <div style={{ padding: "12px 14px" }}>
            <div className="acct-label">Оперативна сметка</div>
            {failed(operating) ? <div style={{ ...NOTE, ...FAILED }}>{operating.failed}</div>
              : operating === null ? <div style={NOTE}>Входът няма оперативна сметка в регистъра.</div>
                : (
                  <>
                    <div className="iban">{iban(operating.iban)}</div>
                    <div className="acct-amt">{eur(operating.balanceMinor)}</div>
                    <div style={NOTE}>
                      {operating.outflowsRecorded
                        ? "Салдо по сметката."
                        : "Постъпления по сметката — не салдото в банката: разходите от нея още не се водят."}
                    </div>
                  </>
                )}
            <div className="rule" style={{ margin: "10px 0" }} />
            <div className="acct-label">Фонд „Ремонт и обновяване“</div>
            {failed(fund) ? <div style={{ ...NOTE, ...FAILED }}>{fund.failed}</div>
              : fund === null ? <div style={NOTE}>Входът няма сметка на фонда в регистъра.</div>
                : (
                  <>
                    <div className="iban">{iban(fund.iban)}</div>
                    <div className="acct-amt">{eur(fund.balanceMinor)}</div>
                    <div style={NOTE}>Разполагаемо {eur(fund.availableMinor)} — {eur(fund.committedMinor)} поети, неплатени</div>
                  </>
                )}
            <Link href={`/entrance/fund${q}`} className="btn-solid" style={{ marginTop: 10 }}>Отвори касата и фонда</Link>
          </div>
        </div>

        <div className="kv-card">
          <div className="kv-head">Следващо събрание</div>
          <div style={{ padding: "12px 14px" }}>
            {/* the api lists no assemblies of an entrance, so there is no "next" to name here — only the way there */}
            <div style={{ ...DIM, font: "400 13px/1.45 'IBM Plex Sans'" }}>Системата още не изрежда събранията на входа.</div>
            <Link href={`/entrance/assembly${q}`} className="btn-solid" style={{ marginTop: 10 }}>Общи събрания</Link>
          </div>
        </div>
      </div>
    </div>
  );
}

/**
 * Rule: PM-GOV-004 — the rows "Управител" and "Мандат до" (WEB-81), from the mandates read the countdown makes: the
 * standing manager or the board's chair by name, the day the mandate runs to, and — where the API says it stands past its
 * term — that it is held until an election. Nothing standing says "—"; a failed read says so, as the countdown does.
 */
// Rule: PM-GOV-004
function ManagerRows({ manager }: { manager: ManagerRow | null | Failed }) {
  if (failed(manager)) return <div className="kv-row"><span>Управител</span><span style={FAILED}>не е прочетен</span></div>;
  return (
    <>
      <div className="kv-row"><span>Управител</span>{manager ? <span className="v" style={{ fontVariantNumeric: "normal" }}>{manager.who}</span> : <span className="v" style={DIM}>—</span>}</div>
      <div className="kv-row">
        <span>Мандат до</span>
        {manager?.until ? (
          <span className="v">{date(manager.until)}{manager.acting && <span style={FAILED}> · {manager.acting}</span>}</span>
        ) : <span className="v" style={DIM}>—</span>}
      </div>
    </>
  );
}

/**
 * The election countdown (WEB-78): each manager's and board member's mandate the API gave an election due day, the day and
 * the words for the API's daysLeft. The read fails alone; no mandate of the board is said as such.
 */
// Rule: PM-GOV-005
function Elections({ elections, q }: { elections: Countdown[] | Failed; q: string }) {
  return (
    <div style={{ paddingTop: 12 }}>
      <div className="cal-group" style={{ color: "#6B6F6C", padding: "0 0 9px" }}>Избор на управа</div>
      {failed(elections) ? (
        <div style={{ ...FAILED, font: "400 13px/1.5 'IBM Plex Sans'" }}>{elections.failed}</div>
      ) : elections.length === 0 ? (
        <div style={{ ...DIM, font: "400 13px/1.5 'IBM Plex Sans'", paddingBottom: 10 }}>Няма мандат на управител или член на УС в сила днес. <Link href={`/entrance/mandates${q}`}>Мандати</Link></div>
      ) : (
        elections.map((e) => (
          <div className="cal-item" key={e.mandateId}>
            <div className="cal-date" style={e.overdue ? { color: "#8E2318" } : undefined} title="изборът — до деня, в който мандатът изтича, както го дава системата">{date(e.dueBy)}</div>
            <div className="cal-rail"><span className="cal-dot" style={{ background: e.overdue ? "#A32B23" : "#6B6F6C" }} /></div>
            <div>
              <div className="cal-title">Избор на нова управа — {e.office}</div>
              <div className="cal-law">чл. 21 ЗУЕС · <PartyName id={e.partyId} name={e.partyName} /></div>
            </div>
            <div className="cal-side">
              <span className={e.overdue ? "badge crit" : "badge calm"}>{e.words}</span>
            </div>
          </div>
        ))
      )}
    </div>
  );
}

/**
 * The legal health card (WEB-88): the API's "N of 6 met" and each check with its state, reason and rule. The web
 * counts nothing; an UNKNOWN check reads as unknown, never as met. The read fails alone.
 */
// Rule: PM-SYS-008, PM-LAW-006
function Health({ health }: { health: HealthCard | Failed }) {
  return (
    <div className="kv-card">
      <div className="kv-head">Правно здраве</div>
      <div style={{ padding: "12px 14px" }}>
        {failed(health) ? <div style={{ ...NOTE, ...FAILED }}>{health.failed}</div> : (
          <>
            <div className="acct-amt" style={{ fontVariantNumeric: "normal" }}>{health.score}</div>
            {health.rows.map((r) => (
              <div key={r.key} style={{ marginTop: 10 }}>
                <div style={{ display: "flex", justifyContent: "space-between", gap: 8, font: "400 13px/1.4 'IBM Plex Sans'" }}>
                  <span>{r.label}</span>
                  <span className={`badge ${r.tone}`}>{r.state}</span>
                </div>
                <div style={NOTE}>{r.reason} · {r.rule}</div>
              </div>
            ))}
            {health.catalogue.warn
              ? <div role="alert" style={{ ...NOTE, ...FAILED, marginTop: 12, borderLeft: "3px solid #A32B23", paddingLeft: 8 }}>{health.catalogue.text} · PM-LAW-006</div>
              : <div style={{ ...NOTE, marginTop: 12 }}>{health.catalogue.text} · PM-LAW-006</div>}
          </>
        )}
      </div>
    </div>
  );
}
