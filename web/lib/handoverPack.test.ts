import assert from "node:assert/strict";
import { test } from "node:test";
import { exportFailed, newestFirst, PARTS, partsIn } from "./handoverPack.ts";

const file = (part: "BOOK" | "LEDGERS", path: string) => ({ part, path, sha256: "a".repeat(64), size: 1 });

test("PM-PMC-010 the trail shows every export newest first and each file under the part the rule names", () => {
  for (const part of ["BOOK", "PROTOCOLS", "LEDGERS", "FUND_BALANCE", "CONTRACTS", "COMPLIANCE_HISTORY"]) assert.ok(PARTS[part], part);
  assert.deepEqual(newestFirst([{ id: "1" }, { id: "2" }] as never).map((p) => p.id), ["2", "1"]);
  const parts = partsIn([file("BOOK", "book/a.json"), file("LEDGERS", "ledgers/a.json"), file("BOOK", "book/b.json")]);
  assert.deepEqual(parts.map((p) => [p.label, p.files.length]), [[PARTS.BOOK, 2], [PARTS.LEDGERS, 1]]);
});

test("PM-PMC-010 a failed export is never said to be done, and an unanswered one is not said to have failed", () => {
  assert.equal(exportFailed(undefined), null);
  assert.equal(exportFailed("<b>"), null);
  assert.match(exportFailed("403")!, /Нямате право/);
  assert.match(exportFailed("500")!, /HTTP 500/);
  assert.match(exportFailed("unanswered")!, /Не е ясно/);
});
