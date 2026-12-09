import assert from "node:assert/strict";
import { test } from "node:test";
import { entryOf, entryRefused, registrationBanner } from "./pmRegistration.ts";

const answer = (status: number, error?: unknown, data?: unknown) => ({ data, error, response: { status } });
const MANDATE = "11111111-2222-3333-4444-555555555555";
const entry = { entryId: MANDATE, mandateId: MANDATE, traderEik: "123456789", registerNo: "ПУ-0042", validUntil: "2026-11-30", recordedAt: "2026-01-05T10:00:00Z" };
const standing = (pmRegistration?: string, withEntry = false) =>
  answer(200, undefined, { on: "2026-12-09", ...(pmRegistration && { pmRegistration, mandateId: MANDATE }), ...(withEntry && { entry }) });

test("PM-PMC-001 company profile without a valid registration shows a blocking banner", () => {
  assert.deepEqual(registrationBanner(standing("MISSING")), { missing: true });
  assert.deepEqual(registrationBanner(standing("EXPIRED", true)), { expired: { registerNo: "ПУ-0042", validUntil: "2026-11-30" } });
});

test("PM-PMC-001 no banner while the registration is valid, nor where no firm runs the entrance", () => {
  assert.equal(registrationBanner(standing("VALID", true)), null);
  assert.equal(registrationBanner(standing()), null);   // no status: self-managed
});

test("PM-PMC-001 a status not read is a failure, never taken for valid", () => {
  const forbidden = registrationBanner(answer(403, { error: "the firm's register entry is read by whoever reads the entrance's mandates", rule: "PM-SEC-001" }));
  assert.ok("failed" in forbidden! && forbidden.failed.startsWith("Нямате право") && forbidden.failed.includes("PM-SEC-001"));
  assert.ok("failed" in registrationBanner(null)!);
  assert.ok("failed" in registrationBanner(answer(200, undefined, { on: "2026-12-09", pmRegistration: "EXPIRED" }))!);   // expired with no entry named
  assert.ok("failed" in registrationBanner(answer(200, undefined, { on: "2026-12-09", pmRegistration: "SOMETHING" }))!);
});

test("PM-PMC-001 the entry is sent as typed on the mandate named; an empty field is left for the API to refuse", () => {
  assert.deepEqual(entryOf({ mandate: ` ${MANDATE} `, traderEik: " 123456789 ", registerNo: "ПУ-0042", validUntil: "2026-11-30" }),
    { mandateId: MANDATE, body: { traderEik: "123456789", registerNo: "ПУ-0042", validUntil: "2026-11-30" } });
  assert.deepEqual(entryOf({ mandate: MANDATE, traderEik: "", registerNo: "12", validUntil: "" }), { mandateId: MANDATE, body: { registerNo: "12" } });
  assert.ok("refused" in entryOf({ mandate: "not-an-id", traderEik: "123456789", registerNo: "1", validUntil: "2026-11-30" }));
});

test("PM-PMC-001 another office's mandate is refused in the API's words, led by the rule", () => {
  const said = entryRefused(answer(400, { error: "only the firm's own mandate (PMC) carries an entry in the register of professional managers (PM-PMC-001)", rule: "PM-PMC-001" }));
  assert.ok(said.startsWith("Системата не прие това") && said.includes("PM-PMC-001"));
  assert.ok(entryRefused(answer(403, { error: "a register entry is recorded by the deployment's administrator", rule: "PM-SEC-001" })).startsWith("Нямате право"));
});
