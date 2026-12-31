import { NextResponse, type NextRequest } from "next/server";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { unansweredBy } from "@/lib/refusal";

export const dynamic = "force-dynamic";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const PLAIN = { "content-type": "text/plain; charset=utf-8", "cache-control": "no-store" };

/**
 * The ballot document an absent owner signs with a qualified electronic signature (WEB-164), as the API generates it,
 * passed on as a download byte for byte — the signature is over its SHA-256. Who may have it, and on which item, is
 * the API's (Rule: PM-GA-018, PM-GA-017, PM-SEC-001); a refusal is answered with its status and in its words.
 */
// Rule: PM-GA-018
// Rule: PM-SEC-001
export async function GET(request: NextRequest) {
  const q = (name: string) => (request.nextUrl.searchParams.get(name) ?? "").trim();
  const [entranceId, assemblyId, itemId, ownerPartyId, choice] = ["entrance", "assembly", "item", "ownerPartyId", "choice"].map(q);
  if (![entranceId, assemblyId, itemId, ownerPartyId].every((id) => UUID.test(id))) return new NextResponse("Точката или собственикът не са посочени.", { status: 400, headers: PLAIN });

  const answer = await reach(() => api.GET("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/absentee-ballots/document",
    { params: { path: { entranceId, assemblyId, itemId }, query: { ownerPartyId, choice } } }));
  if (answer?.data) {
    return new NextResponse(answer.data.document, {
      headers: { ...PLAIN, "content-disposition": `attachment; filename="ballot-${ownerPartyId}-${choice.replace(/[^A-Z]/g, "")}.txt"`, "x-content-type-options": "nosniff" },
    });
  }
  return new NextResponse(unansweredBy(answer, "бюлетината за подписване"), { status: answer ? answer.response.status : 502, headers: PLAIN });
}
