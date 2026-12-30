/**
 * The association's yearly declaration of activity as the console shows and sends it (WEB-161). Pure: types only, so it
 * is tested on Node's own runner. Which year has ended, whether the entrance has an association and who may answer are
 * the API's (Rule: PM-REG-012): the web reads no clock and sends what is chosen.
 */
import type { components } from "./api/schema.d.ts";

type Schemas = components["schemas"];

/** The two answers, as the form offers them; „yes“ and „no“ are its values. */
export const ANSWERS = [
  { value: "no", label: "Не — няма дейност извън чл. 25, ал. 1 ЗУЕС" },
  { value: "yes", label: "Да — има такава дейност" },
];

/** The body as typed. A year not typed as four digits is refused here; an answer not chosen is not sent, so the API refuses it (400). */
// Rule: PM-REG-012
export function declarationOf(input: Record<string, string>): Schemas["DeclareActivity"] | { refused: string } {
  const year = (input.year ?? "").trim();
  if (!/^\d{4}$/.test(year)) return { refused: "Посочете годината с четири цифри, например 2025." };
  return {
    year: Number(year),
    ...((input.answer === "yes" || input.answer === "no") && { beyondPrimaryActivity: input.answer === "yes" }),
    ...(input.document && { documentId: input.document }),
  };
}

/** One year as listed: the API's status, its answer and its evidence, or the task's own words where one is raised. */
// Rule: PM-REG-012
export function yearRow(y: Schemas["AssociationYear"]) {
  const answer = y.declaration;
  return {
    year: y.year,
    title: `${y.year} · ${y.status === "EXEMPT" ? "освободена от отчет (чл. 25, ал. 6)" : "може да се дължи отчет"}`,
    answer: answer ? `отговор: ${answer.beyondPrimary ? "има дейност извън чл. 25, ал. 1" : "няма дейност извън чл. 25, ал. 1"}` : "без отговор",
    evidence: answer?.documentId,
    task: y.task?.basis,
  };
}
