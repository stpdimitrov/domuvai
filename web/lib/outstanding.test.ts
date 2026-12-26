import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { openWorks, planLines } from "./outstanding.ts";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");

const item = (seq: number, plannedYear: number) => ({ seq, plannedYear, commonPart: `част ${seq}`, works: "REPAIR", worksClass: "NECESSARY", estimateMinor: 100 }) as const;
const version = (n: number, items: ReturnType<typeof item>[]) => ({ version: n, fromYear: 2025, toYear: 2028, adoptedOn: "2025-03-01", items }) as never;

test("PM-ORG-012 the plan in force is the version the API names, with every item by year, past years kept", () => {
  const shown = planLines({ entranceId: "e", on: "2026-12-26", inForce: 1, years: [], versions: [version(1, [item(1, 2028), item(2, 2025)]), version(2, [item(9, 2027)])] })!;
  assert.equal(shown.title, "Редакция 1, 2025–2028 г., приета на 01.03.2025");
  assert.deepEqual(shown.items.map((i) => i.key), [2, 1]);
  assert.match(shown.items[0].text, /^2025 г\. · част 2 — .*€1,00$/);
  assert.equal(planLines({ entranceId: "e", on: "2026-12-26", years: [], versions: [] }), null);
});

test("PM-ORG-012 every work not completed is shown, escalated and under warranty too", () => {
  const all = ["RAISED", "TAKEN", "APPROVED", "ESCALATED", "COMPLETED", "CONTRACTOR_WARRANTY"] as const;
  const orders = all.map((status) => ({ workOrderId: status, status, workClass: "URGENT" as const, description: "покрив", raisedOn: "2026-11-02", history: [], route: {} as never }));
  assert.deepEqual(openWorks(orders).map((w) => w.id), all.filter((s) => s !== "COMPLETED"));
  assert.match(openWorks(orders)[0].state, /02\.11\.2026$/);
});

test("PM-ORG-012 both onboarding screens read the plan and the works, and a refused read is said, never shown as none", () => {
  for (const file of ["../app/(resident)/my/building/[entranceId]/page.tsx", "../app/(console)/entrance/binding-decisions/page.tsx"]) {
    const page = read(file);
    assert.match(page, /api\.GET\("\/api\/maintenance\/entrances\/\{entranceId\}\/repair-plans"/);
    assert.match(page, /api\.GET\("\/api\/maintenance\/entrances\/\{entranceId\}\/work-orders"/);
    assert.match(page, /!plans\?\.data \? /);
    assert.match(page, /!works\?\.data \? /);
  }
});
