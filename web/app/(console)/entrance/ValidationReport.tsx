/**
 * The stored validation report of a signed document (WEB-150), downloaded through this site's own route: nothing is
 * shown for a document that carries none. The report is the one kept at signing time, never recomputed.
 */
// Rule: PM-DOC-008
export default function ValidationReport({ entrance, doc }: { entrance: string; doc?: { id: string; signatureReport?: unknown } }) {
  if (!doc?.signatureReport) return null;
  return <> · <a href={`/entrance/signature-report?entrance=${entrance}&document=${doc.id}`} download>доклад за валидиране</a></>;
}
