import assert from "node:assert/strict";
import { test } from "node:test";
import { ballotLine, courtActOf, minutesState, partsOf, staysOf } from "./assemblyRecords.ts";

test("PM-GA-017 a ballot received after the sitting is shown as the API keeps it: its day, choice, weight and signed document", () => {
  const ballot = {
    id: "b", choice: "AGAINST", documentRef: "вх. 12", documentSha256: "c".repeat(64), ownerPartyId: "o", receivedOn: "2026-12-03",
    recordedAt: "2026-12-03T09:00:00Z", recordedBy: "m", signature: "s", unitId: "u", weight: "12.500",
  };
  assert.equal(ballotLine(ballot), "получена 03.12.2026 · против · тежест 12.500 · документ вх. 12 · SHA-256 cccccccccccc");
  assert.match(ballotLine({ ...ballot, choice: "OTHER" }), /· OTHER ·/);   // a code the web does not know is shown as it came
});

test("PM-GA-021 minutes missing the attendance with its ideal parts are said to be incomplete, never shown as complete", () => {
  assert.deepEqual(minutesState({ complete: true, missing: [] }), { complete: true, line: "Протоколът съдържа всичко, което законът изисква." });
  const short = minutesState({ complete: false, missing: ["ATTENDANCE", "VOTES"] });
  assert.equal(short.complete, false);
  assert.equal(short.line, "Протоколът е непълен — липсва присъствието с идеалните части, гласовете по точките.");
  // the API's flag rules: a part missing with the flag set, or the flag unset with no part named, is still incomplete
  assert.equal(minutesState({ complete: true, missing: ["PLACE"] }).complete, false);
  assert.match(minutesState({ complete: false, missing: [] }).line, /не назова/);
  assert.equal(partsOf(undefined), "идеалните части не са претеглени");
  assert.equal(partsOf("33.333"), "33.333%");
});

test("PM-GA-024 a challenge is sent as one, with no stay to lift; only a lifting names the stay it ends", () => {
  const typed = { kind: "CHALLENGE", actedOn: "2026-12-01", court: "СРС", caseNumber: "123/2026", lifts: "x" };
  assert.deepEqual(courtActOf(typed), { body: { kind: "CHALLENGE", actedOn: "2026-12-01", court: "СРС", caseNumber: "123/2026" } });
  assert.deepEqual(courtActOf({ ...typed, kind: "STAY", lifts: "" }), { body: { kind: "STAY", actedOn: "2026-12-01", court: "СРС", caseNumber: "123/2026" } });
  assert.deepEqual(courtActOf({ ...typed, kind: "LIFTING" }), { body: { kind: "LIFTING", actedOn: "2026-12-01", court: "СРС", caseNumber: "123/2026", lifts: "x" } });
  assert.ok("refused" in courtActOf({ ...typed, kind: "LIFTING", lifts: "" }));
  assert.ok("refused" in courtActOf({ ...typed, kind: "PAUSE" }));
  assert.ok("refused" in courtActOf({ ...typed, actedOn: "" }));
  assert.deepEqual(staysOf([{ id: "c", kind: "CHALLENGE" }, { id: "s", kind: "STAY" }]).map((a) => a.id), ["s"]);   // only a stay is lifted
});
