import "server-only";
import type { Field } from "@/app/(console)/ActForm";
import { citedDocument, documentsOf } from "./documents";

/** The two fields of a certificate in a form: a stored one picked, or a file uploaded now. */
// Rule: PM-DOC-002
export async function certificateFields(entranceId: string): Promise<{ fields: Field[]; refused?: string }> {
  const { offers, refused } = await documentsOf(entranceId, "CERTIFICATE");
  return { fields: [{ name: "document", label: "Съхранен документ", options: offers }, { name: "file", label: "или качете нов (PDF или снимка)", type: "file" }], refused };
}

// Rule: PM-DOC-001, PM-DOC-002
export const certificateOf = (entranceId: string, input: Record<string, string>, form: FormData, page: string) =>
  citedDocument(entranceId, input, form, { kind: "CERTIFICATE" }, page);
