import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { archiveLines, deliveryLines, itemResult, paperLines, paperWindow, yearHeld, yearOf } from "./myResults.ts";
import { unitLines } from "./myBuilding.ts";

const ok = <T>(data: T) => ({ data, response: { status: 200 } });
const no = (status: number, error: unknown) => ({ error, response: { status } });
const WHO = "33333333-3333-3333-3333-333333333333";
const decision = { id: "d", agendaItemId: "i", sessionNo: 1, majorityRuleId: "PM-VOTE-002", denominator: "REPRESENTED", comparison: "MORE_THAN",
  thresholdPct: "50", represented: "67.5", tallyFor: "40", tallyAgainst: "20", tallyAbstain: "7.5", result: "x", outcome: "PASSED", status: "PROVISIONAL",
  absenteeCloses: "2026-12-08", absenteeHeld: true, basisHash: "h", decidedAt: "2026-12-01T17:00:00Z", closedBy: WHO, decidingBody: "GENERAL_ASSEMBLY" };
const facts = (d: Parameters<typeof itemResult>[0]) => Object.fromEntries((itemResult(d) as { facts: [string, string][] }).facts);
const paper = { id: "p", archiveLocation: "шкаф", custodian: WHO, basisHash: "h", decidingBody: "ASSOCIATION", decisionText: "Боядисване",
  engineVersion: "1", lawVersion: "1", protocolDate: "2026-03-02", protocolRef: "7", recordedAt: "2026-03-03T08:00:00Z" };
const page = readFileSync(new URL("../app/(resident)/my/building/[entranceId]/assembly/[assemblyId]/page.tsx", import.meta.url), "utf8").replace(/\/\*[^]*?\*\/|\/\/.*$/gm, "");

