import assert from "node:assert/strict";
import { test } from "node:test";
import { isNoRun, monthShown } from "./complianceMonth.ts";

const NOW = "2026-11";
// two entrances' lists as the API serves them, newest first, one month shared
const ISSUED = ["2026-09", "2026-03", "2026-07", "2026-03"];

test("PM-BOOK-012 with no month asked, the report opens on the newest issued month of any entrance", () => {
  assert.deepEqual(monthShown(undefined, ISSUED, NOW), { period: "2026-09", before: "2026-07" });
  assert.equal(monthShown(undefined, ["2025-12", "2026-01"], NOW).period, "2026-01");
});

test("PM-BOOK-012 with no run issued at all, it opens on this month and offers no other", () => {
  assert.deepEqual(monthShown(undefined, [], NOW), { period: NOW });
});

test("PM-BOOK-012 a month asked for is shown as asked, issued or not", () => {
  assert.equal(monthShown("2020-01", ISSUED, NOW).period, "2020-01");
  assert.equal(monthShown("2027-05", [], NOW).period, "2027-05");
});

test("PM-BOOK-012 the months offered are the nearest issued ones on each side, not the calendar's", () => {
  assert.deepEqual(monthShown("2026-07", ISSUED, NOW), { period: "2026-07", before: "2026-03", after: "2026-09" });
  assert.deepEqual(monthShown("2026-05", ISSUED, NOW), { period: "2026-05", before: "2026-03", after: "2026-07" });
  assert.deepEqual(monthShown("2020-01", ISSUED, NOW), { period: "2020-01", after: "2026-03" });
  assert.deepEqual(monthShown("2026-10", ISSUED, NOW), { period: "2026-10", before: "2026-09" });
});

test("PM-BOOK-012 an entrance with no run is told by the 404's code NO_RUN, whatever its words", () => {
  assert.equal(isNoRun(404, { code: "NO_RUN", error: "anything at all" }), true);
  assert.equal(isNoRun(404, { code: "NO_ENTRANCE", error: "no entrance x" }), false);
  assert.equal(isNoRun(404, { error: "entrance x has no charge run issued for 2026-09" }), false);
  assert.equal(isNoRun(403, { code: "NO_RUN" }), false);
  for (const body of [undefined, null, "NO_RUN"]) assert.equal(isNoRun(404, body), false);
});
