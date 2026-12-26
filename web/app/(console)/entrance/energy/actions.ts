"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { programmeOf, stageOf } from "@/lib/compliance";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import type { FormState } from "@/app/(console)/ActForm";
import { citedDocument } from "../documents";

const PAGE = "/entrance/energy";
const ANY = "pending";   // stands for the document not yet stored, while the other fields are judged
const read = (form: FormData) => Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));

// Rule: PM-MNT-012, PM-SEC-001
export async function openProgramme(_: FormState, form: FormData): Promise<FormState> {
  const input = read(form);
  const entranceId = input.entrance ?? "";
  const early = programmeOf({ ...input, document: ANY });
  if ("refused" in early) return { input, refused: early.refused };
  const cited = await citedDocument(entranceId, input, form, { kind: "FILING" }, PAGE);
  if ("refused" in cited) return { input, refused: cited.refused };
  const body = programmeOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() => api.POST("/api/maintenance/entrances/{entranceId}/energy-programmes", { params: { path: { entranceId } }, body }));
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, "впишете кандидатстването") : unknownOutcome("вписването на кандидатстването") };
  redirect(`${PAGE}?entrance=${encodeURIComponent(entranceId)}&done=1`);
}

// Rule: PM-MNT-012, PM-SEC-001
export async function recordStage(_: FormState, form: FormData): Promise<FormState> {
  const input = read(form);
  const entranceId = input.entrance ?? "";
  const early = stageOf({ ...input, document: ANY });
  if ("refused" in early) return { input, refused: early.refused };
  const cited = await citedDocument(entranceId, input, form, { kind: "FILING" }, PAGE);
  if ("refused" in cited) return { input, refused: cited.refused };
  const body = stageOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() => api.POST("/api/maintenance/entrances/{entranceId}/energy-programmes/{programmeId}/stages",
    { params: { path: { entranceId, programmeId: input.programme ?? "" } }, body }));
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, "впишете етапа") : unknownOutcome("вписването на етапа") };
  redirect(`${PAGE}?entrance=${encodeURIComponent(entranceId)}&done=1`);
}
