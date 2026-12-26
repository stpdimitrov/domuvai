"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { breachOf, violationOf, violationStepOf } from "@/lib/compliance";
import { captureOf } from "@/lib/myDefects";
import { undoneBy, unknownOutcome } from "@/lib/refusal";
import type { FormState } from "@/app/(console)/ActForm";
import { filesOf, storeDocument } from "../documents";

const PAGE = "/entrance/violations";
const read = (form: FormData) => Object.fromEntries([...form.entries()].filter((e): e is [string, string] => typeof e[1] === "string"));
const done = (entranceId: string) => redirect(`${PAGE}?entrance=${encodeURIComponent(entranceId)}&done=1`);

/** A violation with its photos: the new files are stored first, each with its capture time, then cited with the picked one. */
// Rule: PM-MNT-011, PM-DOC-009, PM-SEC-001
export async function record(_: FormState, form: FormData): Promise<FormState> {
  const input = read(form);
  const entranceId = input.entrance ?? "";
  const picked = input.document ? [input.document] : [];
  const files = filesOf(form);
  const early = violationOf(input, files.length ? ["pending"] : picked);
  if ("refused" in early) return { input, refused: early.refused };
  const captured = [];
  for (const file of files) {
    const capture = captureOf(new Uint8Array(await file.arrayBuffer()), input.capturedAt ?? "");
    if (!capture) return { input, refused: "Снимката не носи час на заснемане: посочете кога е направена." };
    captured.push({ file, capture });
  }
  for (const { file, capture } of captured) {
    const stored = await storeDocument(entranceId, file, { kind: "DEFECT_PHOTO", capturedAt: capture.capturedAt }, PAGE);
    if ("refused" in stored) return { input, refused: stored.refused };
    picked.push(stored.id);
    input.document ||= stored.id;   // a refused write leaves a stored photo picked
  }
  const body = violationOf(input, picked);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() => api.POST("/api/maintenance/entrances/{entranceId}/violations", { params: { path: { entranceId } }, body }));
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, "впишете нарушението") : unknownOutcome("вписването на нарушението") };
  done(entranceId);
  return {};
}

/** A constative protocol uploaded with its breach; it is then offered to the step that confirms a violation. */
// Rule: PM-DOC-004, PM-MNT-011, PM-SEC-001
export async function protocol(_: FormState, form: FormData): Promise<FormState> {
  const input = read(form);
  const entranceId = input.entrance ?? "";
  const breach = breachOf(input);
  if ("refused" in breach) return { input, refused: breach.refused };
  const [file] = filesOf(form);
  if (!file) return { input, refused: "Качете подписания констативен протокол." };
  const { paperLocation, paperCustodian } = input;
  const stored = await storeDocument(entranceId, file, { kind: "CONSTATIVE_PROTOCOL", paperLocation: paperLocation || undefined, paperCustodian: paperCustodian || undefined }, PAGE, breach);
  if ("refused" in stored) return { input, refused: stored.refused };
  done(entranceId);
  return {};
}

// Rule: PM-MNT-011, PM-SEC-001
export async function step(_: FormState, form: FormData): Promise<FormState> {
  const input = read(form);
  const entranceId = input.entrance ?? "";
  const body = violationStepOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() => api.POST("/api/maintenance/entrances/{entranceId}/violations/{violationId}/steps",
    { params: { path: { entranceId, violationId: input.violation ?? "" } }, body }));
  if (!answer?.data) return { input, refused: answer ? undoneBy(answer, "впишете стъпката") : unknownOutcome("вписването на стъпката") };
  done(entranceId);
  return {};
}
