import { api } from "@/lib/api/client";
import { certificateDetail } from "@/lib/myOwed";
import { unansweredBy } from "@/lib/refusal";

/** One certificate read back by its id, only when asked for: every read of it is logged by the API (PM-SEC-004). */
// Rule: PM-DEBT-007, PM-SEC-002
export default async function Certificate({ entranceId, unitId, certificateId }: { entranceId: string; unitId: string; certificateId: string }) {
  const r = await api.GET("/api/money/entrances/{entranceId}/units/{unitId}/obligation-certificates/{certificateId}", { params: { path: { entranceId, unitId, certificateId } } }).catch(() => null);
  if (!r?.data) return <p role="alert">{unansweredBy(r, "удостоверението")}</p>;
  const c = certificateDetail(r.data);
  return (
    <div role="group" aria-label="Подробности за удостоверението">
      <p>{c.heading}</p>
      <ul>{c.figures.map(([k, v]) => <li key={k}><span>{k}</span><b>{v}</b></li>)}</ul>
      <p>{c.signed}</p>
      <p><small>{c.trace}</small></p>
    </div>
  );
}
