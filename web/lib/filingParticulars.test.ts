import assert from "node:assert/strict";
import { test } from "node:test";
import { contactEntered, contactOf, identifiersEntered, identifiersOf, particularsRefused } from "./filingParticulars.ts";

const party = "11111111-2222-3333-4444-555555555555";

test("PM-REG-003 the filing's building identifier and a member's contacts are entered as typed, a blank one left out", () => {
  assert.deepEqual(identifiersOf({ cadastralId: " 68134.4082.123 ", eisCode: "", municipalityCode: "" }), { body: { cadastralId: "68134.4082.123" } });
  assert.deepEqual(identifiersOf({ cadastralId: "68134.4082.123", eisCode: "EIS-1", municipalityCode: "" }), { body: { cadastralId: "68134.4082.123", eisCode: "EIS-1" } });
  assert.ok("refused" in identifiersOf({ cadastralId: " ", eisCode: "", municipalityCode: "" })); // nothing typed, nothing sent
  assert.equal(identifiersEntered({ cadastralId: "68134.4082.123", eisCode: null }), "Записано. Кадастрален идентификатор: 68134.4082.123 · код в единния строителен регистър: няма · код на общината: няма.");
  assert.deepEqual(contactOf({ party, phone: " +359 888 000 111 ", email: "" }), { party, body: { phone: "+359 888 000 111" } });
  assert.ok("refused" in contactOf({ party: "ап. 3", phone: "1", email: "" }));      // a party is chosen from the book, never a name typed
  assert.ok("refused" in contactOf({ party, phone: "", email: " " }));
  assert.equal(particularsRefused({ error: { error: "PM-BOOK-005: only the manager or the board enters the book" }, response: { status: 403 } }),
    "Нямате право да впишете тези данни: PM-BOOK-005: only the manager or the board enters the book");
  assert.equal(particularsRefused({ error: { error: "PM-REG-003: the phone is a text of 1 to 200 characters, or left out" }, response: { status: 400 } }),
    "Системата не прие това: PM-REG-003: the phone is a text of 1 to 200 characters, or left out");
});

test("PM-BOOK-011 a contact entered is sent alone and never shown back on the page", () => {
  const sent = contactOf({ party, phone: "0888000111", email: "a@b.bg" });
  assert.ok(!("refused" in sent));
  assert.deepEqual(Object.keys(sent.body).sort(), ["email", "phone"]);               // nothing else of the party
  const said = contactEntered({ phone: "0888000111", email: null });
  assert.equal(said, "Записано. Телефон: вписан · имейл: няма. Предишното вписване остава в историята.");
  assert.ok(!said.includes("0888000111"));
});

test("PM-REG-006 the municipality code is sent trimmed, and another form is refused before the API is asked", () => {
  const typed = (municipalityCode: string) => identifiersOf({ cadastralId: "", eisCode: "", municipalityCode });
  assert.deepEqual(typed(" SOF46 "), { body: { municipalityCode: "SOF46" } });
  for (const wrong of ["sof46", "SOF4", "SOF460", "СОФ46"]) assert.ok("refused" in typed(wrong), wrong);
  assert.ok(identifiersEntered({ municipalityCode: "SOF46" }).endsWith("код на общината: SOF46."));
  assert.equal(particularsRefused({ error: { error: "PM-REG-006: a municipality is its EKATTE code" }, response: { status: 400 } }),
    "Системата не прие това: PM-REG-006: a municipality is its EKATTE code");
});
