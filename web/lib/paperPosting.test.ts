import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { paperPostingRead, paperPostingRefused } from "./paperDecision.ts";
import { postedFacts } from "./protocol.ts";

const read = (f: string) => readFileSync(new URL(`../app/(console)/entrance/paper-decisions/${f}`, import.meta.url), "utf8").replace(/\/\*[^]*?\*\/|\/\/.*$/gm, "");   // the code, not the rules quoted in comments
const [actions, form, page] = ["actions.ts", "PaperPostingForm.tsx", "page.tsx"].map(read);
const post = actions.slice(actions.indexOf("export async function postPaper("));
const posting = { id: "p", postedOn: "2026-12-03", place: "Таблото до входа", annulmentCloses: "2027-01-04" };

test("PM-GA-020 a paper decision's posting is shown as the API read it: day, place and the last day to seek annulment", () => {
  const shown = paperPostingRead({ data: posting, response: { status: 200 } });
  assert.deepEqual(shown, { posted: posting, open: false });
  // a last day no counting from this posting gives: what is shown is the answer's, not the web's
  assert.deepEqual(postedFacts(shown.posted!), [["Протокол обявен", "03.12.2026"], ["Място на съобщението", "Таблото до входа"], ["Обжалване до", "04.01.2027"]]);
  assert.match(form, /const posted = read \?\? state\.posted;\s*if \(posted\) \{[^]*postedFacts\(posted\)\.map/);
  assert.doesNotMatch(`${form}${post}`, /\b30\b|setDate|getTime|Date\.parse|new Date/);
});

test("PM-GA-020 none entered (the API's 404) offers the form; any other answer is said in the API's words, with no form", () => {
  assert.deepEqual(paperPostingRead({ error: { error: "no posting" }, response: { status: 404 } }), { open: true });
  assert.deepEqual(paperPostingRead({ error: { error: "not yours", rule: "PM-SEC-001" }, response: { status: 403 } }),
    { open: false, failed: "Нямате право да четете обявяването на протокола: PM-SEC-001: not yours" });
  assert.deepEqual(paperPostingRead(null), { open: false, failed: "Бекендът не подаде обявяването на протокола." });
  assert.match(page, /api\.GET\("\/api\/assembly\/entrances\/\{entranceId\}\/paper-decisions\/\{paperDecisionId\}\/protocol-posting"[^]*\.then\(paperPostingRead\)/);
  assert.match(page, /<PaperPostingForm entrance=\{view\.entrance\.id\} decision=\{d\.id\} mintedKey=\{randomUUID\(\)\} read=\{postings\[i\]\.posted\} open=\{postings\[i\]\.open\} \/>/);
  assert.match(form, /if \(!open && !state\.refused\) return null;/);
});

test("PM-GA-020 a blank place is refused before the call; the API's refusal is shown in its words, the form kept", () => {
  assert.match(post, /const posting = postingOf\(\{ postedOn: values\.postedOn, place: values\.place \}\);\s*if \("refused" in posting\) return \{ refused: posting\.refused, values, key \};/);
  assert.match(post, /body: posting,/);
  assert.match(form, /<input type="text" name="place" defaultValue=\{v\.place\} required \/>/);
  const error = "the notice that the minutes were drawn up is posted at a visible, publicly accessible place: name it (PM-GA-020)";
  assert.equal(paperPostingRefused({ error: { error, rule: "PM-GA-020" }, response: { status: 400 } }), `Системата не прие това: ${error}`);
  assert.match(post, /refused: paperPostingRefused\(answer\), values/);
  assert.match(form, /<form action=\{act\}[^]*\{state\.refused && <div className="as-refused" role="alert">\{state\.refused\}<\/div>\}/);
});

test("PM-SYS-014 the posting goes under the form's key: kept when the answer is lost or a 5xx, renewed after a refusal", () => {
  assert.match(post, /header: \{ "Idempotency-Key": key \}/);
  assert.match(post, /refused: unknownOutcome\("вписването на обявяването"\), values, key \}/);
  assert.match(post, /key: answer\.response\.status < 500 \? randomUUID\(\) : key \}/);
  assert.match(form, /<input type="hidden" name="key" value=\{state\.key \?\? mintedKey\} \/>/);
  assert.equal(actions.match(/api\.POST\(\s*"[^"]*\/protocol-posting"/g)?.length, 1);
});
