"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { drawOf } from "@/lib/constativeProtocol";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import type { FormState } from "@/app/(console)/ActForm";

const read = (form: FormData) => Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));
const shown = (entranceId: string, documentId: string) =>
  redirect(`/entrance/constative-protocols?entrance=${encodeURIComponent(entranceId)}&document=${encodeURIComponent(documentId)}&done=1`);

/** A protocol drawn from a recorded violation; the API writes its text and fixes who must sign it. */
// Rule: PM-DOC-003, PM-SYS-003, PM-SEC-001
export async function draw(_: FormState, form: FormData): Promise<FormState> {
  const input = read(form);
  const entranceId = input.entrance ?? "";
  const answer = await reach(() => api.POST("/api/evidence/entrances/{entranceId}/constative-protocols", { params: { path: { entranceId } }, body: drawOf(input) }));
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, "съставите протокола") : unknownOutcome("съставянето на протокола") };
  shown(entranceId, answer.data.documentId);
  return {};
}

/** The signed-in person's own signature over the protocol's hash; who may sign is the API's. */
// Rule: PM-DOC-003, PM-SEC-001
export async function sign(_: FormState, form: FormData): Promise<FormState> {
  const input = read(form);
  const [entranceId, documentId] = [input.entrance ?? "", input.document ?? ""];
  const answer = await reach(() => api.POST("/api/evidence/entrances/{entranceId}/constative-protocols/{documentId}/signatures", { params: { path: { entranceId, documentId } } }));
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, "подпишете протокола") : unknownOutcome("подписването на протокола") };
  shown(entranceId, documentId);
  return {};
}
