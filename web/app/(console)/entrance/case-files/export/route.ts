import { NextResponse, type NextRequest } from "next/server";
import { api } from "@/lib/api/client";
import { signInMode } from "@/lib/auth/server";
import { exportQuery, packRefusal, REFUSAL_COOKIE } from "@/lib/caseFile";
import { reach } from "@/lib/console";
import { undoneBy, unknownOutcome } from "@/lib/refusal";

export const dynamic = "force-dynamic";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const PAGE = "/entrance/case-files";

/**
 * The case file export (WEB-146): the API bundles and logs it, and its archive is passed to the browser as a download —
 * a route, as for the handover pack, since a server action cannot answer with a file. A POST from this site's own pages
 * only. A refusal goes back to the page with the API's words and the form as typed.
 */
// Rule: PM-DOC-006, PM-SEC-001, PM-SEC-004
export async function POST(request: NextRequest) {
  const m = signInMode();
  if (m.kind === "signIn" && request.headers.get("origin") !== m.signIn.webUrl) return new NextResponse(null, { status: 403 });
  const form = await request.formData();
  const text = (name: string) => { const v = form.get(name); return typeof v === "string" ? v : ""; };
  const [entranceId, matter, entityRef] = [text("entrance"), text("matter"), text("entityRef")];
  if (!UUID.test(entranceId)) return new NextResponse(null, { status: 400 });

  const answer = await reach(() => api.POST("/api/evidence/entrances/{entranceId}/case-files",
    { params: { path: { entranceId }, query: exportQuery(matter, entityRef) }, parseAs: "arrayBuffer" }));
  if (answer?.response.ok && answer.data) {
    return new NextResponse(answer.data as unknown as ArrayBuffer, {
      headers: {
        "content-type": "application/zip",
        "content-disposition": answer.response.headers.get("content-disposition") ?? 'attachment; filename="case-file.zip"',
        "cache-control": "no-store",
      },
    });
  }
  const refused = answer ? undoneBy(answer, "изтеглите преписката") : unknownOutcome("изтеглянето на преписката");
  const back = new NextResponse(null, { status: 303, headers: { location: `${PAGE}?entrance=${entranceId}&failed=1`, "cache-control": "no-store" } });
  back.cookies.set(REFUSAL_COOKIE, packRefusal({ entrance: entranceId, matter, entityRef, refused }), { httpOnly: true, sameSite: "lax", maxAge: 60, path: PAGE });
  return back;
}