test("PM-SEC-002 the result carries nothing about another person, a refusal is said in the API's words, and the reads follow the assembly's", () => {
  assert.doesNotMatch(JSON.stringify([itemResult(ok({ ...decision, mergedBy: WHO, mergedAt: "2026-12-09T08:00:00Z" })), paperLines([paper])]), new RegExp(WHO));
  assert.deepEqual(itemResult(no(403, { error: "not allowed", rule: "PM-SEC-002" })), { said: "Нямате право да четете решението по точката: PM-SEC-002: not allowed" });
  assert.match(yearHeld(no(403, { error: "не" })), /^Нямате право/);
  assert.equal(yearOf("2026-12-31T22:30:00Z"), 2027);   // Sofia's calendar, from the assembly's own instant
  assert.equal(yearHeld(ok({ year: 2026, held: 0, required: 1, requiredSource: "чл. 12", met: false })), "През 2026 г. са проведени 0 от 1 (чл. 12): годишното събрание не е проведено.");
  assert.ok(page.indexOf("if (!assembly?.data) return") < page.indexOf("/years/{year}") && page.indexOf("if (!assembly?.data) return") < page.indexOf("/paper-decisions"));
  assert.doesNotMatch(page, /\/votes|absentee-ballots|\/minutes|paper-decisions\/reads|new Date\(|Date\.now/);
});

test("PM-VOTE-013 the result is labelled provisional or final as the API says, with whether absentee votes are merged", () => {
  assert.equal(facts(ok(decision))["Резултат"], "прието · предварително");
  assert.equal(facts(ok(decision))["Неприсъствени гласове"], "приемат се до 08.12.2026 и още не са отчетени");
  assert.equal(facts(ok({ ...decision, status: "FINAL", outcome: "NOT_PASSED", mergedAt: "2026-12-09T08:00:00Z" }))["Резултат"], "неприето · окончателно");
});

test("PM-GA-017 an item the assembly held no absentee voting on shows no absentee window", () => {
  assert.equal(facts(ok({ ...decision, absenteeHeld: false }))["Неприсъствени гласове"], undefined);
  assert.deepEqual(itemResult(no(404, {})), { said: "По точката още няма решение." });
});

test("PM-GA-023 the annulment window is the API's last day, and none runs before the protocol is posted", () => {
  assert.equal(facts(ok(decision))["Срок за оспорване"], "не тече: протоколът още не е обявен");
  const posted = facts(ok({ ...decision, annulmentCloses: "2027-01-04", finalOn: "2027-01-05" }));
  assert.equal(posted["Срок за оспорване"], "до 04.01.2027");
  assert.equal(posted["Окончателно от"], "05.01.2027");
  assert.equal(paperWindow(ok({ id: "x", postedOn: "2026-12-03", annulmentCloses: "2027-01-04" })), "Обявено на 03.12.2026 · срок за оспорване до 04.01.2027");
  assert.match(paperWindow(no(404, {})), /не тече/);
  assert.doesNotMatch(readFileSync(new URL("./myResults.ts", import.meta.url), "utf8"), /new Date|Date\.now/);
});

test("PM-GOV-014 each decision names the body that took it", () => {
  assert.equal(facts(ok(decision))["Решаващ орган"], "Общо събрание");
  assert.equal(facts(ok({ ...decision, decidingBody: "ASSOCIATION" }))["Решаващ орган"], "Сдружение на собствениците");
  assert.match(paperLines([paper])[0].title, /^Сдружение на собствениците/);
});

test("PM-ORG-012 every paper decision the API lists is shown, newest first", () => {
  const lines = paperLines([paper, { ...paper, id: "q", protocolDate: "2026-09-01", item: { itemType: "GENERAL" } }]);
  assert.deepEqual(lines.map((l) => l.id), ["q", "p"]);
  assert.equal(lines[0].type, "Вид: общ въпрос");
});

test("PM-ORG-012 the protocol archive and each notice's delivery are kept readable, with no person named", () => {
  const kept = { assemblyId: "a", missing: false, history: [{ id: "h", location: "шкаф 2", custodian: "Иван Иванов", recordedAt: "2026-12-03T08:00:00Z" }] };
  const delivered = [{ notice: "NOTICE", postingId: "n", postedOn: "2026-11-20", postedAt: "2026-11-20T08:00:00Z", place: "вход", postedBy: WHO, inForce: true,
    electronicSends: [{ id: "s", channel: "EMAIL", sentAt: "2026-11-20T09:00:00Z", recipientCount: 4, recordedBy: WHO }] }];
  const shown = [archiveLines(ok(kept)), deliveryLines(ok(delivered))];
  assert.doesNotMatch(JSON.stringify(shown), new RegExp(`${WHO}|Иван`));
  assert.deepEqual(shown[0], { lines: [{ key: "h", text: "шкаф 2 · записано на 03.12.2026 10:00" }] });
  assert.deepEqual(shown[1], { lines: [{ key: "n", text: "Покана за събранието: обявено на 20.11.2026 10:00 · вход", sends: ["имейл · 20.11.2026 11:00 · до 4 получатели"] }] });
  assert.match((archiveLines(no(404, {})) as { said: string }).said, /още няма протокол/);
  assert.match((deliveryLines(no(403, { error: "не" })) as { said: string }).said, /^Нямате право да четете/);
  const history = readFileSync(new URL("../app/(resident)/my/building/[entranceId]/assembly/[assemblyId]/History.tsx", import.meta.url), "utf8");
  assert.match(history, /\/protocol-archive"/);
  assert.doesNotMatch(history, /custodian|postedBy|recordedBy|new Date\(|Date\.now/);
});

test("PM-SEC-002 the entrance's units are listed with nothing about who holds or uses them", () => {
  const unit = { id: "u10", designation: "ап. 10", unitType: "апартамент", areaM2: 61.5, idealParts: "12.500", idealPartsSource: "DERIVED", businessUse: false, separateEntrance: false, ownerName: "Иван" };
  const lines = unitLines([unit, { ...unit, id: "u2", designation: "ап. 2", idealPartsSource: "TITLE", areaM2: undefined, businessUse: true }]);
  assert.deepEqual(lines.map((l) => l.name), ["ап. 2", "ап. 10"]);
  assert.equal(lines[1].detail, "апартамент · 61.5 кв. м · 12.500% идеални части (изведени от площта)");
  assert.doesNotMatch(JSON.stringify(lines), /Иван/);
});

test("PM-SEC-001 the units are asked of the API, which decides by role, and a refusal is said instead", () => {
  const units = readFileSync(new URL("../app/(resident)/my/building/[entranceId]/Units.tsx", import.meta.url), "utf8");
  assert.match(units, /api\.GET\("\/api\/registry\/entrances\/\{entranceId\}\/units"/);
  assert.match(units, /!units\?\.data \? <p>\{notShown\(units/);
});
