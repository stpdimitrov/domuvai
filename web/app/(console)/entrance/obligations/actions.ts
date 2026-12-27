"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { obligationRecordOf } from "@/lib/obligations";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import { citedDocument, filesOf } from "../documents";
import type { FormState } from "@/app/(console)/ActForm";

const inputOf = (form: FormData) => Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));

/** A new owner or evidence document for an obligation, added beside what was recorded before; a refusal keeps the form. */
// Rule: PM-MNT-006
export async function keep(_: FormState, form: FormData): Promise<FormState> {
  const input = inputOf(form);
  const path = { entranceId: input.entrance ?? "", taskId: input.task ?? "" };
  if (!path.taskId) return { input, refused: "Изберете задължение." };
  if (filesOf(form).length) {       // a file sent with the record is stored first and cited
    const cited = await citedDocument(path.entranceId, input, form, { kind: "FILING" }, "/entrance/obligations");
    if ("refused" in cited) return { input, refused: cited.refused };
    input.document = cited.id;
  }
  const answer = await reach(() => api.POST("/api/compliance/entrances/{entranceId}/obligations/{taskId}/records", { params: { path }, body: obligationRecordOf(input) }));
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, "запишете към задължението") : unknownOutcome("записването към задължението") };
  redirect(`/entrance/obligations?entrance=${encodeURIComponent(path.entranceId)}&done=1`);
}
