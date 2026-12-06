"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { approvalOf, budgetOf } from "@/lib/annualAccounts";
import { reach } from "@/lib/console";
import { undoneBy, unknownOutcome } from "@/lib/refusal";

/** What a form holds after a refusal: the form as typed, and the API's words. */
export type FormState = { refused?: string; input?: Record<string, string> };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

const typedIn = (form: FormData) => {
  const input: Record<string, string> = {};
  for (const [name, value] of form.entries()) if (typeof value === "string") input[name] = value;
  return input;
};

/**
 * The year's budget recorded (WEB-76). Rule: PM-FEE-013 — one line per charge kind under the cited decision; whether it
 * passed, whether the year already has a budget (409) and who may record (PM-SEC-001) are the API's, shown in its words.
 */
// Rule: PM-FEE-013, PM-SEC-001
export async function recordBudget(_: FormState, form: FormData): Promise<FormState> {
  const input = typedIn(form);
  const entranceId = (input.entrance ?? "").trim();
  if (!UUID.test(entranceId)) return { input, refused: "Входът не е посочен." };
  const body = budgetOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() => api.POST("/api/money/entrances/{entranceId}/budgets", { params: { path: { entranceId } }, body }));
  if (answer?.data) redirect(`/entrance/budget?entrance=${entranceId}&year=${answer.data.year}&done=budget`);
  return { input, refused: answer ? undoneBy(answer, "запишете бюджета") : unknownOutcome("записването на бюджета") };
}

/**
 * The year's accounts approved (WEB-76). Rule: PM-REG-011 — a decision cited, never a toggle: the API freezes the
 * figures, refuses a year not ended or a decision that did not pass, and answers 409 for a year already approved.
 */
// Rule: PM-REG-011, PM-SEC-001
export async function approveAccounts(_: FormState, form: FormData): Promise<FormState> {
  const input = typedIn(form);
  const entranceId = (input.entrance ?? "").trim();
  if (!UUID.test(entranceId)) return { input, refused: "Входът не е посочен." };
  const body = approvalOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() => api.POST("/api/money/entrances/{entranceId}/annual-accounts", { params: { path: { entranceId } }, body }));
  if (answer?.data) redirect(`/entrance/budget?entrance=${entranceId}&year=${answer.data.year}&done=accounts`);
  return { input, refused: answer ? undoneBy(answer, "запишете приемането на отчета") : unknownOutcome("записването на приемането на отчета") };
}
