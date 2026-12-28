import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { firmsOf, invoiceOf, invoiceRows, issueRefused, WITHHELD } from "./firmInvoices.ts";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");
const firm = "../app/(console)/(firm)";
const page = read(`${firm}/invoices/page.tsx`);
const actions = read(`${firm}/invoices/actions.ts`);
const sidebar = read(`${firm}/FirmSidebar.tsx`);
const entrance = "11111111-1111-4111-8111-111111111111";
const typed = { entrance, billedTo: "CONDOMINIUM", period: "2026-12", description: " Такса управление ", amount: "1234,05" };

test("PM-PMC-009 the firm's series is listed with amounts from minor units, its own numbers and entrance names", () => {
  const [row, unnamed] = invoiceRows([
    { invoiceId: "a", number: 1, entranceId: entrance, billedTo: "ASSOCIATION", period: "2026-12", description: "x", amountMinor: 123405, issuedOn: "2026-12-27" },
    { invoiceId: "b", number: 2, entranceId: "gone", billedTo: "CONDOMINIUM", period: "2026-12", description: "y", amountMinor: 7, issuedOn: "2026-12-27" },
  ], { [entrance]: "вх. А" });
  assert.deepEqual([row.number, row.entrance, row.amount, row.billedTo, row.issuedOn], [1, "вх. А", "€1.234,05", "Сдружението на собствениците", "27.12.2026"]);
  assert.deepEqual([unnamed.entrance, unnamed.amount], ["gone", "€0,07"]);
  assert.match(page, /api\.GET\("\/api\/money\/firms\/\{firmId\}\/invoices"/);
  assert.doesNotMatch(read("./firmInvoices.ts") + page + actions, /parseFloat|toFixed|\/ 100/);
});

test("PM-SEC-010 a description withheld because its key is gone is marked, the amount and number kept", () => {
  const [row] = invoiceRows([
    { invoiceId: "a", number: 2, entranceId: entrance, billedTo: "CONDOMINIUM", period: "2026-12", amountMinor: 8000, issuedOn: "2026-12-27", descriptionWithheld: true },
  ], {});
  assert.deepEqual([row.number, row.amount, row.description], [2, "€80,00", WITHHELD]);
});

test("PM-PMC-009 the firm is read from the entrance's mandate, never typed", () => {
  assert.deepEqual(firmsOf([{ partyId: "f" }, { partyId: null }, {}, { partyId: "f" }]), ["f"]);
  assert.match(actions, /const firmId = contract\.data\.partyId;/);
  assert.doesNotMatch(page, /name: "firm/);
});

test("PM-PMC-009 the amount is sent as integer minor units and a refusal is shown verbatim, the form kept", () => {
  assert.deepEqual(invoiceOf(typed), { entranceId: entrance, billedTo: "CONDOMINIUM", period: "2026-12", description: "Такса управление", amountMinor: 123405 });
  for (const name of Object.keys(typed)) assert.ok("refused" in invoiceOf({ ...typed, [name]: "" }), name);
  assert.ok("refused" in invoiceOf({ ...typed, period: "2026-13" }));
  const words = "firm f holds no mandate in force: it invoices only an entrance it manages (PM-PMC-009)";
  assert.ok(issueRefused({ error: { error: words }, response: { status: 409 } }).includes(words));
  assert.match(actions, /return \{ input, refused: answer \? issueRefused\(answer\)/);
});

test("PM-PMC-014 a self-managed deployment sees no invoicing", () => {
  assert.match(sidebar, /href: "\/invoices", firmOnly: true/);
  assert.match(page, /if \(!\(await isProfessional\(\)\)\) return/);
});
