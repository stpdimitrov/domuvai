import type { Schemas } from "@/lib/api/client";
import { unansweredBy } from "@/lib/refusal";
import { bothSides, NOT_QUALIFIED, sideLines } from "@/lib/handoverSigning";
import SignForm from "./SignForm";

type Answer = { data?: Schemas["HandoverSigning"]; error?: unknown; response: Response } | null;

/**
 * A statement's signatures as the API records them (WEB-107): each side's line, whether both sides are recorded (the
 * API's status), the line saying they are not qualified until #57's provider is live, and the form for a side to sign.
 */
// Rule: PM-FUND-010
export default function Signatures({ answer, entrance, statement }: { answer: Answer; entrance: string; statement: string }) {
  const signing = answer?.data;
  return (
    <div style={{ margin: "0 24px 16px", font: "400 13px/1.6 'IBM Plex Sans'" }} role="region" aria-label="Подписи">
      <div className="acct-title">Подписи на страните</div>
      {!signing && <div className="as-refused" role="alert">{unansweredBy(answer, "подписите на отчета")}</div>}
      {signing && (
        <>
          {sideLines(signing).map((s) => <div key={s.side} className={s.mismatch ? "as-refused" : undefined}>{s.line}</div>)}
          <div>{bothSides(signing) ? "И двете страни са подписали хеша на отчета." : "Отчетът е издаден — подписите на двете страни още не са записани."}</div>
        </>
      )}
      <div className="as-hint">{NOT_QUALIFIED}</div>
      <SignForm entrance={entrance} statement={statement} />
    </div>
  );
}
