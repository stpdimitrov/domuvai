import "server-only";
import { revalidatePath } from "next/cache";
import { api, type Schemas } from "@/lib/api/client";
import { reach } from "@/lib/console";
import { docLabel } from "@/lib/compliance";
import { undoneBy, unansweredBy, unknownOutcome } from "@/lib/refusal";

type Kind = Schemas["StoredDocument"]["kind"];

/** The entrance's stored documents, of one kind or all, as a select offers them. */
// Rule: PM-DOC-001, PM-DOC-002
export async function documentsOf(entranceId: string, kind?: Kind) {
  const listed = await reach(() => api.GET("/api/evidence/entrances/{entranceId}/documents", { params: { path: { entranceId }, query: kind ? { kind } : {} } }));
  return {
    offers: (listed?.data ?? []).map((d) => ({ value: d.id, label: docLabel(d) })),
    refused: listed?.data ? undefined : unansweredBy(listed, "съхранените документи"),
  };
}

/** The files a form field sent; an empty file input sends an empty one. */
export const filesOf = (form: FormData, name = "file") => form.getAll(name).filter((f): f is File => f instanceof File && f.size > 0);

/** One file stored as it is (Rule: PM-DOC-009 — never re-encoded); the upload's refusal is the API's, in its words. */
// Rule: PM-DOC-001, PM-DOC-002
export async function storeDocument(entranceId: string, file: File, query: { kind: Kind; capturedAt?: string; paperLocation?: string; paperCustodian?: string }, page: string,
  breach?: Schemas["BreachUpload"])
  : Promise<{ id: string } | { refused: string }> {
  const stored = await reach(() => api.POST("/api/evidence/entrances/{entranceId}/documents", {
    params: { path: { entranceId }, query },
    body: { file: file as unknown as string },       // the contract types a binary part as a string
    bodySerializer: () => {
      const part = new FormData();
      part.append("file", file);
      if (breach) part.append("breach", new Blob([JSON.stringify(breach)], { type: "application/json" }));   // Rule: PM-DOC-004 — in the body, never the address
      return part;
    },
  }));
  if (!stored?.data) return { refused: stored ? undoneBy(stored, "качите документа") : unknownOutcome("качването на документа") };
  revalidatePath(page);
  return { id: stored.data.id };
}

/**
 * The document a form cites: the file sent with it, stored first, else the one picked. A stored one stays picked in
 * `input` when the write that follows is refused, so the file is not sent twice.
 */
// Rule: PM-DOC-001, PM-DOC-002
export async function citedDocument(entranceId: string, input: Record<string, string>, form: FormData, query: Parameters<typeof storeDocument>[2], page: string)
  : Promise<{ id: string } | { refused: string }> {
  const [file] = filesOf(form);
  if (!file) return input.document ? { id: input.document } : { refused: "Изберете съхранен документ или качете файл." };
  const stored = await storeDocument(entranceId, file, query, page);
  if ("id" in stored) input.document = stored.id;
  return stored;
}
