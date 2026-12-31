import { randomUUID } from "node:crypto";
import { cookies } from "next/headers";
import { decodePayment, formKey, initiatedText, PAYMENT_COOKIE, SANDBOX } from "@/lib/myPayment";
import { payMine } from "./actions";

/**
 * Rule: PM-FUND-004, PM-FEE-016, PM-SYS-015 — Плати: the amount in euros and nothing else; the destination is the
 * entrance's special fund account, which the API chooses and names by its last four characters. Sandbox only (ADR-007),
 * said on the page. A plain form, no client script: each render carries its own Idempotency-Key.
 */
// Rule: PM-FUND-004, PM-FEE-016
export default async function Pay({ unitId }: { unitId: string }) {
  const answer = decodePayment((await cookies()).get(PAYMENT_COOKIE)?.value, unitId);
  return (
    <section className="period" role="group" aria-label="Плати">
      <h2>Плати</h2>
      <p><strong>{SANDBOX}</strong></p>
      {answer?.initiated && <p className="said" role="status">{initiatedText(answer.initiated)}</p>}
      {answer?.refused && <p className="said" role="alert">{answer.refused}</p>}
      <form action={payMine}>
        <input type="hidden" name="unit" value={unitId} />
        <input type="hidden" name="key" value={formKey(answer, randomUUID)} />
        <label>Сума в евро<input name="amount" inputMode="decimal" autoComplete="off" defaultValue={answer?.amount ?? ""} required /></label>
        <button type="submit">Плати (тест)</button>
      </form>
    </section>
  );
}
