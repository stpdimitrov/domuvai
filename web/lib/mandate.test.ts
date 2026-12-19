import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { boardOf, boardRefused, chairWords, endingOf, endRefused, FIRM, mandateOf, OFFICE, recordRefused, tieOf, tieRefused, untieOf, untieRefused } from "./mandate.ts";

const source = (f: string) => readFileSync(new URL(`../app/(console)/entrance/mandates/${f}`, import.meta.url), "utf8");
const [actions, forms, page] = ["actions.ts", "MandateForms.tsx", "page.tsx"].map(source);
const library = readFileSync(new URL("./mandate.ts", import.meta.url), "utf8");
const code = (s: string) => s.replace(/\/\*[^]*?\*\/|\/\/.*$/gm, "");          // the rules are quoted in the comments; what is scanned is the code
const ID = "3f2b8c1e-5d4a-4e6f-9a7b-1c2d3e4f5a6b";
const said = (status: number, error: string) => ({ error: { error }, response: { status } });

test("PM-GOV-004 a mandate is sent as typed, for the API's closed list of offices — the web types no term and does no date arithmetic", () => {
  // RECORDED in MandateAdministration.kt (anything else is its 400): OFFICES then FIRM, in the same order
  const kotlin = readFileSync(new URL("../../app/src/main/kotlin/zues/app/identity_org/MandateAdministration.kt", import.meta.url), "utf8");
  assert.match(kotlin, /val RECORDED = OFFICES \+ FIRM/);
  const listed = /val OFFICES = listOf\(([^)]*)\)/.exec(kotlin)?.[1].split(",").map((s) => s.trim().replace(/"/g, ""));
  assert.deepEqual(Object.keys(OFFICE), [...(listed ?? []), /const val FIRM = "(\w+)"/.exec(kotlin)?.[1]]);
  const typed = { body: "CTL", party: ` ${ID} `, protocolRef: " протокол 3 ", validFrom: "2026-10-01", validTo: "2026-12-31" };
  assert.deepEqual(mandateOf(typed), { body: "CTL", partyId: ID, protocolRef: "протокол 3", validFrom: "2026-10-01", validTo: "2026-12-31" });
  for (const bad of [{ body: "" }, { body: "OWN" }, { party: "1" }, { protocolRef: " " }, { validFrom: "" }, { validTo: "утре" }]) assert.ok("refused" in mandateOf({ ...typed, ...bad }), JSON.stringify(bad));
  assert.deepEqual(endingOf({ mandate: ID, on: "2026-10-01", protocolRef: " акт " }), { mandateId: ID, on: "2026-10-01", protocolRef: "акт" });
  for (const bad of [{ mandate: "7" }, { on: "" }, { on: "вчера" }, { protocolRef: "" }]) assert.ok("refused" in endingOf({ mandate: ID, on: "2026-10-01", protocolRef: "акт", ...bad }), JSON.stringify(bad));
  // the term and the election are the API's (PM-GOV-004, PM-GOV-005): no year, no sum and no comparison of dates in the page's code
  for (const s of [library, actions, forms, page].map(code)) assert.doesNotMatch(s, /\b[23]\b\s*(\*|years?|г\b)|plusYears|setFullYear|Date\.(parse|now|UTC)|new Date|[<>]=?\s*(validTo|validFrom|electBy)/);
});

test("PM-FUND-004 the chair mark is sent only with a board member's mandate", () => {
  const typed = { party: ID, protocolRef: "протокол 3", validFrom: "2026-10-01", validTo: "2026-12-31" };
  assert.equal((mandateOf({ ...typed, body: "MB", chair: true }) as { chair?: boolean }).chair, true);
  assert.ok(!("chair" in mandateOf({ ...typed, body: "MB", chair: false })));
  assert.ok(!("chair" in mandateOf({ ...typed, body: "MB" })));
  for (const body of ["BM", "CTL", "CSH"]) assert.ok(!("chair" in mandateOf({ ...typed, body, chair: true })), body);
  // the checkbox's value reaches the builder, and the body sent is typed as the contract's
  assert.match(forms, /type="checkbox" name="chair" defaultChecked=\{v\.chair === "on"\}/);
  assert.match(actions, /chair: values\.chair === "on"/);
  assert.match(actions, /const body: components\["schemas"\]\["RecordMandate"\] = typed;/);
});

test("PM-FUND-004 the list says the board's chair only where the API marks one, inferred from nothing else", () => {
  assert.equal(chairWords({ chair: true }), "председател на УС");
  assert.equal(chairWords({ chair: false }), "");
  assert.equal(chairWords({}), "");
  assert.equal(chairWords({ role: "MB" } as { chair?: boolean }), "");
  assert.match(page, /\{chairWords\(m\) && <> · \{chairWords\(m\)\}<\/>\}/);
  assert.equal((page.match(/chair/g) ?? []).length, 3, "the import and the one shown mark");
});

test("PM-FUND-004 a second chair is the API's 409 in its words, the form kept with its checkbox", () => {
  const words = "the board's chair from 2026-10-01 is in force on a day this mandate would be: one chair at a time";
  assert.equal(recordRefused(said(409, words)), `Системата не прие това: ${words}`);
  assert.match(actions, /"validTo", "chair", "delegation"\]\)/);                                    // kept in `values` …
  assert.match(actions, /if \(!answer\.data\) return \{ values, refused: recordRefused\(answer\) \};/);   // … returned with the refusal …
  assert.match(forms, /<form action=\{act\} key=\{JSON\.stringify\(v\)\}/);            // … and the form re-made from them
});

