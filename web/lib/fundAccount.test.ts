import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { ofOffices, partyOptions } from "./partyOption.ts";
import { accountOf, byPurpose, FUND_CHAIRED, FUND_OFFICES, fundMissing, registrationRefused, unheld, type Account, type AccountInput } from "./fundAccount.ts";

const fund: Account = { id: "a-1", purpose: "REPAIR_RENEWAL", iban: "BG80BNBG96611020345678", holderName: "Иван Петров", holderKind: "MANAGER" };
const operating: Account = { id: "a-2", purpose: "OPERATING", iban: "BG18RZBB91550123456789", holderName: "СС „Изгрев 5“", holderKind: "ASSOCIATION" };
const typed = (p: Partial<AccountInput>): AccountInput =>
  ({ purpose: "REPAIR_RENEWAL", iban: " BG80 BNBG 9661 1020 3456 78 ", holderName: " Иван Петров ", holderKind: "MANAGER", ...p });

// Whether the fund's account may be in the chair's name is the API's (чл. 50 ал. 3: it refuses); the form offers the condominium first.
test("PM-FUND-004 the fund's account is offered in the condominium's name, and the form opens on it", () => {
  assert.deepEqual(accountOf(typed({ holderName: "ЕС ул. Шипка 14", holderKind: "CONDOMINIUM" })),
    { purpose: "REPAIR_RENEWAL", iban: "BG80 BNBG 9661 1020 3456 78", holderName: "ЕС ул. Шипка 14", holderKind: "CONDOMINIUM" });
  assert.match(readFileSync(new URL("../app/(console)/entrance/fund/accounts/AccountForm.tsx", import.meta.url), "utf8"), /holderKind \?\? "CONDOMINIUM"/);
});

// That the fund's account cannot be the operating account is the API's (one account per purpose, one IBAN anywhere: a 409);
// the web offers no held purpose and shows the API's refusal (the PM-SEC-001 test below, and tools/check_e2e.py).
test("PM-FUND-004 the account is in a named holder's name, one per purpose, the fund's apart from the operating account", () => {
  assert.deepEqual(accountOf(typed({})), { purpose: "REPAIR_RENEWAL", iban: "BG80 BNBG 9661 1020 3456 78", holderName: "Иван Петров", holderKind: "MANAGER" });
  for (const p of [{ holderName: " " }, { holderKind: "" }, { holderKind: "FIRM" }, { iban: "" }, { purpose: "CASH" }]) {
    assert.ok("refused" in accountOf(typed(p)), JSON.stringify(p));
  }
  assert.deepEqual(unheld([fund, operating]), []);
  assert.deepEqual(unheld([operating]), ["REPAIR_RENEWAL"]);
  assert.deepEqual(byPurpose([operating, fund]).map((g) => [g.purpose, g.accounts.map((a) => a.id)]),
    [["REPAIR_RENEWAL", ["a-1"]], ["OPERATING", ["a-2"]]]);
  assert.deepEqual(byPurpose([{ ...fund, purpose: "SAVINGS" }]).map((g) => [g.purpose, g.accounts.length]),
    [["REPAIR_RENEWAL", 0], ["OPERATING", 0], ["SAVINGS", 1]]);
});

test("PM-FUND-004 the holder's party goes to the API when given, and its mandate is the API's to find", () => {
  const sent = accountOf(typed({ holderPartyId: " 3f2b8c1e-0000-4000-8000-000000000001 " }));
  assert.deepEqual(sent, { purpose: "REPAIR_RENEWAL", iban: "BG80 BNBG 9661 1020 3456 78", holderName: "Иван Петров", holderKind: "MANAGER", holderPartyId: "3f2b8c1e-0000-4000-8000-000000000001" });
  for (const blank of [undefined, "", "  "]) assert.ok(!("holderPartyId" in accountOf(typed({ holderPartyId: blank }))), "none given, none sent");
});

test("PM-FUND-004 the fund account's holder is offered from the manager and the board's chair, never a plain board member", () => {
  const [bm, chair, plain, unmarked, ctl] = ["a", "b", "c", "d", "e"].map((c) => `${c.repeat(8)}-0000-4000-8000-000000000000`);
  const mandates = [{ partyId: bm, role: "BM", chair: false }, { partyId: chair, role: "MB", chair: true }, { partyId: plain, role: "MB", chair: false },
    { partyId: unmarked, role: "MB" }, { partyId: ctl, role: "CTL", chair: true }];
  assert.deepEqual(partyOptions(ofOffices(mandates, FUND_OFFICES, FUND_CHAIRED)).map((o) => o.partyId), [bm, chair]);
  const page = readFileSync(new URL("../app/(console)/entrance/fund/accounts/page.tsx", import.meta.url), "utf8");
  assert.match(page, /offices=\{FUND_OFFICES\} chaired=\{FUND_CHAIRED\}/);
  // the form's hint names who is accepted, as the picker offers them
  const form = readFileSync(new URL("../app/(console)/entrance/fund/accounts/AccountForm.tsx", import.meta.url), "utf8");
  assert.match(form, /днес е управител или председател на управителния съвет \(отбелязан в мандата\)/);
  assert.doesNotMatch(form, /или член на управителния съвет/);
  // the narrowing reaches the read: the picker sends it and the action filters by it
  const picker = readFileSync(new URL("../app/(console)/entrance/PartyPicker.tsx", import.meta.url), "utf8");
  const action = readFileSync(new URL("../app/(console)/entrance/parties.ts", import.meta.url), "utf8");
  assert.match(picker, /name="chaired" value=\{chaired\.join\(","\)\}/);
  assert.match(action, /ofOffices\(answer\.data, offices\.split\(","\), text\("chaired"\)\.split\(","\)\)/);
});

test("PM-FUND-001 an entrance with no repair-and-renewal account is flagged, and that purpose is offered first", () => {
  assert.equal(fundMissing([]), true);
  assert.equal(fundMissing([operating]), true);
  assert.equal(fundMissing([fund]), false);
  assert.deepEqual(unheld([]), ["REPAIR_RENEWAL", "OPERATING"]);
});

test("PM-SEC-001 who may register an account is the API's: its refusal and its conflicts are shown in its words", () => {
  const said = (status: number, error: string) => registrationRefused({ error: { error }, response: { status } });
  assert.equal(said(403, "PM-SEC-001: the entrance's accounts are kept by its manager or board"),
    "Нямате право да регистрирате сметка на входа: PM-SEC-001: the entrance's accounts are kept by its manager or board");
  assert.match(said(409, "IBAN BG80BNBG96611020345678 is already registered — fund monies are not commingled (PM-FUND-005)"), /PM-FUND-005/);
  assert.match(registrationRefused({ response: { status: 400 } }), /HTTP 400/);
});
