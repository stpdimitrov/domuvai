import assert from "node:assert/strict";
import { readFileSync, readdirSync } from "node:fs";
import { test } from "node:test";
import { consoleEntrance, consoleEntranceWords, entranceNames, entranceOf, entranceRefused, ID_TYPE, MANAGEMENT_FORM, partyOf, partyRefused } from "./registry.ts";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");
const [actions, forms, page] = ["actions.ts", "RegistryForms.tsx", "page.tsx"].map((f) => read(`../app/(console)/(firm)/registry/${f}`));
const code = (s: string) => s.replace(/\/\*[^]*?\*\/|\/\/.*$/gm, "");          // the rules are quoted in the comments; what is scanned is the code
const ID = "3f2b8c1e-5d4a-4e6f-9a7b-1c2d3e4f5a6b";
const said = (status: number, error: string) => ({ error: { error }, response: { status } });

test("PM-GOV-001 the form offers and the entrance page labels the four management forms, as the database's newest CHECK lists them", () => {
  assert.deepEqual(Object.keys(MANAGEMENT_FORM), ["GA", "ASSOCIATION", "GA+ASSOCIATION", "CLOSED_COMPLEX"]);   // the rule's Acceptance
  // a later migration replaces the CHECK and never edits an earlier one. In force: the newest, by version, that writes the CHECK
  // or names its constraint — one that only drops it, or writes it some other way than an IN list, fails here
  const dir = "../../app/src/main/resources/db/migration/";
  const version = (f: string) => Number(/^V(\d+)__/.exec(f)?.[1]);
  const newest = readdirSync(new URL(dir, import.meta.url))
    .filter((f) => version(f))
    .sort((a, b) => version(a) - version(b))
    .map((f) => read(dir + f).replace(/--.*$/gm, ""))
    .filter((sql) => /entrance_management_form_check|CHECK\s*\(\s*management_form\b/i.test(sql))
    .at(-1);
  const list = [...(newest ?? "").matchAll(/management_form\s+IN\s*\(([^)]*)\)/gi)].at(-1)?.[1];
  assert.ok(list, "the newest migration to change management_form's CHECK lists its values");
  assert.deepEqual(Object.keys(MANAGEMENT_FORM), list.split(",").map((s) => s.trim().replace(/'/g, "")));
  for (const managementForm of Object.keys(MANAGEMENT_FORM)) assert.ok(!("refused" in entranceOf({ label: "А", managementForm, address: "x", condominiumId: "" })), managementForm);
  // the entrance page's own labels: the same forms, so none is shown as its raw code
  const labels = /const FORM: Record<string, string> = \{([^}]*)\}/.exec(read("../app/(console)/entrance/page.tsx"))?.[1] ?? "";
  assert.deepEqual([...labels.matchAll(/(?:"([^"]+)"|(\w+)): "/g)].map((m) => m[1] ?? m[2]), Object.keys(MANAGEMENT_FORM));
});

test("PM-ORG-001 an entrance is sent as typed — a new building's address or the building it joins, how it is run from the database's closed list", () => {
  assert.deepEqual(entranceOf({ label: " А ", managementForm: "GA", address: " ул. Раковски 1 ", condominiumId: "" }), { label: "А", managementForm: "GA", address: "ул. Раковски 1" });
  assert.deepEqual(entranceOf({ label: "Б", managementForm: "ASSOCIATION", address: "", condominiumId: ` ${ID} ` }), { label: "Б", managementForm: "ASSOCIATION", condominiumId: ID });
  for (const bad of [{ label: " " }, { managementForm: "" }, { managementForm: "TENANT" }, { condominiumId: "7" }]) assert.ok("refused" in entranceOf({ label: "А", managementForm: "GA", address: "x", condominiumId: "", ...bad }), JSON.stringify(bad));
  // the API's rule that exactly one of the two is given is the API's: both, or neither, is sent as typed
  assert.ok(!("refused" in entranceOf({ label: "А", managementForm: "GA", address: "x", condominiumId: ID })));
  assert.ok(!("refused" in entranceOf({ label: "А", managementForm: "GA", address: "", condominiumId: "" })));
});

test("PM-BOOK-011 a party is sent with an optional identity that is not kept in the form and not shown back", () => {
  // IdType in Party.kt: the same four, in the same order
  const kotlin = read("../../app/src/main/kotlin/zues/app/registry/Party.kt");
  assert.deepEqual(Object.keys(ID_TYPE), /enum class IdType \{([^}]*)\}/.exec(kotlin)?.[1].split(",").map((s) => s.trim()));
  const e = "0e1f6c2a-0000-4000-8000-000000000001";
  assert.deepEqual(partyOf({ entranceId: e, fullName: " Иван Петров ", idType: "", idValue: "" }), { entranceId: e, fullName: "Иван Петров" });
  assert.deepEqual(partyOf({ entranceId: ` ${e} `, fullName: "Иван", idType: "EGN", idValue: " 7501010001 " }), { entranceId: e, fullName: "Иван", idType: "EGN", idValue: "7501010001" });
  for (const bad of [{ entranceId: " " }, { fullName: " " }, { idType: "SSN" }]) assert.ok("refused" in partyOf({ entranceId: e, fullName: "Иван", idType: "", idValue: "", ...bad }), JSON.stringify(bad));
  // the value is dropped from what the form holds after an answer, and the success line names the person, never the number
  assert.match(code(actions), /const \{ idValue: _kept, \.\.\.values \} = typed;/);
  assert.doesNotMatch(code(forms), /defaultValue=\{v\.idValue\}|state\.done\.idValue/);
  assert.match(code(actions), /done: \{ partyId: answer\.data\.partyId, fullName: body\.fullName \}/);
});

