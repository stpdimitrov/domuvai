import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { fundFigures, gapLine, measureOf, measureRefused, yearLine, type MeasureInput } from "./fundPlan.ts";

const typed = (p: Partial<MeasureInput>): MeasureInput =>
  ({ code: " ROOF-1 ", title: " Покрив ", plannedYear: " 2028 ", cost: " 12000,50 ", passportReference: " т. 4.2 ", ...p });
const year = (y: number, opening: number, inflow: number, measures: number, gap = 0) =>
  ({ year: y, openingMinor: opening, inflowMinor: inflow, measuresMinor: measures, closingMinor: opening + inflow - measures, gapMinor: gap, underfunded: gap > 0 });

test("PM-FUND-011 a passport measure is sent as typed, its cost in whole cents, each field required", () => {
  assert.deepEqual(measureOf(typed({})), { code: "ROOF-1", title: "Покрив", plannedYear: 2028, costMinor: 1200050, passportReference: "т. 4.2" });
  for (const p of [{ code: " " }, { title: "" }, { plannedYear: "28" }, { plannedYear: "2028.5" }, { cost: "0" }, { cost: "1.234" }, { cost: "-5" }, { passportReference: "" }]) {
    assert.ok("refused" in measureOf(typed(p)), JSON.stringify(p));
  }
});

test("PM-FUND-011 the multi-year plan carries a funding gap indicator: the API's first underfunded year and largest gap", () => {
  const short = { years: [year(2026, 14500, 6000, 0), year(2027, 20500, 6000, 50000, 23500)], firstUnderfundedYear: 2027, largestGapMinor: 23500 };
  assert.equal(gapLine(short), "Недостиг от 2027: най-големият е €235,00.");
  assert.equal(yearLine(short.years[1]), "€205,00 + €60,00 − €500,00 = −€235,00 · недостиг €235,00");
  assert.equal(yearLine(short.years[0]), "€145,00 + €60,00 − €0,00 = €205,00");
  assert.equal(gapLine({ years: [year(2026, 14500, 6000, 0)], largestGapMinor: 0 }), "Недостиг няма: фондът покрива плануваните мерки до 2026.");
  // the page projects nothing: it reads the API's plan and never sums the years itself
  const page = readFileSync(new URL("../app/(console)/entrance/fund/adequacy/page.tsx", import.meta.url), "utf8");
  assert.match(page, /api\.GET\("\/api\/money\/entrances\/\{entranceId\}\/fund\/adequacy"/);
  assert.doesNotMatch(page, /\.reduce\(/);
});

test("PM-FUND-009 \"available\" is not \"balance\": both are displayed, each the API's", () => {
  const figures = fundFigures({ balanceMinor: 57000, committedMinor: 42500, availableMinor: 14500 });
  assert.deepEqual(figures, [{ label: "Салдо", value: "€570,00" }, { label: "Поети, неплатени", value: "€425,00" }, { label: "Разполагаемо", value: "€145,00" }]);
  // the API's available is shown as it came, never recomputed from the other two
  assert.equal(fundFigures({ balanceMinor: 100, committedMinor: 0, availableMinor: 7 })[2].value, "€0,07");
});

test("PM-SEC-001 who may record a measure is the API's: its 403 and 409 in its words", () => {
  assert.equal(measureRefused({ error: { error: "PM-SEC-001: kept by the manager or board" }, response: { status: 403 } }),
    "Нямате право да запишете мярка от техническия паспорт: PM-SEC-001: kept by the manager or board");
  assert.equal(measureRefused({ error: { error: "this entrance already plans a measure ROOF-1" }, response: { status: 409 } }),
    "Системата не прие това: this entrance already plans a measure ROOF-1");
});
