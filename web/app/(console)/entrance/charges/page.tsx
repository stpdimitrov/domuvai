import type { Metadata } from "next";
import { supersededBasis } from "@/lib/bookRecords";
import Link from "next/link";
import { api, API_URL, type Schemas } from "@/lib/api/client";
import { entranceAt, eur, isPeriod, monthName, reach, shiftPeriod as shift, thisPeriod, type EntranceAt } from "@/lib/console";
import { unanswered, unansweredBy } from "@/lib/refusal";
import { groundWords, lineWords, missingReadingWords, multipleWords, runRequest } from "@/lib/basis";
import { idealSum, pctOf } from "@/lib/idealParts";
import IssueForm from "./IssueForm";
import { NONE_IN_FORCE, versionInForce } from "./version";
import NoEntrance from "@/app/(console)/NoEntrance";

export const metadata: Metadata = { title: "Начисления — Етаж" };

type UnitCharge = Schemas["UnitChargeResponse"];


type Loaded =
  | { kind: "ok"; entrance: Schemas["EntranceView"]; run: Schemas["ChargeRunResponse"]; units: Map<string, Schemas["UnitView"]>; owners: Map<string, string>; namesFailed?: string; version: Schemas["TariffVersionView"] }
  | { kind: "noversion"; entrance: Schemas["EntranceView"]; message: string }
  | Exclude<EntranceAt, { kind: "ok" }>
  | { kind: "refused"; entrance: Schemas["EntranceView"]; message: string; aboutMultiple: boolean };

/** One screen, one server-side aggregation (ADR-011): the run, joined to its units and owners. */
async function load(entranceId: string | undefined, period: string, legalDate: string): Promise<Loaded> {
  const at = await entranceAt(entranceId);
  if (at.kind !== "ok") return at;
  const { entrance } = at;
  // Rule: PM-FEE-012 — the run is billed on the version in force for the period; with none, nothing is previewed.
  const inForce = await versionInForce(entrance.id, period);
  if ("refused" in inForce) return { kind: "refused", entrance, message: inForce.refused, aboutMultiple: false };
  if ("none" in inForce) return { kind: "noversion", entrance, message: NONE_IN_FORCE(monthName(period)) };

  const path = { entranceId: entrance.id };
  const body = runRequest(period);   // no lines, no multiple: the API bills the version in force (PM-FEE-012, PM-FEE-010)
  const fetched = await reach(() => Promise.all([
    api.POST("/api/money/entrances/{entranceId}/charge-runs/preview", { params: { path }, body }),
    api.GET("/api/registry/entrances/{entranceId}/units", { params: { path } }),
    api.GET("/api/registry/entrances/{entranceId}/owners", { params: { path, query: { on: legalDate } } }),
  ]));
  if (!fetched) return { kind: "down" };
  const [run, units, owners] = fetched;
  if (!run.data) {
    const message = run.error?.error ?? `HTTP ${run.response.status}`;
    return { kind: "refused", entrance, message: unansweredBy(run, "изчислението"), aboutMultiple: message.includes("PM-FEE-010") };   // the API names the rule it refuses on
  }

  const names = new Map<string, string[]>();
  for (const o of owners.data ?? []) {
    if (o.titleRole === "OWN") names.set(o.unitId, [...(names.get(o.unitId) ?? []), o.partyName]);   // an owner, not a user
  }
  return {
    kind: "ok",
    entrance,
    run: run.data,
    units: new Map((units.data ?? []).map((u) => [u.id, u])),
    version: inForce.version,
    owners: new Map([...names].map(([unit, list]) => [unit, list.sort((a, b) => a.localeCompare(b, "bg")).join(", ")])),   // the API lists them in no fixed order
    // The amounts are money's and stay; what the registry did not give is said to be refused, never left as a dash.
    namesFailed: [
      !units.data && unansweredBy(units, "обектите на входа"),
      !owners.data && unansweredBy(owners, "собствениците на входа"),
    ].filter(Boolean).join(" ") || undefined,
  };
}

const stream = (c: UnitCharge, name: string) => c.lines.filter((l) => l.stream === name);
const sum = (lines: UnitCharge["lines"]) => lines.reduce((total, l) => total + l.amountMinor, 0);
const how = (lines: UnitCharge["lines"]) => lines.map((l) => l.derivation).join("\n");

const HEADERS: { label: string; num?: boolean; ink?: boolean }[] = [
  { label: "Обект" },
  { label: "Собственик" },
  { label: "Живущи", num: true },
  { label: "Освобождавания" },
  { label: "Коеф.", num: true },
  { label: "Ид. части", num: true },
  { label: "Управл.", num: true },
  { label: "Общи ч.", num: true },
  { label: "Асанс.", num: true },
  { label: "Фонд", num: true },
  { label: "Общо", num: true, ink: true },
];

const DIM = { color: "#6B6F6C" };

