import type { Metadata } from "next";
import { api } from "@/lib/api/client";
import { ASSET, FEATURE, KIND, LAPSE, OUTCOME, PRESENT, TASK } from "@/lib/assets";
import { entranceAt, reach } from "@/lib/console";
import { options } from "@/lib/maintenance";
import { dayOf } from "@/lib/registers";
import { unansweredBy } from "@/lib/refusal";
import { ActForm } from "@/app/(console)/ActForm";
import { certificateFields } from "../certificates";
import EntranceShell, { CARD, NOTE } from "../EntranceShell";
import { recordContract, recordInspection, recordProfile, register } from "./actions";

export const metadata: Metadata = { title: "Съоръжения и проверки — Етаж" };

/** The entrance's asset register: contracts, inspections, next due and whether each is compliant, and why not (WEB-117). */
// Rule: PM-MNT-006, PM-MNT-007, PM-MNT-009, PM-MNT-010
export default async function AssetsPage({ searchParams }: { searchParams: Promise<{ entrance?: string; done?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const entranceId = view.kind === "ok" ? view.entrance.id : "";
  const [read, certificate] = view.kind === "ok"
    ? await Promise.all([
        reach(() => api.GET("/api/maintenance/entrances/{entranceId}/assets", { params: { path: { entranceId } } })),
        certificateFields(entranceId),
      ])
    : [null, null];
  return (
    <EntranceShell view={view} title="Съоръжения и проверки" done={asked.done}>
      {!read?.data && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(read, "регистъра на съоръженията")}</div>}
      {/* Rule: PM-MNT-010 — the profile as last recorded and what it states present but the register lacks: both the API's */}
      {read?.data && (
        <section className="co-card as-facts" style={CARD} aria-label="Профил на сградата">
          <div className="acct-title">Профил на сградата</div>
          {read.data.profile ? (
            Object.entries(FEATURE).map(([name, label]) => (
              <div key={name}><span className="k">{label}</span>{PRESENT[read.data.profile?.[name as keyof typeof FEATURE] ? "yes" : "no"]}</div>
            ))
          ) : <div>Не е вписан: детска площадка, зелена площ и паркинг не могат да се впишат, докато не бъде.</div>}
          {read.data.missingAssets.length > 0 && (
            <div className="as-refused" role="alert">Налични, но невписани в регистъра: {read.data.missingAssets.map((t) => ASSET[t]).join(", ")}</div>
          )}
          <ActForm act={recordProfile} hidden={{ entrance: entranceId }} title="Впиши профила" button="Впиши профила"
            hint="Последният вписан профил е в сила. Вече вписаните съоръжения остават."
            fields={Object.entries(FEATURE).map(([name, label]) => ({ name, label, options: options(PRESENT) }))} />
        </section>
      )}
      {read?.data?.assets.length === 0 && <div style={NOTE}>Няма вписани съоръжения.</div>}
      {certificate?.refused && <div className="as-refused" role="alert" style={CARD}>{certificate.refused}</div>}
      {read?.data?.assets.map(({ asset, compliant, lapses, nextDueOn }) => {
        const hidden = { entrance: entranceId, asset: asset.assetId };
        return (
          <section key={asset.assetId} className="co-card as-facts" style={CARD}>
            <div className="acct-title">{ASSET[asset.type]} — {asset.description}</div>
            <div><span className="k">Състояние</span><span className={`badge ${compliant ? "calm" : "crit"}`}>{compliant ? "съответства" : "не съответства"}</span>
              {lapses.length > 0 && <> {lapses.map((l) => LAPSE[l as keyof typeof LAPSE] ?? l).join("; ")}</>}</div>
            <div><span className="k">Следваща проверка</span>{nextDueOn ? dayOf(nextDueOn) : "няма определена"}</div>
            {asset.contracts.map((c) => (
              <div key={c.contractId}><span className="k">Договор</span>{c.contractor}{c.licenceRef ? `, лиценз ${c.licenceRef}` : ""}, от {dayOf(c.validFrom)}{c.validUntil ? ` до ${dayOf(c.validUntil)}` : ""}</div>
            ))}
            <ul>{asset.inspections.map((i) => (
              <li key={i.inspectionId}>{dayOf(i.inspectedOn)} — {i.kind === "CHECK" ? `${KIND.CHECK}, ` : ""}{i.inspector}, {OUTCOME[i.outcome]}; следваща до {dayOf(i.nextDueOn)}; удостоверение {i.documentId.slice(0, 8)}{i.owner === "BM" ? "; отговорник: управителят" : `; отговорник: ${i.owner}`}
                {i.taskState && <> · <span className={`badge ${i.taskState === "OVERDUE" ? "crit" : "calm"}`}>{TASK[i.taskState]}</span></>}</li>
            ))}</ul>
            <ActForm act={recordContract} hidden={hidden} title="Договор за поддръжка" button="Впиши договора"
              fields={[
                { name: "contractor", label: "Изпълнител" }, { name: "licence", label: "Лиценз на фирмата (задължителен за асансьор)" },
                { name: "validFrom", label: "В сила от", type: "date" }, { name: "validUntil", label: "До (ако е срочен)", type: "date" },
              ]} />
            <ActForm act={recordInspection} hidden={hidden} title="Проверка" button="Впиши проверката"
              hint="Датата за следваща проверка се пише такава, каквато е в удостоверението."
              fields={[
                { name: "kind", label: "Вид", options: options(KIND) },
                { name: "inspectedOn", label: "Извършена на", type: "date" }, { name: "inspector", label: "Проверяващ орган или лице" },
                { name: "outcome", label: "Резултат", options: options(OUTCOME) }, { name: "nextDueOn", label: "Следваща проверка до", type: "date" },
                ...(certificate?.fields ?? []),
              ]} />
          </section>
        );
      })}
      {view.kind === "ok" && (
        <div style={CARD}>
          <ActForm act={register} hidden={{ entrance: entranceId }} title="Ново съоръжение" button="Впиши съоръжението"
            fields={[{ name: "type", label: "Вид", options: options(ASSET) }, { name: "description", label: "Описание" }]} />
        </div>
      )}
    </EntranceShell>
  );
}
