import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { assemblyFacts, assemblyLines, buildingHref, decisionHistory, fundFacts, notShown, protocolNotice, rulesInForce } from "./myBuilding.ts";
import { blocks } from "./mine.ts";

const E = "11111111-1111-1111-1111-111111111111";
const A = "22222222-2222-2222-2222-222222222222";
const PARTY = "33333333-3333-3333-3333-333333333333";
const ok = <T>(data: T) => ({ data, response: { status: 200 } });
const no = (status: number, error: unknown) => ({ error, response: { status } });

test("PM-SEC-002 a block links to its entrance's page only by an id in the API's form; a refused read shows the API's words and no figure", () => {
  const [b] = blocks([{ unitId: A, entranceId: E, entranceLabel: "Вх. А", designation: "ап. 4", unitType: "APARTMENT", titleRole: "USR", share: "1" }]);
  assert.equal(b.buildingHref, `/my/building/${E}`);
  assert.equal(buildingHref("../console"), null);
  assert.equal(buildingHref(undefined), null);
  const said = notShown(no(403, { error: "only owners read the fund", rule: "PM-SEC-002" }), "фонда");
  assert.equal(said, "Нямате право да четете фонда: PM-SEC-002: only owners read the fund");
  assert.doesNotMatch(said, /€/);
  assert.equal(notShown(null, "фонда"), "Бекендът не подаде фонда.");
});

test("PM-SEC-002 the assembly list is the API's, newest first, each linked under its entrance", () => {
  const lines = assemblyLines([
    { id: "a1", scheduledAt: "2026-03-01T16:00:00Z", status: "OPEN", convenedAs: "BM", decidingBody: "GA" },
    { id: "a2", scheduledAt: "2026-12-20T16:00:00Z", status: "NOTICED", convenedAs: "BM", decidingBody: "GA" },
  ], E);
  assert.deepEqual(lines.map((l) => [l.id, l.when, l.status, l.href]), [
    ["a2", "20.12.2026 18:00", "свикано", `/my/building/${E}/assembly/a2`],
    ["a1", "01.03.2026 18:00", "открито", `/my/building/${E}/assembly/a1`],
  ]);
});

test("PM-ORG-012 the full decision history is shown, newest first, none left out, in force or not as the API says", () => {
  const d = (id: string, decidedOn: string, inForce: boolean, adopted = true) => ({ id, decidedOn, inForce, adopted, source: "SITTING" as const, text: `решение ${id}` });
  const shown = decisionHistory([d("1", "2020-05-01", false), d("2", "2026-06-01", true), d("3", "2024-01-15", true, false)]);
  assert.deepEqual(shown.map((x) => [x.id, x.day, x.adopted, x.standing.text]), [
    ["2", "01.06.2026", "прието", "в сила"], ["3", "15.01.2024", "не е прието", "в сила"], ["1", "01.05.2020", "прието", "не е в сила"],
  ]);
});

test("PM-GA-020 the protocol's posting is shown with its day and the challenge period's last day as the API states them", () => {
  const shown = protocolNotice(ok({ id: A, postedOn: "2026-11-02", place: "таблото във входа", annulmentCloses: "2026-12-02" }));
  assert.deepEqual(shown, { facts: [
    ["Съобщението за протокола поставено на", "02.11.2026"], ["Място", "таблото във входа"], ["Срок за оспорване на решенията", "до 02.12.2026"],
  ] });
  // the web adds no days: a day the API sends is the day shown, whatever its distance from the posting
  assert.deepEqual((protocolNotice(ok({ id: A, postedOn: "2026-11-02", annulmentCloses: "2026-11-05" })) as { facts: string[][] }).facts.at(-1), ["Срок за оспорване на решенията", "до 05.11.2026"]);
  assert.deepEqual(protocolNotice(no(404, { error: "not posted" })), { said: "Протоколът още не е обявен." });
  assert.deepEqual(protocolNotice(no(403, { error: "no", rule: "PM-SEC-001" })), { said: "Нямате право да четете обявяването на протокола: PM-SEC-001: no" });
});

test("PM-FUND-009 the fund shows the balance and the available amount apart, with what is committed between them", () => {
  const facts = fundFacts({ entranceId: E, iban: "BG00", holderName: "Иван Петров", balanceMinor: 500000, committedMinor: 120050, availableMinor: 379950,
    disbursements: [{ payee: "Строител ЕООД" } as never] });
  assert.deepEqual(facts, [["Наличност по сметката", "€5.000,00"], ["Поети, неплатени разходи", "€1.200,50"], ["Свободни средства", "€3.799,50"]]);
  assert.notEqual(facts[0][1], facts[2][1]);
});

test("PM-BOOK-011 nothing about another person reaches a resident's page: no party id, no payee, no holder's name", () => {
  const view = assemblyFacts({ id: A, entranceId: E, convenedBy: PARTY, convenedAs: "BM", decidingBody: "GA", mode: "IN_PERSON", place: "входа",
    scheduledAt: "2026-12-20T16:00:00Z", status: "NOTICED", urgent: false, removedItems: [],
    agenda: [{ id: "i2", ordinal: 2, text: "Изключване", itemType: "EXPULSION", majorityRuleId: "PM-GA-013", absenteeEligible: false, respondentPartyId: PARTY },
             { id: "i1", ordinal: 1, text: "Бюджет", itemType: "BUDGET", majorityRuleId: "PM-GA-013", absenteeEligible: true }] });
  assert.deepEqual(view.agenda, [{ ordinal: 1, text: "Бюджет" }, { ordinal: 2, text: "Изключване" }]);
  assert.doesNotMatch(JSON.stringify(view), new RegExp(PARTY));
  const fund = JSON.stringify(fundFacts({ entranceId: E, iban: "BG00", holderName: "Иван Петров", balanceMinor: 1, committedMinor: 0, availableMinor: 1, disbursements: [{ payee: "Строител ЕООД" } as never] }));
  assert.doesNotMatch(fund, /Иван Петров|Строител/);
  // the pages render only what these helpers return: no field of another person is named in them
  for (const page of ["app/(resident)/my/building/[entranceId]/page.tsx", "app/(resident)/my/building/[entranceId]/assembly/[assemblyId]/page.tsx"]) {
    assert.doesNotMatch(readFileSync(new URL(`../${page}`, import.meta.url), "utf8"), /partyId|PartyId|convenedBy|payee|holderName|egn|address/i);
  }
});

test("PM-SEC-002 the house rules in force are the version the API names, or that none is", () => {
  const v = (number: number, inForceFrom: string) => ({ versionId: `v${number}`, number, inForceFrom, adoptedOn: inForceFrom, protocolRef: "p", recordedAt: "", text: `текст ${number}`, textSha256: "", debtorUnitsMayBePosted: false });
  assert.deepEqual(rulesInForce({ missing: false, on: "2026-12-19", rule: "PM-GOV-016", version: { number: 1, inForceFrom: "2025-01-01" } }, [v(1, "2025-01-01"), v(2, "2027-01-01")]),
    { since: "Редакция 1, в сила от 01.01.2025", text: "текст 1" });
  assert.deepEqual(rulesInForce({ missing: true, on: "2026-12-19", rule: "PM-GOV-016" }, []), { said: "Етажната собственост няма правилник за вътрешния ред в сила." });
});
