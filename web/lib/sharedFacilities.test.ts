import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { multipleFields } from "./basis.ts";
import { agreementOf, facilityOf, UNCONFIRMED } from "./sharedFacilities.ts";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");

test("PM-MNT-010 a facility is an asset of the register with a name", () => {
  assert.deepEqual(facilityOf({ asset: "a-1", name: " двор " }), { assetId: "a-1", name: "двор" });
  assert.ok("refused" in facilityOf({ name: "двор" }));
});

test("PM-ORG-010 an agreement goes as typed: shares exact strings, representatives with their votes, the absent without one", () => {
  const got = agreementOf({
    purpose: "SHARED_PART_REPAIR", basis: "JOINT_MEETING", separate: "yes", heldOn: "2026-12-01",
    "entrance-0": "e-1", "share-0": "60,5", "decision-0": "d-1", "reps-0": "А; за\n\nБ; отсъства",
    "entrance-1": "e-2", "share-1": "39.5", "decision-1": "d-2", "reps-1": "В; против",
  });
  assert.deepEqual(got, {
    purpose: "SHARED_PART_REPAIR", basis: "JOINT_MEETING", separateCondominiums: true, meetingHeldOn: "2026-12-01",
    participants: [
      { entranceId: "e-1", sharePct: "60.5", decisionId: "d-1", representatives: [{ name: "А", present: true, vote: "FOR" }, { name: "Б", present: false }] },
      { entranceId: "e-2", sharePct: "39.5", decisionId: "d-2", representatives: [{ name: "В", present: true, vote: "AGAINST" }] },
    ],
  });
  assert.ok("refused" in agreementOf({ "reps-0": "А; може би" }));
});

test("PM-ORG-010 the screen flags the unconfirmed binding effect, and a participant gets no form", () => {
  assert.match(UNCONFIRMED, /не е потвърдено \(#963\)/);
  const page = read("../app/(console)/entrance/shared-facilities/page.tsx");
  assert.match(page, /p\.bindingEffect && /);
  assert.match(page, /participatesIn\.map\(\(f\) => <Facility key=\{f\.facilityId\} f=\{f\} names=\{names\} \/>\)/);
});

test("PM-FEE-010 the intake's multiple goes with the decision picked for it, and neither goes without a multiple", () => {
  assert.deepEqual(multipleFields("3", "d-1"), { businessMultiplier: 3, businessMultiplierDecisionId: "d-1" });
  assert.deepEqual(multipleFields("3", ""), { businessMultiplier: 3 });
  assert.deepEqual(multipleFields("", "d-1"), {});
  assert.match(read("../app/(console)/entrance/intake/actions.ts"), /\.\.\.multipleFields\(multiple, run\.decision\)/);
});
