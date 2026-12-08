import "server-only";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { unansweredBy } from "@/lib/refusal";
import { certificateLine, signatory, type Certificate, type Office } from "@/lib/certificate";

/** The entrance's mandates on a day — what names a certificate's signatory; none when they cannot be read. */
async function officesOn(entranceId: string, on: string): Promise<Office[] | undefined> {
  const answer = await reach(() => api.GET("/api/identity/entrances/{entranceId}/mandates", { params: { path: { entranceId }, query: { on } } }));
  return answer?.data;
}

/** Rule: PM-DEBT-007 — the signatory of each certificate, by name and office on the day it was issued, the mandates read once a day. */
// Rule: PM-DEBT-007
export async function signatories(entranceId: string, issued: Certificate[]): Promise<Map<string, string>> {
  const days = [...new Set(issued.map((c) => c.issuedOn))];
  const offices = new Map(await Promise.all(days.map(async (d) => [d, await officesOn(entranceId, d)] as const)));
  return new Map(issued.map((c) => [c.certificateId, signatory(c.issuedBy, offices.get(c.issuedOn))]));
}

/** Rule: PM-DEBT-007 — a unit's certificates as the API lists them, the latest first, each a line; or the API's refusal. */
// Rule: PM-DEBT-007
export async function unitCertificates(entranceId: string, unitId: string): Promise<{ issued: { id: string; line: string }[]; unread?: string }> {
  const answer = await reach(() =>
    api.GET("/api/money/entrances/{entranceId}/units/{unitId}/obligation-certificates", { params: { path: { entranceId, unitId } } }));
  if (!answer?.data) return { issued: [], unread: unansweredBy(answer, "удостоверенията на обекта") };
  const signed = await signatories(entranceId, answer.data);
  return { issued: answer.data.map((c) => ({ id: c.certificateId, line: certificateLine(c, signed.get(c.certificateId) ?? "") })) };
}
