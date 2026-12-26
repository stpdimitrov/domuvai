"use server";

import { randomUUID } from "node:crypto";
import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { noteOf, type NoteInput } from "@/lib/chargeNote";
import { reach } from "@/lib/console";
import { undoneBy } from "@/lib/refusal";

/** What the note form holds after a refusal: the note as typed, and the key it was sent with. */
export type NoteState = { refused?: string; input?: NoteInput; key?: string };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * A credit or debit note against an issued charge line (WEB-129). Rule: PM-FEE-015 — the charge is never altered: the
 * API keeps the note, posts its journal and refuses a credit above what stands of the line; who may issue one is the
 * API's too, its refusal shown in its words. The Idempotency-Key is kept when the answer is lost, so the same form
 * sent again is the same note, never a second one.
 */
// Rule: PM-FEE-015
export async function issueNote(_: NoteState, form: FormData): Promise<NoteState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const [entranceId, unit, asOf, key] = [text("entrance"), text("unit"), text("asOf"), text("key")];
  const input: NoteInput = {
    chargeLineId: text("chargeLineId"), kind: text("kind"), amount: text("amount"), valueDate: text("valueDate"), reason: text("reason"),
  };
  if (![entranceId, unit, key, input.chargeLineId].every((id) => UUID.test(id))) return { input, key: randomUUID(), refused: "Входът, обектът или редът не е посочен." };
  const body = noteOf(input);
  if ("refused" in body) return { input, key: randomUUID(), refused: body.refused };

  const answer = await reach(() =>
    api.POST("/api/money/entrances/{entranceId}/charge-notes", { params: { path: { entranceId }, header: { "Idempotency-Key": key } }, body }),
  );
  if (!answer?.data) {
    const lost = "Системата не отговори — не е ясно дали известието е издадено. Изпратете формата отново без промяна: със същия ключ то не се издава втори път.";
    return answer && answer.response.status < 500 ? { input, key: randomUUID(), refused: undoneBy(answer, "издадете известието") } : { input, key, refused: lost };
  }
  redirect(`/entrance/statement?${new URLSearchParams({ entrance: entranceId, unit, asOf })}`);
}