export default async function ChargesPage({ searchParams }: { searchParams: Promise<{ entrance?: string; period?: string }> }) {
  const query = await searchParams;
  const period = isPeriod(query.period) ? query.period : thisPeriod();
  const view = await load(query.entrance, period, `${period}-01`);
  const shown = view.kind === "ok" || view.kind === "refused" || view.kind === "noversion" ? view.entrance : undefined;
  const at = (p: string) => `?period=${p}${shown ? `&entrance=${shown.id}` : ""}`;

  return (
    <>
      <div className="topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href="/portfolio" className="crumb">Портфейл /</Link>
          <span className="entrance-pill">
            <span className="name">{shown ? shown.label : "—"}</span>
          </span>
          <span className="meta">
            Начисления · <span style={{ fontWeight: 500, color: "#17191A" }}>{monthName(period)}</span>
          </span>
          <span className="badge warn">Преглед</span>
        </div>
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <Link href={at(shift(period, -1))} className="chip">◀ {monthName(shift(period, -1)).split(" ")[0]}</Link>
          <Link href={at(shift(period, 1))} className="chip">{monthName(shift(period, 1)).split(" ")[0]} ▶</Link>
          {shown && <Link href={`/entrance/charges/tariff?entrance=${shown.id}`} className="chip">Тарифни версии</Link>}
        </div>
      </div>

      {view.kind !== "ok" ? (
        <div style={{ padding: "16px 24px" }}>
          <div style={{ background: "#FFFFFF", border: "1px solid #DEDDD9", padding: "16px 18px", font: "400 13px/1.6 'IBM Plex Sans'" }}>
            {view.kind === "down" && <>Бекендът не отговаря на <code>{API_URL}</code>. Стартирайте го (<code>app/</code>) и опреснете страницата.</>}
            {view.kind === "unlisted" && unanswered(view, "списъка на входовете")}
            {view.kind === "none" && <NoEntrance />}
            {view.kind === "unknown" && <>Входът <code>{view.id}</code> не е регистриран.</>}
            {view.kind === "noversion" && view.message}
            {view.kind === "refused" && (
              <>
                {view.message}
                {view.aboutMultiple && (
                  <div style={{ marginTop: 8, color: "#5C605E" }}>
                    Кратността за обект със стопанска или професионална дейност се записва за всеки такъв обект в тарифната версия, по решението на общото събрание (PM-FEE-010).{" "}
                    <Link href={`/entrance/charges/tariff?entrance=${view.entrance.id}`}>Запишете тарифна версия с кратностите</Link>.
                  </div>
                )}
              </>
            )}
          </div>
        </div>
      ) : (
        <Run view={view} period={period} />
      )}
    </>
  );
}

