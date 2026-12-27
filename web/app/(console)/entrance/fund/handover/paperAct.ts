"use server";

import { revalidatePath } from "next/cache";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { paperActOf } from "@/lib/lastScreens";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import type { FormState } from "@/app/(console)/ActForm";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** The paper act of a handover statement recorded (WEB-150). Who may, and whether it covers the statement, is the API's. */
// Rule: PM-GOV-018, PM-SEC-001
export async function recordPaperAct(_: FormState, form: FormData): Promise<FormState> {
  const input = Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));
  const [entranceId, statementId] = [input.entrance ?? "", input.statement ?? ""];
  if (!UUID.test(entranceId) || !UUID.test(statementId)) return { input, refused: "Входът или отчетът не е посочен." };
  const body = paperActOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() => api.POST("/api/money/entrances/{entranceId}/fund/handover-statements/{statementId}/paper-act",
    { params: { path: { entranceId, statementId } }, body }));
  if (!answer) return { input, refused: unknownOutcome("записването на хартиения акт") };
  if (!answer.data) return { input, refused: undoneBy(answer, "записвате хартиен акт") };
  revalidatePath("/entrance/fund/handover");
  return { said: "Хартиеният акт е записан." };
}
