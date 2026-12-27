import assert from "node:assert/strict";
import { test } from "node:test";
import { endable, endingOf, grantLine, grantOf } from "./municipalAccess.ts";
import { refused, undone } from "./refusal.ts";

const ID = "0b9f7c1e-1111-4222-8333-944455556666";

test("PM-SEC-001 access is granted with a party and a first day, ended with its number and a last day", () => {
  assert.deepEqual(grantOf({ party: ID, validFrom: "2026-01-02", lastDay: "" }), { partyId: ID, validFrom: "2026-01-02", lastDay: undefined });
  assert.ok("refused" in grantOf({ party: "x", validFrom: "2026-01-02" }));
  assert.ok("refused" in grantOf({ party: ID, validFrom: "" }));
  assert.deepEqual(endingOf({ access: ID, lastDay: "2026-03-01" }), { accessId: ID, body: { lastDay: "2026-03-01" } });
  assert.ok("refused" in endingOf({ access: ID, lastDay: "" }));
});

test("PM-SEC-001 the API's refusal is shown verbatim, led by its rule", () => {
  const answer = { error: { error: "the municipality's access is recorded by the entrance's manager or board", rule: "PM-SEC-001" }, response: { status: 403 } };
  assert.equal(undone(refused(answer), "впишете достъпа"), "Нямате право да впишете достъпа: PM-SEC-001: the municipality's access is recorded by the entrance's manager or board");
});

test("PM-SEC-001 a grant is ended from the list", () => {
  const grant = { accessId: ID, partyId: ID, grantedAt: "2026-01-01T08:00:00Z", grantedByIssuer: "i", grantedBySubject: "s", validFrom: "2026-01-02", status: "ACTIVE" as const };
  assert.equal(grantLine(grant), "от 02.01.2026 · в сила");
  assert.equal(grantLine({ ...grant, lastDay: "2026-05-01", endedLastDay: "2026-03-01", status: "ENDED" }),
    "от 02.01.2026 · до 01.05.2026 · приключен с последен ден 01.03.2026 · приключил");
  const offers = endable([grant, { ...grant, accessId: "over", status: "ENDED" }, { ...grant, accessId: "once", endedLastDay: "2026-09-01" }]);
  assert.deepEqual(offers.map((o) => o.value), [ID]);
  assert.deepEqual(endingOf({ access: offers[0].value, lastDay: "2026-03-01" }), { accessId: ID, body: { lastDay: "2026-03-01" } });
});
