"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { archiveOf, releaseOf, removalOf } from "@/lib/assemblyNotices";
import { reach } from "@/lib/console";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import type { FormState } from "@/app/(console)/ActForm";

const read = (form: FormData) => Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));
const back = (entranceId: string, assemblyId: string, extra = "") =>
  `/entrance/assembly?entrance=${encodeURIComponent(entranceId)}&assembly=${encodeURIComponent(assemblyId)}${extra}`;

/** A person's release of the agent's notice draft — the only way it is released; the form's button, never a page load. */
// Rule: PM-AI-002, PM-AI-010, PM-SEC-004
export async function releaseNotice(_: FormState, form: FormData): Promise<FormState> {
  const input = read(form);
  const [entranceId, assemblyId] = [input.entrance ?? "", input.assembly ?? ""];
  const answer = await reach(() => api.POST("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/notice-releases", { params: { path: { entranceId, assemblyId } }, body: releaseOf(input) }));
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, "освободите поканата") : unknownOutcome("освобождаването на поканата") };
  redirect(back(entranceId, assemblyId, `&release=${encodeURIComponent(answer.data.id)}`));
}

/** Taking a template item off the agenda, with why. A posted notice is void after it (PM-GA-006), and the page says so. */
// Rule: PM-GOV-007, PM-GA-006, PM-SEC-001
export async function removeItem(_: FormState, form: FormData): Promise<FormState> {
  const input = read(form);
  const [entranceId, assemblyId, itemId] = [input.entrance ?? "", input.assembly ?? "", input.item ?? ""];
  const answer = await reach(() => api.POST("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/removal", { params: { path: { entranceId, assemblyId, itemId } }, body: removalOf(input) }));
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, "махнете точката от дневния ред") : unknownOutcome("махането на точката") };
  redirect(back(entranceId, assemblyId, input.noticed ? "&removed=1" : ""));
}

/** Where the signed protocol's paper original is kept. The key is the form's: sent again, it is the same record (PM-SYS-014). */
// Rule: PM-GA-022, PM-DOC-007, PM-SYS-014
export async function archiveProtocol(_: FormState, form: FormData): Promise<FormState> {
  const input = read(form);
  const [entranceId, assemblyId] = [input.entrance ?? "", input.assembly ?? ""];
  const answer = await reach(() => api.POST("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/protocol-archive", {
    params: { path: { entranceId, assemblyId }, header: { "Idempotency-Key": input.key ?? "" } }, body: archiveOf(input),
  }));
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, "впишете къде се пази протоколът") : unknownOutcome("вписването на мястото на протокола") };
  redirect(back(entranceId, assemblyId));
}
