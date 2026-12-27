import { api } from "@/lib/api/client";
import { noticeRows } from "@/lib/agent";
import { reach } from "@/lib/console";
import { unansweredBy } from "@/lib/refusal";
import { ActForm } from "@/app/(console)/ActForm";
import { CARD, NOTE } from "../EntranceShell";
import { markSeen } from "./actions";

/** The notices that an assistant capability was demoted, all of them, seen or not (WEB-154). */
// Rule: PM-AI-014
export default async function Notices({ entranceId }: { entranceId: string }) {
  const read = await reach(() => api.GET("/api/compliance/entrances/{entranceId}/notices", { params: { path: { entranceId } } }));
  const rows = read?.data && noticeRows(read.data);
  if (!rows) return <div className="as-refused" role="alert" style={CARD}>{unansweredBy(read, "известията за понижение на асистента")}</div>;
  if (rows.length === 0) return <div style={NOTE}>Няма понижения на асистента.</div>;
  return (
    <>
      {rows.map((n) => (
        <section key={n.id} className="co-card as-facts" style={CARD}>
          <div className="acct-title">Понижение на асистента: {n.capability}</div>
          <div>Минава {n.change}, считано от {n.on}.</div>
          <div>{n.rates}</div>
          <div>Модел: {n.model}</div>
          {n.seen
            ? <div>Отбелязано от вас като видяно на {n.seen}.</div>
            : <ActForm act={markSeen} hidden={{ entrance: entranceId, notice: n.id }} button="Отбележи като видяно" />}
        </section>
      ))}
    </>
  );
}
