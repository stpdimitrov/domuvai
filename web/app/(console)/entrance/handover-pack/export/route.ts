import { NextResponse, type NextRequest } from "next/server";
import { api } from "@/lib/api/client";
import { signInMode } from "@/lib/auth/server";
import { reach } from "@/lib/console";

export const dynamic = "force-dynamic";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * The one export action (WEB-115): the API makes the pack, records who exported it, and its archive is passed to the
 * browser as a download — a route and not a server action, which cannot answer with a file. A POST from this site's
 * own pages only, as a server action checks it: another site cannot make a signed-in person export. Who may export is
 * the API's; with no archive, back to the page with the API's status and nothing else.
 */
// Rule: PM-PMC-010, PM-SEC-001
export async function POST(request: NextRequest) {
  const m = signInMode();
  if (m.kind === "signIn" && request.headers.get("origin") !== m.signIn.webUrl) return new NextResponse(null, { status: 403 });
  const entranceId = (await request.formData()).get("entrance");
  if (typeof entranceId !== "string" || !UUID.test(entranceId)) return new NextResponse(null, { status: 400 });

  const answer = await reach(() => api.POST("/api/evidence/entrances/{entranceId}/handover-packs", { params: { path: { entranceId } }, parseAs: "arrayBuffer" }));
  if (answer?.response.ok && answer.data) {
    return new NextResponse(answer.data as unknown as ArrayBuffer, {
      headers: {
        "content-type": "application/zip",
        "content-disposition": answer.response.headers.get("content-disposition") ?? 'attachment; filename="handover.zip"',
        "cache-control": "no-store",
      },
    });
  }
  const location = `/entrance/handover-pack?entrance=${entranceId}&failed=${answer ? answer.response.status : "unanswered"}`;
  return new NextResponse(null, { status: 303, headers: { location, "cache-control": "no-store" } });
}