test("PM-GOV-005 the election's due day is shown as the API answered, in its standing — the web counts down nothing (the countdown widget of its acceptance is not built here)", () => {
  assert.match(page, /m\.standing\.electBy/);
  assert.match(page, /m\.standing\.actingSince/);
  assert.match(page, /ELECTION_DUE: "изборът се дължи"/);
  assert.doesNotMatch(code(page), /daysUntil|countdown|Math\./);
});

test("PM-SEC-001 only the administrator records and ends mandates: the API's refusal in its words, no role gate, no outcome guessed", () => {
  for (const refused of [recordRefused, boardRefused, endRefused, tieRefused, untieRefused]) {
    const text = refused(said(403, "само администраторът"));
    assert.match(text, /^Нямате право да /);
    assert.match(text, /само администраторът/);
    assert.match(refused(said(409, "вече е свързан")), /^Системата не прие това: вече е свързан/);
  }
  assert.match(tieRefused(said(403, "x")), /^Нямате право да свържете вход с лице:/);
  assert.match(untieRefused(said(403, "x")), /^Нямате право да развържете вход:/);
  // every form is offered whoever signs in, and the page gates nothing on a role
  for (const s of [actions, forms, page].map(code)) assert.doesNotMatch(s, /\b(SYS_ADMIN|isAdmin|administers|admin)\b|\.roles\b|\brole\s*(===|!==|\.includes)/);
  assert.match(page, /<RecordForm [^>]*\/>\s*<BoardForm [^>]*\/>\s*<EndForm [^>]*\/>\s*<RefusalForm [^>]*\/>\s*\{pro && <RegisterForm [^>]*\/>\}\s*<TieForm \/>\s*<UntieForm \/>/);   // the register form only where professional (WEB-101, PM-PMC-014)
  // a write that got no answer is not said to be done or undone
  assert.equal((actions.match(/unknownOutcome\(/g) ?? []).length, 11);
  // … and each one answers before the data is read, in its own action
  for (const name of ["record", "elect", "end", "refuse", "tie", "untie", "register", "found", "contract", "bulstat", "insure"]) {
    const body = new RegExp(`export async function ${name}\\(([^]*?)\\n}\\n`).exec(actions)?.[1] ?? "";
    assert.match(body, /if \(!answer\) return \{ values, refused: unknownOutcome\([^]*?if \(!answer\.data\)/, name);
  }
});

test("PM-SEC-001 the sidebar entry equals no card heading, and the forms' buttons are not substrings of one another (the e2e finds a form by its button)", () => {
  const sidebar = readFileSync(new URL("../app/(console)/entrance/EntranceSidebar.tsx", import.meta.url), "utf8");
  assert.match(sidebar, /label: "Мандати и входове", href: "\/entrance\/mandates"/);
  const headings = [...forms.matchAll(/className="wide acct-title">([^<]+)</g)].map((m) => m[1]).concat([...page.matchAll(/className="acct-title">([^<]+)</g)].map((m) => m[1]));
  assert.ok(headings.length >= 5 && !headings.includes("Мандати и входове"), headings.join("|"));
  const buttons = [...forms.matchAll(/: "([^"]+)"\}<\/button>/g)].map((m) => m[1]);
  assert.deepEqual(buttons.slice(-2), ["Свържи входа", "Развържи входа"]);
  for (const a of buttons) for (const b of buttons) assert.ok(a === b || !b.includes(a), `${a} / ${b}`);
});

test("PM-SEC-001 a login is tied to a party and untied as typed — an issuer only when typed, a login already tied or the administrator's own is the API's refusal in its words", () => {
  assert.deepEqual(tieOf({ party: ` ${ID} `, subject: " e2e-spare-1a2b " }), { partyId: ID, subject: "e2e-spare-1a2b" });
  for (const bad of [{ party: "" }, { party: "7" }, { subject: " " }]) assert.ok("refused" in tieOf({ party: ID, subject: "x", ...bad }), JSON.stringify(bad));
  assert.deepEqual(untieOf({ issuer: " ", subject: " s1 " }), { subject: "s1" });
  assert.deepEqual(untieOf({ issuer: " https://idp/realms/r ", subject: "s1" }), { subject: "s1", issuer: "https://idp/realms/r" });
  assert.ok("refused" in untieOf({ issuer: "", subject: "" }));
  // LoginAdministration.kt / Logins.kt: a login or party already tied is a 409, the administrator's own login a 400 — said as the API says it
  const already = "this login is already tied to a party, or the party to another login of this issuer";
  assert.match(tieRefused(said(409, already)), new RegExp(`^Системата не прие това: ${already}`));
  assert.match(tieRefused(said(400, "the administrator's login")), /^Системата не прие това: the administrator's login/);
  // nothing in the tie's or the untie's code gates on who asks, and an untie of a login tied to none is shown as "nothing done"
  assert.doesNotMatch(code(library), /\b(SYS_ADMIN|isAdmin|administers)\b/);
  assert.match(forms, /state\.done\.untied \?/);
});

const [A, B, C, D] = ["a", "b", "c", "d"].map((x) => ID.replace(/^./, x));
const elected = { members: [A, B, C].join("\r\n"), chair: "", protocolRef: " протокол 4 ", validFrom: "2026-10-01", validTo: "2026-12-31" };
const boardForm = /export function BoardForm\(([^]*?)\n}\n/.exec(forms)?.[1] ?? "";
const electAction = /export async function elect\(([^]*?)\n}\n/.exec(actions)?.[1] ?? "";

test("PM-GOV-003 a 4-member board is sent as named and the API's 400 is shown with the rule, the form kept, nothing shown recorded", () => {
  const four = boardOf({ ...elected, members: [A, B, C, D].join("\n") });
  assert.deepEqual(four, { members: [A, B, C, D], protocolRef: "протокол 4", validFrom: "2026-10-01", validTo: "2026-12-31" });
  const words = "a management board has an odd number of members, at least 3 on 2026-10-01 — 4 named; a sole manager is the alternative";
  assert.equal(boardRefused({ error: { error: words, rule: "PM-GOV-003" }, response: { status: 400 } }), `Системата не прие това: PM-GOV-003: ${words}`);
  // the refusal returns with the values and no `done`, before anything is read as recorded, and the form shows it
  assert.match(electAction, /if \(!answer\.data\) return \{ values, refused: boardRefused\(answer\) \};\s*return \{ done:/);
  assert.match(boardForm, /\{state\.refused && <div className="wide as-refused" role="alert">\{state\.refused\}<\/div>\}/);
  assert.match(boardForm, /<form action=\{act\} key=\{JSON\.stringify\(v\)\}/);
  assert.match(electAction, /\["entrance", "members", "chair", "protocolRef", "validFrom", "validTo"\]/);
  for (const field of ["members", "chair", "validFrom", "validTo", "protocolRef"]) assert.match(boardForm, new RegExp(`name="${field}" defaultValue=\\{v\\.${field}\\}`), field);
});

test("PM-GOV-003 a 3-member board goes to the board's endpoint, and its mandates and what they succeeded are shown", () => {
  assert.deepEqual((boardOf(elected) as { members: string[] }).members, [A, B, C]);
  assert.deepEqual((boardOf({ ...elected, members: ` ${A}, ${B};${C} ` }) as { members: string[] }).members, [A, B, C]);
  assert.match(electAction, /const body: components\["schemas"\]\["ElectBoard"\] = typed;/);
  assert.match(electAction, /api\.POST\("\/api\/identity\/entrances\/\{entranceId\}\/mandates\/board"/);
  assert.match(electAction, /return \{ done: \{ mandateIds: answer\.data\.mandateIds, succeeded: answer\.data\.succeeded \} \};/);
  assert.match(boardForm, /state\.done\.mandateIds\.map/);
  assert.match(boardForm, /state\.done\.succeeded\.map/);
});

test("PM-GOV-003 the web judges no board's size: none, one, an even count and a member named twice are all sent, and the page holds no number of it", () => {
  for (const members of [[], [A], [A, B], [A, A, B]]) assert.deepEqual((boardOf({ ...elected, members: members.join("\n") }) as { members: string[] }).members, members);
  for (const bad of [{ members: `${A}\n7` }, { protocolRef: " " }, { validFrom: "" }, { validTo: "утре" }]) assert.ok("refused" in boardOf({ ...elected, ...bad }), JSON.stringify(bad));
  for (const s of [library, actions, forms].map(code)) assert.doesNotMatch(s, /members\.length|\.size\b|%\s*2|нечет|трима|BOARD_MIN/);
});

test("PM-FUND-004 a board's chair is sent for one member only, and only when named", () => {
  assert.equal((boardOf({ ...elected, chair: ` ${B} ` }) as { chair?: string }).chair, B);
  assert.ok(!("chair" in boardOf(elected)));
  assert.ok("refused" in boardOf({ ...elected, chair: `${A} ${B}` }));   // two chairs cannot be said
  assert.equal((boardForm.match(/name="chair"/g) ?? []).length, 1);
});

test("PM-GOV-010 the professional manager is offered as an office, its mandate sent with the delegation decision it rests on", () => {
  const typed = { body: FIRM, party: ID, protocolRef: "протокол 7", validFrom: "2026-10-01", validTo: "2027-09-30" };
  assert.equal(OFFICE[FIRM], "професионален управител");
  assert.deepEqual(mandateOf({ ...typed, delegation: ` ${ID} ` }), { ...{ body: FIRM, partyId: ID, protocolRef: "протокол 7", validFrom: "2026-10-01", validTo: "2027-09-30" }, delegationDecisionId: ID });
  // the decision goes with the firm's mandate alone: on any other office it is left off, and the API's 400 stays the guard
  for (const body of ["BM", "MB", "CTL", "CSH"]) assert.ok(!("delegationDecisionId" in mandateOf({ ...typed, body, delegation: ID })), body);
  // the field reaches the builder, and the office list is the form's select
  assert.match(forms, /name="delegation" defaultValue=\{v\.delegation\}/);
  assert.match(actions, /delegation: values\.delegation/);
  assert.match(forms, /Object\.entries\(offices\)\.map/);   // the deployment's offices (WEB-101, PM-PMC-014)
  // the majority it needed is the API's: no share of ideal parts in the web's code
  for (const s of [library, actions, forms].map(code)) assert.doesNotMatch(s, /\b50\b|%|0\.5\b/);
});

test("PM-PMC-004 the firm's mandate without its delegation decision is not sent, and the API's 409 is said in plain words", () => {
  const typed = { body: FIRM, party: ID, protocolRef: "протокол 7", validFrom: "2026-10-01", validTo: "2027-09-30" };
  for (const delegation of [undefined, "", "   "]) assert.match((mandateOf({ ...typed, delegation }) as { refused: string }).refused, /решението на общото събрание/, String(delegation));
  const refusedFor = recordRefused({ error: { error: "the decision cited is no passed decision of this entrance's general assembly", rule: "PM-PMC-004" }, response: { status: 409 } });
  assert.match(refusedFor, /^Мандатът на професионалния управител не е вписан: посоченото решение не е прието решение на общото събрание на този вход/);
  assert.match(refusedFor, /PM-PMC-004: the decision cited is no passed decision/);
  // another 409 (a second chair) and a 403 keep their own words, nothing said of a decision
  assert.doesNotMatch(recordRefused(said(409, "another chair stands (PM-FUND-004)")), /професионалния управител/);
  assert.match(recordRefused({ error: { error: "not the administrator", rule: "PM-SEC-001" }, response: { status: 403 } }), /^Нямате право да впишете мандат:/);
});
