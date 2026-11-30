import assert from "node:assert/strict";
import { test } from "node:test";
import { dayAsked, FIELDS, inPlaceOfVersions, NOT_KNOWN, recordOf, recordRefused, standingNotice, typedOf } from "./houseRules.ts";

const typed = { text: "Тишина от 22:00.", protocolRef: "Протокол № 4", adoptedOn: "2026-03-12", inForceFrom: "2026-04-01" };
const answer = (status: number, error?: unknown, data?: unknown) => ({ data, error, response: { status } });

test("PM-GOV-017 the record is the four fields as typed, the adopting protocol among them", () => {
  assert.deepEqual([...FIELDS].sort(), Object.keys(typed).sort());
  assert.deepEqual(recordOf(typedOf((name) => typed[name as keyof typeof typed])), typed);
});

test("PM-GOV-017 the text is sent as typed, its line breaks as typed; only the other fields are trimmed", () => {
  const posted: Record<string, string> = { text: "  Чл. 1.\r\n\r\n  а) тишина  \r\n", protocolRef: "  Протокол № 4 " };
  const got = typedOf((name) => posted[name]);
  assert.equal(got.text, "  Чл. 1.\n\n  а) тишина  \n");
  assert.equal(got.protocolRef, "Протокол № 4");
  assert.equal(got.adoptedOn, "");
});

test("PM-GOV-017 a field left empty is not sent, so the API refuses it as missing in its words", () => {
  const body = recordOf({ ...typed, protocolRef: "", inForceFrom: "" });
  assert.deepEqual(Object.keys(body).sort(), ["adoptedOn", "text"]);
});

test("PM-GOV-017 the day asked is passed on as given, never judged or replaced by the web", () => {
  assert.equal(dayAsked("2026-03-12"), "2026-03-12");
  assert.equal(dayAsked("не е ден"), "не е ден");
  assert.equal(dayAsked(""), undefined);
  assert.equal(dayAsked(undefined), undefined);
  assert.equal(dayAsked(["2026-03-12", "2026-04-01"]), "2026-03-12,2026-04-01");   // two days: the API's to refuse
});

test("PM-GOV-017 no version in force on the day asked is said plainly, not as a failure", () => {
  const said = inPlaceOfVersions(answer(404, { error: "no internal rules were in force on 2026-01-05" }), "2026-01-05", 0);
  assert.deepEqual(said, { plain: "На 05.01.2026 не е действала редакция на правилника." });
});

test("PM-GOV-017 a 404 with no day asked is a failure in the API's words", () => {
  const said = inPlaceOfVersions(answer(404, { error: "not found" }), undefined, 0);
  assert.deepEqual(said, { failed: "API отказа правилника за вътрешния ред: not found" });
});

test("PM-GOV-017 an entrance with no version recorded says so; versions listed need nothing said", () => {
  assert.deepEqual(inPlaceOfVersions(answer(200, undefined, []), undefined, 0), { plain: "Няма записана редакция на правилника." });
  assert.equal(inPlaceOfVersions(answer(200, undefined, [{}]), undefined, 1), null);
  assert.equal(inPlaceOfVersions(answer(200, undefined, [{}]), "2026-05-01", 1), null);
});

test("PM-SEC-001 a read refused is shown in the API's words with its rule, with or without a day asked", () => {
  const refusal = answer(403, { error: "read by its owners", rule: "PM-SEC-001" });
  for (const on of [undefined, "2026-05-01"]) {
    assert.deepEqual(inPlaceOfVersions(refusal, on, 0), { failed: "Нямате право да четете правилника за вътрешния ред: PM-SEC-001: read by its owners" });
  }
});

test("PM-GOV-017 a day the API will not take, and no answer at all, are failures, never an empty list", () => {
  assert.deepEqual(inPlaceOfVersions(answer(400, { error: "on must be an ISO date" }), "x", 0), { failed: "API отказа правилника за вътрешния ред: on must be an ISO date" });
  assert.deepEqual(inPlaceOfVersions(null, "2026-05-01", 0), { failed: "Бекендът не подаде правилника за вътрешния ред." });
});

test("PM-SEC-001 a record refused says the API's words and the rule it names", () => {
  assert.equal(
    recordRefused(answer(403, { error: "recorded by the administrator", rule: "PM-SEC-001" })),
    "Нямате право да запишете редакция на правилника: PM-SEC-001: recorded by the administrator",
  );
});

test("PM-GOV-017 a version out of order or lacking a field is the API's refusal in its words", () => {
  assert.equal(
    recordRefused(answer(409, { error: "version 1 is in force from 2026-04-01", rule: "PM-GOV-017" })),
    "Системата не прие това: PM-GOV-017: version 1 is in force from 2026-04-01",
  );
  assert.equal(recordRefused(answer(400, { error: "the protocol is required" })), "Системата не прие това: the protocol is required");
});

test("PM-GOV-017 a record that got no answer is not said to be done or undone", () => {
  assert.ok(NOT_KNOWN.startsWith("Не е ясно дали записването на редакцията е направено"));
});

const standing = (missing: unknown) => answer(200, undefined, { on: "2026-11-30", missing, rule: "PM-GOV-016" });

test("PM-GOV-016 internal rules missing is said while the API says so, with the rule it names", () => {
  assert.deepEqual(standingNotice(standing(true)), { missing: "PM-GOV-016" });
});

test("PM-GOV-016 no notice when the API says they are not missing", () => {
  assert.equal(standingNotice(standing(false)), null);
});

test("PM-SEC-001 a refused standing is shown in the API's words, never as missing or as in place", () => {
  const got = standingNotice(answer(403, { error: "no role in this entrance", rule: "PM-SEC-001" }));
  assert.deepEqual(got, { failed: "Нямате право да четете правилника за вътрешния ред: PM-SEC-001: no role in this entrance" });
});

test("PM-SEC-001 no answer, another failure, or an answer that does not say, is a failure said as one", () => {
  for (const read of [null, answer(500, { error: "boom" }), answer(404), answer(200, undefined, {}), standing(undefined), standing("false"), answer(200, undefined, { missing: true })]) {
    const got = standingNotice(read);
    assert.ok(got && "failed" in got && got.failed.length > 0, JSON.stringify(read));
  }
});
