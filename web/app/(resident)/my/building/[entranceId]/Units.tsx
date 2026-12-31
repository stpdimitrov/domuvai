import { api } from "@/lib/api/client";
import { notShown, unitLines } from "@/lib/myBuilding";

/** The entrance's units as the API lists them to an owner or a user: no person named. */
// Rule: PM-SEC-002, PM-SEC-001
export default async function Units({ entranceId }: { entranceId: string }) {
  const units = await api.GET("/api/registry/entrances/{entranceId}/units", { params: { path: { entranceId } } }).catch(() => null);
  return (
    <section className="period">
      <h2>Обекти на входа</h2>
      {!units?.data ? <p>{notShown(units, "обектите на входа")}</p>
        : units.data.length === 0 ? <p>Няма вписани обекти.</p>
        : <ul>{unitLines(units.data).map((u) => <li key={u.key}><span>{u.name}<small>{u.detail}</small></span></li>)}</ul>}
    </section>
  );
}