function Run({ view, period }: { view: Extract<Loaded, { kind: "ok" }>; period: string }) {
  const { run, units, owners, namesFailed, version } = view;
  // No ideal parts read (the units were refused): no sum of them either — a dash, never 0%.
  // The sum is exact (PM-ORG-002, ADR-006): the strings added as decimals, never as floats.
  const summed = units.size === 0 ? undefined : idealSum(run.charges.map((c) => units.get(c.unitId)?.idealParts ?? "0"));
  const idealTotal = summed === undefined ? "—" : pctOf(summed);
  const totals = ["MANAGEMENT", "MAINTENANCE", "REPAIR_FUND"].map((s) => run.charges.reduce((t, c) => t + sum(stream(c, s)), 0));

  return (
    <>
      <div style={{ padding: "16px 24px 0" }}>
        <div style={{ background: "#FFFFFF", border: "1px solid #DEDDD9", padding: "12px 16px", display: "flex", alignItems: "flex-start", justifyContent: "space-between", gap: 24 }}>
          <div style={{ minWidth: 0 }}>
            <div style={{ font: "500 10px/1 'IBM Plex Sans'", letterSpacing: ".14em", textTransform: "uppercase", color: "#6B6F6C" }}>
              Тарифа в сила <span className="tag-mini" style={{ marginLeft: 6, letterSpacing: 0, textTransform: "none" }}>от {version.validFrom}{version.validTo ? ` до ${version.validTo}` : ""}</span>
            </div>
            <div style={{ font: "400 12.5px/1.6 'IBM Plex Sans'", color: "#3D413E", marginTop: 6 }}>
              {[...version.lines.map(lineWords), ...version.consumption.map((m) => `${m.item} ${eur(m.priceMinor)}`)].join(" · ")}
            </div>
            <div style={{ font: "400 11.5px/1.5 'IBM Plex Mono', monospace", color: "#6B6F6C", marginTop: 4 }}>
              {groundWords(version).head} <code>{groundWords(version).ref}</code>{groundWords(version).hash && <> · хеш на договора <code>{groundWords(version).hash}</code></>} (PM-FEE-012). Сумите са на API и не се въвеждат тук.
            </div>
            {supersededBasis(version) && <div className="badge warn" style={{ marginTop: 4 }}>{supersededBasis(version)}</div>}   {/* Rule: PM-FEE-012 — the decision was corrected (FEE-14) */}
            <div style={{ font: "400 12.5px/1.6 'IBM Plex Sans'", color: "#3D413E", marginTop: 8 }}>
              {version.businessMultiples.length
                ? "Кратностите за стопанска или професионална дейност са от тарифата, по същото решение — в колона „Коеф.“ (PM-FEE-010)."
                : "Тарифата не определя кратност за стопанска или професионална дейност."}
            </div>
          </div>
          <div style={{ flex: "none", textAlign: "right" }}>
            <div style={{ font: "400 11.5px/1 'IBM Plex Sans'", color: "#6B6F6C" }}>Изчислено от API</div>
            <div style={{ font: "400 12.5px/1.6 'IBM Plex Mono', monospace" }}>{run.engineVersion}</div>
            <div style={{ font: "400 11.5px/1 'IBM Plex Sans'", color: "#6B6F6C", marginTop: 4 }}>закон {run.lawVersion} · към {run.legalDate}</div>
          </div>
        </div>
      </div>

      <div className="pf-card">
        <div className="ch-grid ch-head">
          {HEADERS.map((h) => (
            <div key={h.label} className={h.num ? "num" : ""} style={h.ink ? { color: "#17191A" } : undefined}>{h.label}</div>
          ))}
        </div>

        {missingReadingWords(run).map((w) => (
          <div key={w} className="ch-grid ch-row" role="alert"><div style={{ color: "#8E2318", gridColumn: "1 / -1" }}>{w}</div></div>
        ))}
        {namesFailed && (
          <div className="ch-grid ch-row"><div style={{ color: "#8E2318", gridColumn: "1 / -1" }}>{namesFailed} Сумите са от API.</div></div>
        )}
        {run.charges.map((c) => (
          <div key={c.unitId} className="ch-grid ch-row">
            <div style={{ fontWeight: 500 }}>{c.designation}</div>
            <div className="ellipsis">{owners.get(c.unitId) ?? "—"}</div>
            <div className="num">{c.persons.replace(".", ",")}</div>
            <div style={DIM}>—</div>
            <div className="num">{multipleWords(version, c.unitId, units.get(c.unitId))}</div>
            <div className="num">{units.has(c.unitId) ? pctOf(units.get(c.unitId)!.idealParts) : "—"}</div>
            {["MANAGEMENT", "MAINTENANCE"].map((s) => (
              <div key={s} className="num" title={how(stream(c, s))}>{eur(sum(stream(c, s)))}</div>
            ))}
            <div className="num" style={DIM}>—</div>
            <div className="num" title={how(stream(c, "REPAIR_FUND"))}>{eur(sum(stream(c, "REPAIR_FUND")))}</div>
            <div className="num" style={{ fontWeight: 500 }}>{eur(c.totalMinor)}</div>
          </div>
        ))}

        <div className="ch-grid ch-foot">
          <div>Общо</div>
          <div style={{ color: "#6B6F6C", fontWeight: 400 }}>{run.charges.length} обекта</div>
          <div className="num">{String(run.charges.reduce((t, c) => t + Math.round(Number(c.persons) * 1e6), 0) / 1e6).replace(".", ",")}</div>   {/* summed in millionths (PM-FEE-006) */}
          <div />
          <div />
          <div className="num">{idealTotal}</div>
          <div className="num">{eur(totals[0])}</div>
          <div className="num">{eur(totals[1])}</div>
          <div className="num" style={DIM}>—</div>
          <div className="num">{eur(totals[2])}</div>
          <div className="num">{eur(run.totalMinor)}</div>
        </div>
      </div>

      <div className="action-bar">
        <div>
          <div style={{ font: "400 12px/1.5 'IBM Plex Sans'", color: "#5C605E" }}>
            Изчислено от API: {run.charges.length} обекта · сумата на идеалните части е{" "}
            <span style={{ color: "#14584A", fontWeight: 500 }}>{idealTotal}</span> · посочете сума, за да видите как е изведена
          </div>
          <div style={{ font: "400 11.5px/1.4 'IBM Plex Mono', monospace", color: "#6B6F6C" }}>
            Преглед на тарифата в сила — нищо не е записано. Издаването е по-долу.
          </div>
        </div>
        <div style={{ display: "flex", alignItems: "center", gap: 18 }}>
          <div style={{ textAlign: "right" }}>
            <div style={{ font: "400 11px/1 'IBM Plex Sans'", letterSpacing: ".1em", textTransform: "uppercase", color: "#6B6F6C" }}>Общо за начисляване</div>
            <div style={{ font: "500 24px/1.2 'IBM Plex Sans'", fontVariantNumeric: "tabular-nums" }}>{eur(run.totalMinor)}</div>
          </div>
        </div>
      </div>

      <IssueForm entrance={view.entrance.id} period={period} />
    </>
  );
}
