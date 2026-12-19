"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { measureOf, measureRefused, type MeasureInput } from "@/lib/fundPlan";
import { unknownOutcome } from "@/lib/refusal";

/** What the measure form holds after a refusal: the measure as typed. */
export type MeasureState = { refused?: string; input?: MeasureInput };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * A remedial measure of the technical passport recorded (WEB-107). Rule: PM-FUND-011 — the body is `measureOf`'s; the
 * API keeps one per code, never altered, and the person is taken back to the plan as the API projects it. Rule:
 * PM-SEC-001 — who may record one is the API's (the manager or the board): a refusal is shown in its words, the form kept.
 */
// Rule: PM-FUND-011, PM-SEC-001
export async function recordMeasure(_: MeasureState, form: FormData): Promise<MeasureState> {
  const text = (name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string) : "");
  const entranceId = text("entrance").trim();
  const input: MeasureInput = { code: text("code"), title: text("title"), plannedYear: text("plannedYear"), cost: text("cost"), passportReference: text("passportReference") };
  if (!UUID.test(entranceId)) return { input, refused: "Входът не е посочен." };
  const body = measureOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() => api.POST("/api/money/entrances/{entranceId}/fund/measures", { params: { path: { entranceId } }, body }));
  // no answer: the measure may be recorded — the plan says; sent again, the API refuses the code it already holds
  if (!answer) return { input, refused: unknownOutcome("записването на мярката") };
  if (!answer.data) return { input, refused: measureRefused(answer) };
  redirect(`/entrance/fund/adequacy?entrance=${entranceId}&recorded=${encodeURIComponent(answer.data.code)}`);
}
