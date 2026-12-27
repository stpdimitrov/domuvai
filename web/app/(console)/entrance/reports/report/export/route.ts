import { NextResponse, type NextRequest } from "next/server";
import { api } from "@/lib/api/client";
import { isPeriod, reach } from "@/lib/console";
import { unansweredBy } from "@/lib/refusal";

export const dynamic = "force-dynamic";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const PLAIN = { "content-type": "text/plain; charset=utf-8", "cache-control": "no-store" };

/**
 * A month's export (WEB-145), read here with the person's own token and passed on as a download: the browser is given no
 * token and no address of the API. Rule: PM-SYS-012 — the bytes are the API's, the snapshot in force as stored; the
 * content type is the API's, and its file name where it gives one. Rule: PM-SEC-002 — who may read it is the API's; a
 * refusal is answered with its status and in its words.
 */
// Rule: PM-SYS-012, PM-SEC-002
export async function GET(request: NextRequest) {
  const entranceId = request.nextUrl.searchParams.get("entrance") ?? "";
  const month = request.nextUrl.searchParams.get("month") ?? undefined;
  if (!UUID.test(entranceId) || !isPeriod(month)) return new NextResponse("Входът или месецът не е посочен.", { status: 400, headers: PLAIN });

  const answer = await reach(() =>
    api.GET("/api/money/entrances/{entranceId}/monthly-reports/{month}/export", { params: { path: { entranceId, month } }, parseAs: "arrayBuffer" }));
  if (answer?.response.ok && answer.data) {
    return new NextResponse(answer.data as unknown as ArrayBuffer, {
      headers: {
        "content-type": answer.response.headers.get("content-type") ?? "application/json",
        "content-disposition": answer.response.headers.get("content-disposition") ?? `attachment; filename="report-${month}.json"`,
        "cache-control": "no-store",
      },
    });
  }
  return new NextResponse(unansweredBy(answer, "експорта на отчета"), { status: answer ? answer.response.status : 502, headers: PLAIN });
}
