"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { signRefused, sideOf } from "@/lib/handoverSigning";
import { unknownOutcome } from "@/lib/refusal";

/** What the sign form holds after a refusal: the API's words. */
export type SignState = { refused?: string };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * One side signs a handover statement's basis hash (WEB-107). Rule: PM-FUND-010 — the API asks its signing port and
 * records the signature; the body names only the side, the signer is the sign-in. Rule: PM-SEC-001 — only the party
 * the statement names on that side may sign it, once: the API's 403, 409 and 503 (no provider configured) are shown in
 * its words. The person is taken back to the statement as the API reads it.
 */
// Rule: PM-FUND-010, PM-SEC-001
export async function signSide(_: SignState, form: FormData): Promise<SignState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");
  const [entranceId, statementId, side] = [text("entrance"), text("statement"), sideOf(text("side"))];
  if (!UUID.test(entranceId) || !UUID.test(statementId)) return { refused: "Входът или отчетът не е посочен." };
  if (!side) return { refused: "Изберете от коя страна подписвате." };
  const answer = await reach(() =>
    api.POST("/api/money/entrances/{entranceId}/fund/handover-statements/{statementId}/signatures", { params: { path: { entranceId, statementId } }, body: { side } }),
  );
  // no answer: the signature may be recorded — the statement says; sent again, the API refuses a side already recorded
  if (!answer) return { refused: unknownOutcome("подписването") };
  if (!answer.data) return { refused: signRefused(answer) };
  redirect(`/entrance/fund/handover?entrance=${entranceId}&statement=${statementId}`);
}
