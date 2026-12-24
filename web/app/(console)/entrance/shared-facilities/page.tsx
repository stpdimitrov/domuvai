import type { Metadata } from "next";
import { api, type Schemas } from "@/lib/api/client";
import { ASSET } from "@/lib/assets";
import { entranceAt, entrances, reach } from "@/lib/console";
import { options } from "@/lib/maintenance";
import { dayOf } from "@/lib/registers";
import { unansweredBy } from "@/lib/refusal";
import { BASIS, PURPOSE, ROWS, UNCONFIRMED, VOTE, YES_NO } from "@/lib/sharedFacilities";
import { ActForm, type Field } from "@/app/(console)/ActForm";
import EntranceShell, { CARD, NOTE } from "../EntranceShell";
import { recordAgreement, recordFacility } from "./actions";

export const metadata: Metadata = { title: "Общи съоръжения — Етаж" };

type Names = Map<string, string>;

const AGREEMENT: Field[] = [
  { name: "purpose", label: "За какво е споразумението", options: options(PURPOSE) },
  { name: "separate", label: "Отделни етажни собствености ли са входовете?", options: options(YES_NO) },
  { name: "basis", label: "Как се взема решението", options: options(BASIS) },
  { name: "heldOn", label: "Ден на съвместното събрание (само при съвместно събрание)", type: "date" },
  ...ROWS.flatMap((i): Field[] => [
    { name: `entrance-${i}`, label: `Вход ${i + 1}: идентификатор`, list: "entrances" },
    { name: `share-${i}`, label: `Вход ${i + 1}: дял, %` },
    { name: `decision-${i}`, label: `Вход ${i + 1}: решение на неговото общо събрание` },
    { name: `reps-${i}`, label: `Вход ${i + 1}: представители — „име; за | против | въздържал се | отсъства“, по един на ред`, type: "textarea" },
  ]),
];

/** One facility and its agreements, as the API reads them; [children] is the custodian's form, absent for a participant. */
// Rule: PM-ORG-010
function Facility({ f, names, children }: { f: Schemas["SharedFacility"]; names: Names; children?: React.ReactNode }) {
  const name = (id: string) => names.get(id) ?? `вход ${id.slice(0, 8)}`;
  return (
    <section className="co-card as-facts" style={CARD}>
      <div className="acct-title">{f.name} — {ASSET[f.assetType]}</div>
      <div><span className="k">Пазител</span>{name(f.custodianEntranceId)}</div>
      {f.agreements.length === 0 && <div>Няма споразумение за разходите.</div>}
      {f.agreements.map((a) => (
        <div key={a.agreementId} style={{ marginTop: 10 }}>
          <div><span className="k">Споразумение</span>{PURPOSE[a.purpose]}; {a.separateCondominiums ? "отделни етажни собствености" : "една етажна собственост"}; {BASIS[a.basis]}</div>
          {a.meetingHeldOn && <div><span className="k">Съвместно събрание</span>{dayOf(a.meetingHeldOn)}</div>}
          {a.majority && <div><span className="k">Резултат по системата</span>{a.majority}</div>}
          <ul>{a.participants.map((p) => (
            <li key={p.entranceId}>
              {name(p.entranceId)} — {String(p.sharePct)}%, по решение {p.decisionId}
              {p.representatives.length > 0 && <>; {p.representatives.map((r) => `${r.name}: ${r.present && r.vote ? VOTE[r.vote] : "отсъства"}`).join(", ")}</>}
              {p.bindingEffect && <> <span className="badge warn">{UNCONFIRMED}</span></>}
            </li>
          ))}</ul>
        </div>
      ))}
      {children}
    </section>
  );
}

/**
 * The facilities the entrance holds as custodian, with their share agreements and the joint meeting's record, and those
 * of other custodians it takes part in, read only (ADR-004, WEB-123). Every verdict — the shares, the majority, who is
 * flagged — is the API's.
 */
// Rule: PM-ORG-010, PM-MNT-010
export default async function SharedFacilitiesPage({ searchParams }: { searchParams: Promise<{ entrance?: string; done?: string }> }) {
  const asked = await searchParams;
  const view = await entranceAt(asked.entrance);
  const entranceId = view.kind === "ok" ? view.entrance.id : "";
  const [read, assets, listed] = view.kind === "ok"
    ? await Promise.all([
        reach(() => api.GET("/api/maintenance/entrances/{entranceId}/shared-facilities", { params: { path: { entranceId } } })),
        reach(() => api.GET("/api/maintenance/entrances/{entranceId}/assets", { params: { path: { entranceId } } })),
        entrances(),
      ])
    : [null, null, null];
  const all = listed?.kind === "ok" ? listed.entrances : [];
  const names: Names = new Map(all.map((e) => [e.id, e.label]));
  return (
    <EntranceShell view={view} title="Общи съоръжения" done={asked.done}>
      <datalist id="entrances">{all.map((e) => <option key={e.id} value={e.id}>{e.label}</option>)}</datalist>
      {!read?.data && <div className="as-refused" role="alert" style={CARD}>{unansweredBy(read, "общите съоръжения")}</div>}
      {read?.data && (
        <>
          <div style={NOTE}>Съоръжения, на които входът е пазител.{read.data.custodianOf.length === 0 && " Няма вписани."}</div>
          {read.data.custodianOf.map((f) => (
            <Facility key={f.facilityId} f={f} names={names}>
              <ActForm act={recordAgreement} hidden={{ entrance: entranceId, facility: f.facilityId }} title="Ново споразумение за разходите" button="Впиши споразумението"
                hint="Дяловете на входовете дават точно 100%. Ремонт на обща част на отделни етажни собствености се решава само от съвместно събрание. Дали обвързва вход, гласувал против, не е потвърдено от юрист (#963)."
                fields={AGREEMENT} />
            </Facility>
          ))}
          <div style={NOTE}>Съоръжения на други пазители, в които входът участва — само за четене.{read.data.participatesIn.length === 0 && " Няма."}</div>
          {read.data.participatesIn.map((f) => <Facility key={f.facilityId} f={f} names={names} />)}
          <div style={CARD}>
            {!assets?.data && <div className="as-refused" role="alert">{unansweredBy(assets, "регистъра на съоръженията")}</div>}
            <ActForm act={recordFacility} hidden={{ entrance: entranceId }} title="Ново общо съоръжение" button="Впиши съоръжението"
              hint="Съоръжението е от регистъра на входа („Съоръжения и проверки“) — и детска площадка, зелена площ или паркинг."
              fields={[
                { name: "asset", label: "Съоръжение от регистъра", options: (assets?.data?.assets ?? []).map(({ asset }) => ({ value: asset.assetId, label: `${ASSET[asset.type]} — ${asset.description}` })) },
                { name: "name", label: "Наименование" },
              ]} />
          </div>
        </>
      )}
    </EntranceShell>
  );
}
