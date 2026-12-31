import { api } from "@/lib/api/client";
import { STAYS } from "@/lib/arrearsByOwner";
import { myArrears, myCertificates } from "@/lib/mine";
import { eur } from "@/lib/money";
import { certificateHref } from "@/lib/myOwed";
import { unansweredBy } from "@/lib/refusal";
import Certificate from "./Certificate";
import Owed from "./Owed";

/** The owner's reads: asked only for a unit the person holds as owner (their own units list says which). */
// Rule: PM-DEBT-012, PM-DEBT-007, PM-SEC-002
export default async function OwnerDebts({ unitId, certificate }: { unitId: string; certificate?: string }) {
  const mine = await api.GET("/api/registry/me/units").catch(() => null);
  if (!mine?.data) return <p>{unansweredBy(mine, "вашите обекти")}</p>;
  const entranceId = mine.data.find((u) => u.unitId === unitId && u.titleRole === "OWN")?.entranceId;
  if (!entranceId) return null;
  const [arrears, certificates] = await Promise.all([
    api.GET("/api/money/units/{unitId}/arrears-by-owner", { params: { path: { unitId } } }).catch(() => null),
    api.GET("/api/money/entrances/{entranceId}/units/{unitId}/obligation-certificates", { params: { path: { entranceId, unitId } } }).catch(() => null),
  ]);
  return (
    <>
      <Owed unitId={unitId} />
      <section className="period" role="group" aria-label="Задължения по собственици">
        <h2>Задължения по собственици</h2>
        {!arrears?.data ? <p>{unansweredBy(arrears, "задълженията по собственици")}</p>
          : <>
              <p>Общо {eur(arrears.data.totalMinor)}</p>
              <ul>{myArrears(arrears.data.periods, arrears.data.on).map((b) => (
                <li key={b.heading + b.span}><span>{b.heading} · {b.span}<small>{b.owners}</small><small>{b.figures}</small></span></li>
              ))}</ul>
              <p><small>{STAYS}</small></p>
            </>}
      </section>
      <section className="period" role="group" aria-label="Удостоверения за задължения">
        <h2>Удостоверения за задължения</h2>
        {!certificates?.data ? <p>{unansweredBy(certificates, "удостоверенията на обекта")}</p>
          : certificates.data.length === 0 ? <p>Няма издадени удостоверения. Издава ги управителят или управителният съвет.</p>
          : <ul>{myCertificates(certificates.data).map((c) => (
              <li key={c.id}><span>Издадено на {c.on}{c.figures.map(([k, v]) => <small key={k}>{k}: {v}</small>)}<small>Подписано от: {c.signed}</small><small><a href={certificateHref(unitId, c.id)}>Подробности</a></small></span></li>
            ))}</ul>}
        {certificate && <Certificate entranceId={entranceId} unitId={unitId} certificateId={certificate} />}
      </section>
    </>
  );
}
