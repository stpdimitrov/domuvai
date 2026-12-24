import { correctionLine } from "@/lib/bookRecords";
import { itemLine, originalOf, type PaperDecision } from "@/lib/paperDecision";
import { remissionMarkLine, type RemissionMark } from "@/lib/remission";
import { spendingLine, type SpendingMark } from "@/lib/spending";

const date = (iso: string) => iso.split("-").reverse().join(".");

/** One recorded decision, on the page and in the form's answer alike: where the paper original is, always (Rule: PM-GA-022). */
// Rule: PM-GA-022, PM-DOC-007, PM-SEC-002, PM-FUND-006 (the spending mark, as stored), PM-DEBT-010 (the remission mark, as stored)
export default function PaperRecord({ decision, units }: { decision: PaperDecision & { item?: { itemType: string; forParts?: string }; spending?: SpendingMark; remission?: RemissionMark; supersededBy?: string; supersedes?: string; correctionReason?: string }; units?: { id: string; designation: string }[] | null }) {
  const designation = (id: string) => units?.find((u) => u.id === id)?.designation;
  const corrected = correctionLine(decision);   // Rule: PM-SEC-004 — superseded, or a correction, as the API keeps it
  return (
    <>
      <strong>{decision.protocolRef}</strong> от {date(decision.protocolDate)} · <span style={{ whiteSpace: "pre-line" }}>{decision.decisionText}</span>
      <div>{originalOf(decision)}</div>
      {decision.item && <div>{itemLine(decision.item)}</div>}
      {decision.spending && <div>Разход от фонда за ремонт: {spendingLine(decision.spending)}</div>}
      {decision.remission && <div>Опрощава дълга на: {remissionMarkLine(decision.remission, designation)}</div>}
      {corrected && <div className="badge warn">{corrected}</div>}
      <div className="as-hint">Номер на решението: <code>{decision.id}</code></div>
    </>
  );
}
