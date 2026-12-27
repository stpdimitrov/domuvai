import { NextResponse, type NextRequest } from "next/server";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { unansweredBy } from "@/lib/refusal";

export const dynamic = "force-dynamic";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const PLAIN = { "content-type": "text/plain; charset=utf-8", "cache-control": "no-store" };

/**
 * A signed document's validation report (WEB-150), read with the person's own token and passed on as a download: the
 * browser gets no token and no address of the API. Rule: PM-DOC-008 — the bytes, type and file name are the API's.
 * Rule: PM-SEC-001 — who may read it is the API's; a refusal is answered with its status and in its words.
 */
// Rule: PM-DOC-008, PM-SEC-001
export async function GET(request: NextRequest) {
  const entranceId = request.nextUrl.searchParams.get("entrance") ?? "";
  const documentId = request.nextUrl.searchParams.get("document") ?? "";
  if (!UUID.test(entranceId) || !UUID.test(documentId)) return new NextResponse("Входът или документът не е посочен.", { status: 400, headers: PLAIN });

  const answer = await reach(() => api.GET("/api/evidence/entrances/{entranceId}/documents/{documentId}/signature-report",
    { params: { path: { entranceId, documentId } }, parseAs: "arrayBuffer" }));
  if (answer?.response.ok && answer.data) {
    return new NextResponse(answer.data as unknown as ArrayBuffer, {
      headers: {
        "content-type": answer.response.headers.get("content-type") ?? "application/octet-stream",
        "content-disposition": answer.response.headers.get("content-disposition") ?? `attachment; filename="${documentId}-signature-report"`,
        "x-content-type-options": "nosniff",
        "cache-control": "no-store",
      },
    });
  }
  return new NextResponse(unansweredBy(answer, "доклада за валидиране"), { status: answer ? answer.response.status : 502, headers: PLAIN });
}
