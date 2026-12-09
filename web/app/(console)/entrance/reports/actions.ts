"use server";

import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { isPeriod, reach } from "@/lib/console";
import { postingOf } from "@/lib/monthlyReport";
import { undoneBy } from "@/lib/refusal";

/** What a form holds after a refusal: the form as typed, and the API's words. */
export type ReportState = { refused?: string; input?: Record<string, string> };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const text = (form: FormData, name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string).trim() : "");

/**
 * An ended month's income and expense report generated and archived (WEB-94). Rule: PM-REG-009 — the figures, the
 * hash that stamps them and whether the month has ended are the API's; a month already issued is its 409, in its words.
 * Rule: PM-SEC-001 — who may issue one is the API's (the manager or the board). The month is the report's own key: the
 * API keeps one per month, so a form sent again after a lost answer issues nothing twice. The person is taken to the
 * report as archived, ready to print.
 */
// Rule: PM-REG-009, PM-SEC-001
export async function issueReport(_: ReportState, form: FormData): Promise<ReportState> {
  const [entranceId, month] = [text(form, "entrance"), text(form, "month")];
  if (!UUID.test(entranceId) || !isPeriod(month)) return { refused: "Входът или месецът не е посочен." };
  const answer = await reach(() => api.POST("/api/money/entrances/{entranceId}/monthly-reports/{month}", { params: { path: { entranceId, month } } }));
  if (answer?.data) redirect(`/entrance/reports/report?entrance=${entranceId}&month=${month}`);
  return { refused: answer ? undoneBy(answer, "издадете отчета") : "Системата не отговори — не е ясно дали отчетът е издаден. Изпратете формата отново: отчет за месеца се издава само веднъж." };
}

/**
 * The posting of an issued report recorded (WEB-94). Rule: PM-REG-009 — at a visible, publicly accessible place, named,
 * on a day from the report's issue to today (the API's to check); once — a second is its 409. Rule: PM-SEC-001 — the API's.
 */
// Rule: PM-REG-009, PM-SEC-001
export async function postReport(_: ReportState, form: FormData): Promise<ReportState> {
  const input = { place: text(form, "place"), postedOn: text(form, "postedOn") };
  const [entranceId, month] = [text(form, "entrance"), text(form, "month")];
  if (!UUID.test(entranceId) || !isPeriod(month)) return { input, refused: "Входът или месецът не е посочен." };
  const body = postingOf(input);
  if ("refused" in body) return { input, refused: body.refused };
  const answer = await reach(() =>
    api.POST("/api/money/entrances/{entranceId}/monthly-reports/{month}/posting", { params: { path: { entranceId, month } }, body }));
  if (answer?.data) redirect(`/entrance/reports?entrance=${entranceId}&to=${month}&done=${month}`);
  return { input, refused: answer ? undoneBy(answer, "запишете обявяването") : "Системата не отговори — не е ясно дали обявяването е записано. Изпратете формата отново: то се записва само веднъж." };
}
