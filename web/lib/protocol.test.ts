import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { postedFacts, postingOf } from "./protocol.ts";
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
  assert.match(form, /\{state\.refused && <div className="as-refused" role="alert">\{state\.refused\}<\/div>\}/);
});

test("PM-GA-023 the last day to seek annulment and the place are shown as the API answered them", () => {
  // a last day no counting from this posting gives: what is shown is the answer's, not the web's
  assert.deepEqual(postedFacts({ postedOn: "2026-12-03", place: "Таблото", annulmentCloses: "2027-03-17" }), [
    ["Протокол обявен", "03.12.2026"], ["Място на съобщението", "Таблото"], ["Обжалване до", "17.03.2027"],
  ]);
  assert.match(post, /revalidatePath\("\/entrance\/assembly"\);\s*return \{ posted: answer\.data \};/);
  assert.match(form, /if \(state\.posted\) \{[^]*postedFacts\(state\.posted\)\.map/);
  assert.ok(form.indexOf("if (state.posted)") < form.indexOf("if (entered) return null;"));   // the answer outlasts the reread page
  assert.match(page, /a\.status === "OPEN" && \(\s*<ProtocolForm key=\{a\.id\}/);
  assert.match(page, /entered=\{Object\.values\(decisions\)\.some\(\(d\) => d\.ok && d\.data\.protocolPostedOn\)\} \/>/);   // posted once: no form where a decision carries it
  assert.doesNotMatch(`${form}${post}${read("./protocol.ts")}`, /\b30\b|setDate|getTime|Date\.parse|new Date/);
});
