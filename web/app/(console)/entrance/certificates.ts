import "server-only";
import { revalidatePath } from "next/cache";
import { api } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { undoneBy, unansweredBy, unknownOutcome } from "@/lib/refusal";
import { sofiaLocal } from "@/lib/sofia";
import { dayOf } from "@/lib/registers";
import type { Field } from "@/app/(console)/ActForm";

/** The two fields of a certificate in a form: a stored one picked, or a file uploaded now. */
// Rule: PM-DOC-002
export async function certificateFields(entranceId: string): Promise<{ fields: Field[]; refused?: string }> {
  const listed = await reach(() => api.GET("/api/evidence/entrances/{entranceId}/documents", { params: { path: { entranceId }, query: { kind: "CERTIFICATE" } } }));
  const stored = (listed?.data ?? []).map((d) => ({ value: d.id, label: `${dayOf(sofiaLocal(d.storedAt).slice(0, 10))} · ${d.mediaType.split("/")[1]} · ${d.id.slice(0, 8)}` }));
  return {
    fields: [
      { name: "document", label: "Съхранен документ", options: stored },
      { name: "file", label: "или качете нов (PDF или снимка)", type: "file" },
    ],
    refused: listed?.data ? undefined : unansweredBy(listed, "съхранените документи"),
  };
}

/**
 * The document a form cites: the file sent with it, stored first as it is, else the one picked. A stored one stays
 * picked when the write that follows is refused, so the file is not sent twice.
 */
// Rule: PM-DOC-001, PM-DOC-002
export async function certificateOf(entranceId: string, input: Record<string, string>, form: FormData, page: string): Promise<{ id: string } | { refused: string }> {
  const file = form.get("file");
  if (!(file instanceof File) || file.size === 0) {
    return input.document ? { id: input.document } : { refused: "Изберете съхранен документ или качете файл." };
  }
  const stored = await reach(() => api.POST("/api/evidence/entrances/{entranceId}/documents", {
    params: { path: { entranceId }, query: { kind: "CERTIFICATE" } },
    body: { file: file as unknown as string },       // the contract types a binary part as a string
    bodySerializer: () => { const part = new FormData(); part.append("file", file); return part; },
  }));
  if (!stored?.data) return { refused: stored ? undoneBy(stored, "качите документа") : unknownOutcome("качването на документа") };
  input.document = stored.data.id;
  revalidatePath(page);
  return { id: stored.data.id };
}
