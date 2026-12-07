import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { eur } from "./money.ts";
import { remissionMarkLine, remissionMarkOf, remissionOf, remissionText, remitRowsOf, TYPED_ROWS, type RemissionInput } from "./remission.ts";

const typed = (r: Partial<RemissionInput>): RemissionInput =>
  ({ unit: "u-1", amount: "80", decision: "d-1", valueDate: "2026-12-07", ...r });

test("PM-DEBT-010 a remission is recorded only against the decision it cites, in minor units, never without one", () => {
  assert.deepEqual(remissionOf(typed({})), { unitId: "u-1", amountMinor: 8000, decisionId: "d-1", valueDate: "2026-12-07" });
  assert.equal((remissionOf(typed({ amount: "12,05" })) as { amountMinor: number }).amountMinor, 1205);
  assert.match((remissionOf(typed({ decision: " " })) as { refused: string }).refused, /PM-DEBT-010/);
  for (const amount of ["", "1,234", "-5", "1e3"]) assert.ok("refused" in remissionOf(typed({ amount })), amount);
  assert.ok("refused" in remissionOf(typed({ unit: "" })));
  assert.ok("refused" in remissionOf(typed({ valueDate: "" })));
});

test("PM-DEBT-010 a recorded remission is said as remitted, with its decision — never as a payment", () => {
  const said = remissionText({ valueDate: "2026-12-07", decisionId: "d-1", amountMinor: 8000 }, eur);
  assert.equal(said, "07.12.2026 · опростено €80,00 · по решение d-1");
  assert.doesNotMatch(said, /плат/);
});

const U1 = "11111111-1111-4111-8111-111111111111";
const U2 = "22222222-2222-4222-8222-222222222222";
const source = (f: string) => readFileSync(new URL(`../app/(console)/${f}`, import.meta.url), "utf8");
const after = (code: string, head: string) => code.slice(code.indexOf(head));

test("PM-DEBT-010 a decision's remission mark names the units picked, each once, a ceiling in minor units only where voted; nothing picked is no mark", () => {
  assert.deepEqual(remissionMarkOf([{ unit: "", ceiling: "" }, { unit: "", ceiling: " " }]), {});   // no mark: the body carries none
  assert.deepEqual(remissionMarkOf([{ unit: ` ${U1} `, ceiling: "" }, { unit: "", ceiling: "" }, { unit: U2, ceiling: "80,5" }]),
    { mark: { units: [{ unitId: U1 }, { unitId: U2, ceilingMinor: 8050 }] } });
  // a ceiling with no unit, a unit that is no id, a unit twice, a ceiling that is not an amount: refused before any call
  for (const rows of [[{ unit: "", ceiling: "10" }], [{ unit: "ап. 5", ceiling: "" }], [{ unit: U1, ceiling: "" }, { unit: U1, ceiling: "5" }], [{ unit: U1, ceiling: "1,234" }], [{ unit: U1, ceiling: "-5" }]]) {
    assert.ok("refused" in remissionMarkOf(rows), JSON.stringify(rows));
  }
  // the rows as the form names them, as many as it says, never past the bound
  const form: Record<string, string> = { remitRows: "2", "remitUnit.0": U1, "remitCeiling.0": "", "remitUnit.1": "", "remitCeiling.1": "3", "remitUnit.2": U2 };
  assert.deepEqual(remitRowsOf((n) => form[n] ?? ""), [{ unit: U1, ceiling: "" }, { unit: "", ceiling: "3" }]);
  assert.equal(remitRowsOf(() => "").length, 0);
  assert.equal(remitRowsOf((n) => (n === "remitRows" ? "1e9" : "")).length, 2000);
  assert.ok(TYPED_ROWS > 0);
});

test("PM-DEBT-010 a stored remission mark is shown unit by unit, by the book's designation where read, with its ceiling or none voted", () => {
  const mark = { units: [{ unitId: U1, ceilingMinor: 8000 }, { unitId: U2 }] };
  assert.equal(remissionMarkLine(mark, (id) => (id === U1 ? "ап. 5" : undefined)), `ап. 5 · до €80,00; ${U2} · без гласуван таван`);
});

test("PM-DEBT-010 the close-item and paper-decision forms send the mark as remissionMarkOf builds it, checked before the call, and show it on the decision", () => {
  for (const [file, call] of [["entrance/assembly/actions.ts", "export async function closeItem"], ["entrance/paper-decisions/actions.ts", "export async function record"]]) {
    const action = after(source(file), call);
    assert.ok(action.indexOf('"refused" in remission') > 0 && action.indexOf('"refused" in remission') < action.indexOf("api.POST"), file);
    assert.match(action, /remission: remission\.mark/, file);
  }
  assert.match(source("entrance/assembly/CloseForm.tsx"), /<RemissionFields units=\{units\} unread=\{unread\} values=\{state\.values\} \/>/);
  assert.match(source("entrance/paper-decisions/PaperDecisionForm.tsx"), /<RemissionFields units=\{units\} unread=\{unread\} values=\{v\} \/>/);
  const fields = source("RemissionFields.tsx");
  for (const name of ["remitRows", "remitUnit.${n}", "remitCeiling.${n}"]) assert.ok(fields.includes(`name=${name === "remitRows" ? '"remitRows"' : `{\`${name}\`}`}`), name);
  assert.match(fields, /type="checkbox" name=\{`remitUnit\.\$\{n\}`\} value=\{u\.id\}/);   // picked from the book's units
  for (const page of ["entrance/assembly/page.tsx", "entrance/paper-decisions/page.tsx"]) assert.match(source(page), /api\.GET\("\/api\/registry\/entrances\/\{entranceId\}\/units"/, page);
  assert.match(source("entrance/assembly/page.tsx"), /\{d\.remission && .*remissionMarkLine\(d\.remission, designation\)/);
  assert.match(source("entrance/paper-decisions/PaperRecord.tsx"), /\{decision\.remission && .*remissionMarkLine\(decision\.remission, designation\)/);
});
