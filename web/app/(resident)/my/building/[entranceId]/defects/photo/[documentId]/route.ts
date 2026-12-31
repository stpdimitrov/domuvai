import { api } from "@/lib/api/client";
import { occupantOnly, occupantRefusal } from "@/lib/occupant";
import { ownPhoto, SHOWN_PHOTO } from "@/lib/myDefects";
import { unansweredBy } from "@/lib/refusal";

const said = (text: string, status: number) =>
  new Response(text, { status, headers: { "content-type": "text/plain; charset=utf-8", "cache-control": "no-store" } });

/**
 * Rule: PM-MNT-014, PM-SEC-002 — a photograph of one's own defect report, passed on from `api` with the signed-in
 * person's token. Only a document that one of their reports names is asked for; the API decides both reads.
 */
// Rule: PM-MNT-014, PM-SEC-002
export async function GET(_: Request, { params }: { params: Promise<{ entranceId: string; documentId: string }> }) {
  const { entranceId, documentId } = await params;
  // Rule: PM-SEC-002 — an occupant of this entrance and nothing more asks for neither read below
  const held = await api.GET("/api/registry/me/units", {}).catch(() => null);
  if (occupantOnly(held?.data, { entranceId })) return said(occupantRefusal("снимката"), 403);
  const mine = await api.GET("/api/maintenance/entrances/{entranceId}/defect-reports/mine", { params: { path: { entranceId } } }).catch(() => null);
  if (!mine?.data) return said(unansweredBy(mine, "сигналите ви"), mine?.response.status ?? 502);
  if (!ownPhoto(mine.data, documentId)) return said("Няма такава снимка към вашите сигнали.", 404);
  const photo = await api.GET("/api/evidence/entrances/{entranceId}/documents/{documentId}/content", { params: { path: { entranceId, documentId } }, parseAs: "arrayBuffer" }).catch(() => null);
  if (!photo?.data) return said(unansweredBy(photo, "снимката"), photo?.response.status ?? 502);
  const type = photo.response.headers.get("content-type") ?? "";
  if (!SHOWN_PHOTO.test(type)) return said("Файлът не е снимка, която може да се покаже тук.", 415);
  return new Response(photo.data as unknown as ArrayBuffer, { headers: { "content-type": type, "x-content-type-options": "nosniff", "cache-control": "private, no-store" } });
}
