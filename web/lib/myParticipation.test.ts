import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { ABSENTEE_HOW, absenteeItems, absenteeStanding, convenedSaid, decodeSaid, mayConvene, encodeSaid, myProxy, petitionHref, petitionStanding } from "./myParticipation.ts";

const E = "11111111-1111-1111-1111-111111111111";
const P = "22222222-2222-2222-2222-222222222222";
const AG = "33333333-3333-3333-3333-333333333333";
const ok = <T>(data: T) => ({ data, response: { status: 200 } });
const no = (status: number, error: unknown) => ({ error, response: { status } });
const petition = { id: P, subject: "Ремонт на покрива", openedAt: "2026-12-01T08:00:00Z", openedBy: AG, signatories: [AG, P], heldPct: "12.50",
  thresholdPct: "20.00", thresholdSource: "чл. 12 ЗУЕС", thresholdVerified: false, unlocked: false, cannotWeigh: [], derivedParts: false, weighedOn: "2026-12-19" };

test("PM-GA-003 the petition's standing is the API's: its share and threshold as answered, unlocked only when it says so, no signatory shown", () => {
  const s = petitionStanding(petition);
  assert.deepEqual(Object.fromEntries(s.facts), {
    "Открита на": "01.12.2026 10:00", "Подписали": "2", "Събрани идеални части": "12.50%",
    "Праг": "20.00% (чл. 12 ЗУЕС; прагът не е потвърден)", "Претеглена към": "19.12.2026",
  });
  assert.equal(s.unlocked, "Прагът още не е достигнат.");
  assert.doesNotMatch(JSON.stringify(s), new RegExp(AG));
  assert.match(petitionStanding({ ...petition, unlocked: true, thresholdVerified: true }).unlocked, /могат сами да свикат/);
  assert.match(petitionStanding({ ...petition, unlocked: true, assemblyId: AG }).unlocked, /вече е свикано/);
  assert.equal(petitionHref(E, ` ${P} `), `/my/building/${E}/petition?id=${P}`);
  assert.equal(petitionHref(E, "../console"), null);
  // the threshold is never the web's: no 20 typed in the helper or the pages
  for (const f of ["lib/myParticipation.ts", "app/(resident)/my/building/[entranceId]/page.tsx", "app/(resident)/my/building/[entranceId]/petition/page.tsx"]) {
    assert.doesNotMatch(readFileSync(new URL(`../${f}`, import.meta.url), "utf8"), /\b20\s*%|една пета/, f);
  }
});

test("PM-GA-003 an answer rides back only to the page it was asked on", () => {
  const page = `/my/building/${E}`;
  assert.deepEqual(decodeSaid(encodeSaid({ page, refused: "Нямате право да откриете петиция: PM-SEC-001" }), page), { refused: "Нямате право да откриете петиция: PM-SEC-001" });
  assert.equal(decodeSaid(encodeSaid({ page, done: "Подписахте петицията." }), `${page}/petition?id=${P}`), null);
  assert.equal(decodeSaid("%7Bnot json", page), null);
  assert.equal(decodeSaid(undefined, page), null);
});

test("PM-GA-009 the resident's own proxy captures agent, scope and form, and names no principal", () => {
  const p = myProxy({ agentKind: "HOUSEHOLD_MEMBER", agent: AG, form: "WRITTEN", scope: "LISTED_ITEMS", items: "1, 3", bar: "САК 123" });
  assert.deepEqual(p, { agentKind: "HOUSEHOLD_MEMBER", agentPartyId: AG, form: "WRITTEN", items: [1, 3], scope: "LISTED_ITEMS" });
  assert.equal((myProxy({ agentKind: "THIRD_PARTY", agent: AG, form: "LAWYER_AUTHORISATION", scope: "WHOLE_AGENDA", items: "", bar: "САК 123" }) as { barRegistration?: string }).barRegistration, "САК 123");
  assert.deepEqual(myProxy({ agentKind: "TENANT", agent: AG, form: "WRITTEN", scope: "WHOLE_AGENDA", items: "", bar: "" }), { refused: "„TENANT“ не е вид пълномощник." });
  assert.ok("refused" in myProxy({ agentKind: "OWNER", agent: "Иван", form: "WRITTEN", scope: "WHOLE_AGENDA", items: "", bar: "" }));
});

test("PM-GA-017 only items the API tagged take an absentee ballot, and the window is the API's last day, never counted here", () => {
  const items = absenteeItems({ agenda: [
    { id: "b", ordinal: 2, text: "Покрив", absenteeEligible: true },
    { id: "a", ordinal: 1, text: "Отчет", absenteeEligible: false },
  ] } as never);
  assert.deepEqual(items, [{ id: "b", ordinal: 2, text: "Покрив" }]);
  assert.equal(absenteeStanding(ok({ absenteeCloses: "2026-12-27", absenteeHeld: true } as never)), "Неприсъствен глас се приема до 27.12.2026.");
  assert.match(absenteeStanding(ok({ absenteeCloses: "2026-12-27", mergedAt: "2026-12-28T10:00:00Z" } as never)), /отчетени на 28\.12\.2026/);
  assert.match(absenteeStanding(ok({ absenteeCloses: "2026-12-27", absenteeHeld: false } as never)), /не е решило/);
  assert.match(absenteeStanding(no(404, { error: "not closed" })), /след заседанието/);
  assert.equal(absenteeStanding(no(403, { error: "no role", rule: "PM-SEC-002" })), "Нямате право да четете решението по точката: PM-SEC-002: no role");
  assert.doesNotMatch(readFileSync(new URL("./myParticipation.ts", import.meta.url), "utf8"), /\b7\s*(дни|days)/);
  assert.match(ABSENTEE_HOW, /собственоръчен подпис/);
});

test("PM-GA-003 the owners are offered convening only while the API says unlocked and unconvened, and its 201 is said as answered", () => {
  assert.equal(mayConvene(petition), false);
  assert.equal(mayConvene({ ...petition, unlocked: true }), true);
  assert.equal(mayConvene({ ...petition, unlocked: true, assemblyId: AG }), false);
  assert.equal(convenedSaid({ heldPct: "25.00", thresholdPct: "20.00" }), "Общото събрание е свикано по петицията: събрани 25.00% при праг 20.00%.");
});
