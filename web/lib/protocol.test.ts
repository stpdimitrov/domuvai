import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { postedFacts, postingOf, postingRead } from "./protocol.ts";
import { undoneBy } from "./refusal.ts";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8").replace(/\/\*[^]*?\*\/|\/\/.*$/gm, "");   // the code, not the rules quoted in comments
const [actions, form, page] = ["actions.ts", "ProtocolForm.tsx", "page.tsx"].map((f) => read(`../app/(console)/entrance/assembly/${f}`));
const post = actions.slice(actions.indexOf("export async function postProtocol("), actions.indexOf("export type ProxyState"));

test("PM-GA-020 a blank place is refused in the form; the day and the trimmed place are what is sent", () => {
  for (const place of ["", "   ", "\n\t"]) assert.match((postingOf({ postedOn: "2026-12-03", place }) as { refused: string }).refused, /място/);
  assert.ok("refused" in postingOf({ postedOn: "", place: "Входна врата" }));
  assert.deepEqual(postingOf({ postedOn: "2026-12-03", place: "  Таблото до входната врата " }), { postedOn: "2026-12-03", place: "Таблото до входната врата" });
  assert.match(form, /<input type="text" name="place" defaultValue=\{v\.place\} required \/>/);
  assert.match(post, /\["entrance", "assembly", "postedOn", "place"\]/);
  assert.match(post, /const posting = postingOf\(\{ postedOn: values\.postedOn, place: values\.place \}\);\s*if \("refused" in posting\) return \{ refused: posting\.refused, values, key \};/);
  assert.match(post, /body: posting,/);
});

test("PM-GA-020 the API's 400 for a posting without a place is shown in its words, naming the rule", () => {
  const error = "the notice that the minutes were drawn up is posted at a visible, publicly accessible place: name it (PM-GA-020)";
  const answer = { error: { error, rule: "PM-GA-020" }, response: { status: 400 } };
  assert.equal(undoneBy(answer, "впишете обявяването на протокола"), `Системата не прие това: ${error}`);
  assert.match(post, /refused: undoneBy\(answer, "впишете обявяването на протокола"\), values/);
  assert.match(form, /<form action=\{act\}[^]*\{state\.refused && <div className="as-refused" role="alert">\{state\.refused\}<\/div>\}/);   // in the form
  assert.match(form, /if \(posted\) \{\s*return \(\s*<>\s*\{state\.refused && <div className="as-refused" role="alert">/);   // and above a posting the reread shows
});

test("PM-GA-023 the last day to seek annulment and the place are shown as the API answered them", () => {
  // a last day no counting from this posting gives: what is shown is the answer's, not the web's
  assert.deepEqual(postedFacts({ postedOn: "2026-12-03", place: "Таблото", annulmentCloses: "2027-03-17" }), [
    ["Протокол обявен", "03.12.2026"], ["Място на съобщението", "Таблото"], ["Обжалване до", "17.03.2027"],
  ]);
  assert.match(post, /revalidatePath\("\/entrance\/assembly"\);\s*return \{ posted: answer\.data \};/);
  assert.match(form, /const posted = read \?\? state\.posted;\s*if \(posted\) \{[^]*postedFacts\(posted\)\.map/);   // the answer to the write outlasts a failed reread
  assert.doesNotMatch(`${form}${post}${read("./protocol.ts")}`, /\b30\b|setDate|getTime|Date\.parse|new Date/);
});

const posting = { id: "p", postedOn: "2026-12-03", place: "Таблото", annulmentCloses: "2027-03-17" };

test("PM-GA-020 an opened assembly's posting is read from the API and shown; its 404 offers the form", () => {
  assert.deepEqual(postingRead({ ok: true, data: posting }), { posted: posting, open: false });
  assert.deepEqual(postingRead({ ok: false, by: { status: 404, message: "HTTP 404" } }), { open: true });
  assert.match(page, /^\s*open \? reach\(\(\) => api\.GET\("\/api\/assembly\/entrances\/\{entranceId\}\/assemblies\/\{assemblyId\}\/protocol-posting", of\)\) : null,/m);
  assert.match(page, /posting: part\(posting\),/);
  assert.match(page, /const protocol = postingRead\(shown\.posting\);/);
  assert.match(page, /a\.status === "OPEN" && \(\s*<>[^]*<ProtocolForm key=\{a\.id\}[^>]* read=\{protocol\.posted\} open=\{protocol\.open\} \/>/);
  assert.match(form, /if \(!open && !state\.refused\) return null;/);   // posted once: the form only where the API says it is not
});

test("PM-GA-023 a posting read without a place keeps the API's day and last day to seek annulment", () => {
  const read = postingRead({ ok: true, data: { postedOn: "2026-12-03", annulmentCloses: "2027-03-17" } });
  assert.deepEqual(postedFacts(read.posted!), [["Протокол обявен", "03.12.2026"], ["Място на съобщението", "—"], ["Обжалване до", "17.03.2027"]]);
});

test("PM-SEC-001 a refused read of the posting is said in the API's words and offers no form", () => {
  assert.deepEqual(postingRead({ ok: false, by: { status: 403, message: "PM-SEC-001: no role here" } }),
    { open: false, failed: "Нямате право да четете обявяването на протокола: PM-SEC-001: no role here" });
  assert.deepEqual(postingRead({ ok: false, by: null }), { open: false, failed: "Бекендът не подаде обявяването на протокола." });
  assert.equal(postingRead({ ok: false, by: { status: 500, message: "HTTP 500" } }).open, false);
  assert.match(page, /\{protocol\.failed && <div className="as-note" style=\{FAILED\}>\{protocol\.failed\}<\/div>\}/);
});