test("PM-BOOK-011 the party's entrance is picked from the list by name: no field to type an id into", () => {
  // every control the forms name "entranceId", by its tag: the picker, and no input — typed or hidden — beside it
  assert.deepEqual([...code(forms).matchAll(/<(\w+)\b[^<>]*\bname=\{?"entranceId"/g)].map((m) => m[1]), ["select"]);
  assert.match(code(forms), /<select name="entranceId" defaultValue=\{v\.entranceId \?\? \(at\.kind === "chosen" \? at\.id : ""\)\} required>\s*<option value="">изберете вход<\/option>/);   // only the console's entrance preselected
  assert.match(code(forms), /\{entranceNames\(entrances\)\.map\(\(e\) => <option key=\{e\.id\} value=\{e\.id\}>\{e\.name\}<\/option>\)\}/);   // shown: the name, nothing else
  assert.match(code(page), /listed\.entrances\.map\(\(\{ id, label \}\) => \(\{ id, label \}\)\)/);   // handed to the browser: no more than that
  assert.deepEqual(partyOf({ entranceId: "", fullName: "Иван", idType: "", idValue: "" }), { refused: "Изберете входа." });
});

test("PM-BOOK-002 a party is registered in the entrance the console is working in: ?entrance= chosen, named as the picker names it", () => {
  const [a, b] = ["0e1f6c2a-0000-4000-8000-000000000001", "7b3d9a10-0000-4000-8000-000000000002"];
  const listed = [{ id: a, label: "А" }, { id: b, label: "А" }];
  assert.deepEqual(consoleEntrance(a, listed), { kind: "chosen", id: a, name: "А · № 0e1f" });
  assert.deepEqual(consoleEntrance(` ${b} `, listed), { kind: "chosen", id: b, name: "А · № 7b3d" });
  assert.equal(consoleEntranceWords(consoleEntrance(a, listed)), "Лицето се вписва във вход А · № 0e1f — входът, с който работите.");
  // the page reads it per request and hands it to the form; the entrance screens' sidebar opens the registry carrying it
  assert.match(code(page), /const at = consoleEntrance\(query\.entrance, choices\);/);
  assert.match(code(page), /<PartyForm entrances=\{choices\} unpicked=\{unpicked\} at=\{at\} \/>/);
  assert.match(code(forms), /\{consoleEntranceWords\(at\)\}/);
  const sidebar = code(read("../app/(console)/entrance/EntranceSidebar.tsx"));
  assert.match(sidebar, /\{ label: "Регистър на входове и лица", href: "\/registry" \}/);
  assert.match(sidebar, /href\.startsWith\("\/entrance"\) \|\| href === "\/registry"/);
  assert.match(sidebar, /FIRM\.map\(\(i\) => \(\s*<Item key=\{i\.label\} \{\.\.\.i\} href=\{own\(i\.href\)\}/);
});

test("PM-BOOK-002 with no entrance chosen — none asked, repeated, or one not listed — the form says so, preselects none and sends nothing", () => {
  const listed = [{ id: ID, label: "А" }];
  for (const asked of [undefined, "", "  ", [ID, ID]]) assert.deepEqual(consoleEntrance(asked, listed), { kind: "none" });
  assert.deepEqual(consoleEntrance("7b3d9a10-0000-4000-8000-000000000002", listed), { kind: "unknown" });   // never sent: not in the list
  assert.equal(consoleEntranceWords({ kind: "none" }), "Не е избран вход. Изберете го тук или отворете регистъра от екрана на входа.");
  assert.match(consoleEntranceWords({ kind: "unknown" }), /^Входът от адреса не е сред входовете, в които имате роля — не е избран вход\./);
  // nothing chosen: the blank option stands, and the form's own check refuses before any call
  assert.deepEqual(partyOf({ entranceId: "", fullName: "Иван", idType: "", idValue: "" }), { refused: "Изберете входа." });
  assert.match(code(actions), /if \("refused" in body\) return \{ values, refused: body\.refused \};\s*const answer = await reach\(\(\) => api\.POST\("\/api\/registry\/parties"/);
});

test("PM-BOOK-011 only entrances sharing a label carry a short number, the first characters of the id that tell them apart", () => {
  const e = (id: string, label: string) => ({ id, label });
  const [a, b, c] = ["0e1f6c2a-0000-4000-8000-000000000001", "7b3d9a10-0000-4000-8000-000000000002", "c52e0f44-0000-4000-8000-000000000003"];
  const names = (...list: { id: string; label: string }[]) => entranceNames(list).map((n) => n.name);
  // a label listed once is the label alone; the two that share one — and only those — are numbered, each keeping its id
  assert.deepEqual(entranceNames([e(a, "А"), e(b, "Б"), e(c, "А")]), [{ id: a, name: "А · № 0e1f" }, { id: b, name: "Б" }, { id: c, name: "А · № c52e" }]);
  assert.deepEqual(names(e(a, "А"), e(b, "Б")), ["А", "Б"]);
  // ids that start alike: as many characters as it takes, and no more for the one already told apart
  const [x, y] = ["abcd1111-0000-4000-8000-000000000001", "abcd1122-0000-4000-8000-000000000002"];
  assert.deepEqual(names(e(x, "А"), e(y, "А"), e(c, "А")), ["А · № abcd111", "А · № abcd112", "А · № c52e"]);
  // labels that differ only in spacing read the same in a list, so both are numbered
  assert.deepEqual(names(e(a, "Вход  А"), e(c, " Вход А ")), ["Вход  А · № 0e1f", " Вход А  · № c52e"]);
  // another label's id that starts alike does not lengthen the number
  assert.deepEqual(names(e(x, "А"), e(c, "А"), e(y, "Б")), ["А · № abcd", "А · № c52e", "Б"]);
});

test("PM-SEC-001 the picker offers what the entrances() read returns, unfiltered; a failed or empty list says so in its place", () => {
  assert.match(code(page), /const \[listed, query\] = await Promise\.all\(\[entrances\(\), searchParams\]\);/);
  assert.doesNotMatch(code(page), /\.filter\(|\.slice\(/);
  assert.match(code(page), /unanswered\(listed\.kind === "unlisted" \? listed : null, "списъка на входовете"\)/);   // the API's refusal in its words
  assert.match(code(page), /choices\.length === 0 \? <NoEntrance onRegistry \/>/);
  assert.match(code(page), /export const dynamic = "force-dynamic";/);   // read per request, as the person signed in
  // with no list, the words stand where the picker would and nothing is sent
  assert.match(code(forms), /\{unpicked \? <div className="wide as-hint">\{unpicked\}<\/div> : \(/);
  assert.match(code(forms), /disabled=\{pending \|\| Boolean\(unpicked\)\}>\{pending \? "Регистрира се…" : "Регистрирай лицето"\}/);
  // an entrance just registered is in the picker without a reload
  assert.match(code(actions), /revalidatePath\("\/registry"\);[^\n]*\n\s*return \{ done: answer\.data \};/);
});

test("PM-SEC-001 who registers is the API's: its 403 in its words, no role gate, no outcome guessed, every form offered", () => {
  for (const [refused, act] of [[entranceRefused, "регистрирате вход"], [partyRefused, "регистрирате лице"]] as const) {
    assert.match(refused(said(403, "само администраторът")), new RegExp(`^Нямате право да ${act}: само администраторът`));
    assert.match(refused(said(400, "give an address")), /^Системата не прие това: give an address/);
  }
  for (const s of [actions, forms, page].map(code)) assert.doesNotMatch(s, /\b(SYS_ADMIN|isAdmin|administers|admin)\b|\.roles\b|\brole\s*(===|!==|\.includes)/);
  assert.match(page, /<EntranceForm \/>\s*<PartyForm entrances=\{choices\} unpicked=\{unpicked\} at=\{at\} \/>/);
  assert.equal((actions.match(/unknownOutcome\(/g) ?? []).length, 2);
  // the sidebar entry equals no card heading, and the buttons are not substrings of one another (the e2e finds a form by its button)
  const sidebar = read("../app/(console)/(firm)/FirmSidebar.tsx");
  const [, entry] = /label: "([^"]+)", href: "\/registry"/.exec(sidebar) ?? [];
  const headings = [...forms.matchAll(/className="wide acct-title">([^<]+)</g)].map((m) => m[1]);
  assert.ok(entry && headings.length === 2 && !headings.includes(entry), headings.join("|"));
  const buttons = [...forms.matchAll(/: "([^"]+)"\}<\/button>/g)].map((m) => m[1]);
  assert.deepEqual(buttons, ["Регистрирай входа", "Регистрирай лицето"]);
  for (const a of buttons) for (const b of buttons) assert.ok(a === b || !b.includes(a), `${a} / ${b}`);
});

test("PM-SEC-001 the empty-list words (#363) are one component, said no more than the API says, and tell nobody to register an entrance", () => {
  const consoleDir = new URL("../app/(console)/", import.meta.url);
  const component = read("../app/(console)/NoEntrance.tsx");
  assert.match(component, /не заемате роля в нито един/);
  assert.doesNotMatch(code(component), /Регистрирайте/);
  const walk = (dir: URL): string[] => readdirSync(dir, { withFileTypes: true }).flatMap((e) => (e.isDirectory() ? walk(new URL(`${e.name}/`, dir)) : [new URL(e.name, dir).pathname]));
  const old = walk(consoleDir).filter((f) => /\.tsx?$/.test(f) && readFileSync(f, "utf8").includes("Няма регистриран вход"));
  assert.deepEqual(old, [], "the old words are gone from every screen");
  const used = walk(consoleDir).filter((f) => /page\.tsx$/.test(f) && readFileSync(f, "utf8").includes('kind === "none" && <NoEntrance />'));
  assert.equal(used.length, 43);   // WEB-108: the assembly's minutes, the book's disclosures; WEB-114: the ЗМДТ statement, containers, the arrears notice; WEB-115: the handover pack, the assembly's documents; WEB-116: work orders, defects; WEB-140: staff and powers; WEB-141: the firm's contract; WEB-147: posted notices; WEB-155: the go-live check
});
