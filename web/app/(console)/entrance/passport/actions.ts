"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { passportOf } from "@/lib/assets";
import { reach } from "@/lib/console";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import type { FormState } from "@/app/(console)/ActForm";
import { certificateOf } from "../certificates";

// Rule: PM-MNT-005, PM-SEC-001
export async function recordPassport(_: FormState, form: FormData): Promise<FormState> {
  const input = Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));
  const entranceId = input.entrance ?? "";
  const checked = passportOf(input, "");                 // nothing is uploaded for a form that would not be sent
  if ("refused" in checked) return { input, refused: checked.refused };
  const document = await certificateOf(entranceId, input, form, "/entrance/passport");
  if ("refused" in document) return { input, refused: document.refused };
  const answer = await reach(() => api.POST("/api/maintenance/entrances/{entranceId}/technical-passports", { params: { path: { entranceId } }, body: { ...checked, documentId: document.id } }));
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, "впишете паспорт") : unknownOutcome("вписването на паспорта") };
  redirect(`/entrance/passport?entrance=${encodeURIComponent(entranceId)}&done=1`);
}
