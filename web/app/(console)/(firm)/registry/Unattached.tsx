import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { refused, unansweredBy } from "@/lib/refusal";

/**
 * The parties registered in no entrance (WEB-150), asked for whoever signs in: only the deployment's administrator is
 * answered (Rule: PM-SEC-001), anybody else reads the API's refusal. Ids only — no name, no identity number, no
 * address (Rule: PM-BOOK-011).
 */
// Rule: PM-BOOK-011, PM-SEC-001
export default async function Unattached() {
  const unattached = await reach(() => api.GET("/api/registry/parties/unattached"));
  return (
    <div style={{ margin: "16px 24px", font: "400 13px/1.6 'IBM Plex Sans'" }} role="region" aria-label="Лица без вход">
      <div className="acct-title">Лица без вход</div>
      {unattached?.response.status === 403 && <div className="as-hint">Списъкът е за администратора на инсталацията. Отговор на системата: {refused(unattached).message}</div>}
      {!unattached?.data && unattached?.response.status !== 403 && <div className="as-refused" role="alert">{unansweredBy(unattached, "лицата без вход")}</div>}
      {unattached?.data?.length === 0 && <div className="as-hint">Всяко лице е към някой вход.</div>}
      {unattached?.data?.map((p) => (
        <div key={p.partyId}>
          <code>{p.partyId}</code> · {p.entrancesShown.length
            ? <>по мандати се вижда във входове {p.entrancesShown.map((e) => <code key={e} style={{ marginRight: 8 }}>{e}</code>)}</>
            : "не се вижда в никой вход по мандат"}
        </div>
      ))}
    </div>
  );
}
