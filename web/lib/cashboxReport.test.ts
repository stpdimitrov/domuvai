import assert from "node:assert/strict";
import { test } from "node:test";
import { filingOf, reportRows } from "./cashboxReport.ts";
import { undone, refused } from "./refusal.ts";

const report = {
  id: "r1", entranceId: "e", auditedOn: "2026-10-05", periodFrom: "2026-01-01", periodTo: "2026-09-30", findings: "Касата е вярна.",
  documentId: "d1", filedBy: "p1", filedAt: "2026-10-06T09:00:00Z", basis: "cashbox audited", basisHash: "h", lawVersion: "l", engineVersion: "g",
};

test("PM-GOV-007 a report is listed with its audit day, period, findings, document and stamps", () => {
  const [row] = reportRows([report]);
  assert.equal(row.audited, "05.10.2026");
  assert.equal(row.period, "01.01.2026 – 30.09.2026");
  assert.equal(row.findings, "Касата е вярна.");
  assert.equal(row.document, "d1");
  assert.equal(row.stamps, "основание h · закон l · изчислител g");
});

test("PM-GOV-007 the report is sent as typed, and what is missing is left for the API to name", () => {
  const body = filingOf({ auditedOn: "2026-10-05", periodFrom: "", findings: "  вярна ", document: "d1" });
  assert.deepEqual(JSON.parse(JSON.stringify(body)), { auditedOn: "2026-10-05", findings: "вярна", documentId: "d1" });
});

test("PM-GOV-008 a filing refused to anyone but the control board or controller is shown in the API's words", () => {
  const said = "a cashbox audit is reported by the entrance's control board or controller (PM-GOV-007)";
  const shown = undone(refused({ error: { error: said, rule: "PM-GOV-008" }, response: { status: 403 } }), "подадете отчета");
  assert.ok(shown.includes(said));
});
