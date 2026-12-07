import { originalOf, type PaperDecision } from "@/lib/paperDecision";
import { spendingLine, type SpendingMark } from "@/lib/spending";

const date = (iso: string) => iso.split("-").reverse().join(".");

/** One recorded decision, on the page and in the form's answer alike: where the paper original is, always (Rule: PM-GA-022). */
// Rule: PM-GA-022, PM-DOC-007, PM-SEC-002, PM-FUND-006 (the spending mark, as stored)
export default function PaperRecord({ decision }: { decision: PaperDecision & { spending?: SpendingMark } }) {
  return (
    <>
      <strong>{decision.protocolRef}</strong> от {date(decision.protocolDate)} · <span style={{ whiteSpace: "pre-line" }}>{decision.decisionText}</span>
      <div>{originalOf(decision)}</div>
      {decision.spending && <div>Разход от фонда за ремонт: {spendingLine(decision.spending)}</div>}
      <div className="as-hint">Номер на решението: <code>{decision.id}</code></div>
    </>
  );
}
