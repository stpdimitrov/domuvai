import { api } from "@/lib/api/client";
import { inTurn, reach } from "@/lib/console";
import { eur } from "@/lib/money";
import { nameDays, ownerBlocks, STAYS } from "@/lib/arrearsByOwner";
import { unansweredBy } from "@/lib/refusal";

const BOX = { margin: "16px 24px", background: "#FFFFFF", border: "1px solid #DEDDD9", padding: "16px 18px", font: "400 13px/1.6 'IBM Plex Sans'" };

/**
 * A unit's arrears per owner period (WEB-103): the API's `…/arrears-by-owner` read, one block per period — the pre-transfer
 * and post-transfer ones apart, each with its owners and what was charged, settled and is still owed then — and the note that
 * a debt stays with whoever owned the unit when it accrued. The split is the API's; who may read it too (PM-SEC-002): a
 * refusal is shown in its words. The owners' names are the registry's, read on each period's own day; one it does not serve
 * leaves the id.
 */
// Rule: PM-DEBT-012, PM-SEC-002
export default async function OwnerArrears({ entrance, unit, designation }: { entrance: string; unit: string; designation: string }) {
  const read = await reach(() => api.GET("/api/money/units/{unitId}/arrears-by-owner", { params: { path: { unitId: unit } } }));
  if (!read?.data) {
    return <div className="as-refused" role="alert" style={{ margin: "16px 24px" }}>{unansweredBy(read, "задълженията на обекта по собственици")}</div>;
  }
  const { periods, on, totalMinor } = read.data;
  const owners = await inTurn(nameDays(periods, on), (day) =>
    reach(() => api.GET("/api/registry/entrances/{entranceId}/owners", { params: { path: { entranceId: entrance }, query: { on: day } } })));
  const names = Object.fromEntries(owners.flatMap((o) => o?.data ?? []).filter((o) => o.unitId === unit).map((o) => [o.partyId, o.partyName]));
  return (
    <div style={BOX} role="region" aria-label="Задължения по собственици" id="owners">
      <div className="acct-title">Задължения по собственици · {designation} · общо {eur(totalMinor)}</div>
      {ownerBlocks(periods, names, on).map((b) => (
        <div key={b.heading + b.span} style={{ marginTop: 10 }} role="group" aria-label={b.heading}>
          <div style={{ fontWeight: 500 }}>{b.heading} · {b.span}</div>
          <div>{b.owners}</div>
          <div>{b.figures}</div>
        </div>
      ))}
      <div className="as-hint" style={{ marginTop: 10 }}>{STAYS}</div>
    </div>
  );
}
