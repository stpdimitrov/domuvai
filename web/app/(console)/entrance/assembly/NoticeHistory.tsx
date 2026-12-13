import { historyOf, type Delivery } from "@/lib/noticeHistory";
import PartyName from "@/app/(console)/PartyName";

/**
 * Every notice's delivery record (WEB-102), as the API reads it back: each posting act first — the delivery — with who
 * posted it, and the electronic sends recorded beside it. A notice a later change voided keeps its record, marked.
 * [failed]: the read answered otherwise, said in the API's words.
 */
// Rule: PM-PMC-018
// Rule: PM-SYS-007
export default function NoticeHistory({ records, failed }: { records?: Delivery[]; failed?: string }) {
  if (failed) return <div className="as-refused">{failed}</div>;
  const lines = historyOf(records ?? []);
  if (lines.length === 0) return <div className="as-hint">Нищо не е обявено — няма запис за доставка.</div>;
  return (
    <div className="as-facts" role="list" aria-label="История на доставката">
      {lines.map((l) => (
        <div key={l.postingId} role="listitem">
          <span className="k">{l.what}</span>
          {l.act} · обявил <PartyName id={l.postedBy} />
          {l.voided && <span style={{ color: "#7A5210" }}> · отпаднала след промяна — записът остава</span>}
          {l.sends.length === 0
            ? <div className="as-hint">Без електронно изпращане.</div>
            : l.sends.map((s) => <div key={s.id} className="as-hint">и изпратено: {s.line} · вписал <PartyName id={s.recordedBy} /></div>)}
        </div>
      ))}
    </div>
  );
}
