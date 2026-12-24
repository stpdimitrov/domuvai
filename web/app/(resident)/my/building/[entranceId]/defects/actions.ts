"use server";

import { cookies } from "next/headers";
import { redirect } from "next/navigation";
import { api } from "@/lib/api/client";
import { signInMode } from "@/lib/auth/server";
import { captureOf, reportOf, type Capture } from "@/lib/myDefects";
import { ANSWER_COOKIE, ANSWER_SECONDS, encodeSaid, type Said } from "@/lib/myParticipation";
import { undoneBy, unknownOutcome } from "@/lib/refusal";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const text = (form: FormData, name: string) => (typeof form.get(name) === "string" ? (form.get(name) as string) : "");

/**
 * A resident reports a defect (WEB-116b): each photograph is stored first, as the camera made it (Rule: PM-DOC-009 —
 * the file itself goes, never re-encoded), then the report cites them. Who may, and what a report must hold, are the
 * API's; its refusal is said in its words. The answer rides back in a short-lived cookie (no client script,
 * PM-SYS-015) and the page is loaded afresh, so a reload does not report twice.
 */
// Rule: PM-MNT-014, PM-DOC-009, PM-SYS-015
export async function reportDefect(form: FormData): Promise<void> {
  const entranceId = text(form, "entrance");
  if (!UUID.test(entranceId)) redirect("/my");
  const page = `/my/building/${entranceId}/defects`;
  const said = await say(entranceId, page, form);
  const m = signInMode();
  const secure = m.kind === "signIn" && m.signIn.webUrl.startsWith("https://");
  (await cookies()).set(ANSWER_COOKIE, encodeSaid(said), { httpOnly: true, secure, sameSite: "lax", path: "/my/building", maxAge: ANSWER_SECONDS });
  redirect(page);
}

async function say(entranceId: string, page: string, form: FormData): Promise<Said> {
  const report = reportOf(text(form, "unit"), text(form, "commonPart"), text(form, "description"));
  if ("refused" in report) return { page, refused: report.refused };
  const photos: { file: File; capture: Capture }[] = [];
  for (const file of form.getAll("photo")) {
    if (!(file instanceof File) || file.size === 0) continue;
    const capture = captureOf(new Uint8Array(await file.arrayBuffer()), text(form, "capturedAt"));
    if (!capture) return { page, refused: "Снимката не носи час на заснемане: посочете кога е направена." };
    photos.push({ file, capture });
  }
  if (!photos.length) return { page, refused: "Приложете поне една снимка на дефекта." };

  const ids: string[] = [];
  for (const { file, capture } of photos) {
    const stored = await api.POST("/api/evidence/entrances/{entranceId}/documents", {
      params: { path: { entranceId }, query: { kind: "DEFECT_PHOTO", capturedAt: capture.capturedAt } },
      body: { file: file as unknown as string },       // the contract types a binary part as a string
      bodySerializer: () => { const part = new FormData(); part.append("file", file); return part; },
    }).catch(() => null);
    // no report yet either way: a photo stored without one is cited by nothing
    if (!stored?.data) return { page, refused: stored ? undoneBy(stored, "качите снимката") : "Снимката не можа да се качи и сигналът не е подаден. Опитайте отново." };
    ids.push(stored.data.id);
  }
  const r = await api.POST("/api/maintenance/entrances/{entranceId}/defect-reports", { params: { path: { entranceId } }, body: { ...report, photoDocumentIds: ids } }).catch(() => null);
  // no answer: the report may be filed — sent again it would be filed twice
  if (!r) return { page, refused: unknownOutcome("подаването на сигнала") };
  return r.data
    ? { page, done: `Сигналът е подаден. Заснемане: ${[...new Set(photos.map((p) => p.capture.said))].join(", ")}.` }
    : { page, refused: undoneBy(r, "подадете сигнал") };
}
