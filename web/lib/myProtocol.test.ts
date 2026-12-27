import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { myProtocolHref, myProtocolView } from "./myProtocol.ts";
import { unansweredBy } from "./refusal.ts";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8").replace(/\/\*[^]*?\*\/|\/\/.*$/gm, "");   // the code, not the rules quoted in comments
const dir = "../app/(resident)/my/protocols/[entranceId]/[documentId]";
const [page, actions] = [read(`${dir}/page.tsx`), read(`${dir}/actions.ts`)];

const E = "11111111-1111-1111-1111-111111111111", D = "22222222-2222-2222-2222-222222222222";
const ME = "33333333-3333-3333-3333-333333333333", MANAGER = "44444444-4444-4444-4444-444444444444";
const signed = (partyId: string, capacity: "MANAGER" | "OWNER_OR_USER") => ({ partyId, capacity, signedAt: "2026-12-27T08:15:00Z", signedHash: "h" });
const protocol = (signatures: ReturnType<typeof signed>[], complete = false) => ({
  documentId: D, contentHash: "h", violationId: E, drawnOn: "2026-12-20", complete, signatures,
  required: { executive: "MANAGER" as const, boardMembers: [], manager: MANAGER, ownersOrUsers: 2 },
});

test("PM-DOC-003 an owner who may sign reads the protocol and signs it", () => {
  assert.equal(myProtocolHref(E, D), `/my/protocols/${E}/${D}`);
  assert.equal(myProtocolHref(E, "../x"), null);
  const before = myProtocolView(protocol([signed(MANAGER, "MANAGER")]), ME);
  assert.deepEqual([before.drawnOn, before.offersSigning, before.mine], ["20.12.2026", true, false]);
  assert.deepEqual(before.signatures, ["управител · 27.12.2026 10:15"]);          // another signatory by capacity, never an id
  const after = myProtocolView(protocol([signed(ME, "OWNER_OR_USER")]), ME);
  assert.deepEqual([after.offersSigning, after.mine], [false, true]);             // no second signature
  assert.deepEqual(after.signatures, ["собственик или ползвател (вие) · 27.12.2026 10:15"]);
  assert.equal(myProtocolView(protocol([], true), ME).offersSigning, false);      // complete
  assert.equal(myProtocolView(protocol([]), null).offersSigning, false);          // nobody known to sign as
  assert.match(page, /api\.GET\("\/api\/evidence\/entrances\/\{entranceId\}\/constative-protocols\/\{documentId\}"/);
  assert.match(page, /api\.GET\("\/api\/evidence\/entrances\/\{entranceId\}\/documents\/\{documentId\}\/content"[^)]*parseAs: "text"/);
  assert.match(page, /p\.offersSigning && shown !== null && \(\s*<form action=\{signProtocol\}>/);
  assert.match(actions, /api\.POST\("\/api\/evidence\/entrances\/\{entranceId\}\/constative-protocols\/\{documentId\}\/signatures", \{ params: \{ path: \{ entranceId, documentId \} \} \}\)/);   // no body: the sign-in signs
});

test("PM-SEC-002 a refused read shows the API's words and no sign button", () => {
  const error = "refused by the policy (PM-SEC-001)";
  assert.equal(unansweredBy({ error: { error, rule: "PM-SEC-001" }, response: { status: 403 } }, "протокола"), `Нямате право да четете протокола: ${error}`);
  // the page returns there: before the text, the sign-in's party or the form are asked for or rendered
  assert.match(page, /if \(!read\?\.data\) return <>\{head\}<p role="alert">\{unansweredBy\(read, "протокола"\)\}<\/p><\/>;/);
  const refused = page.indexOf("if (!read?.data) return");
  assert.ok(refused > 0 && refused < page.indexOf("<form") && refused < page.indexOf("/documents/{documentId}/content"));
});

test("PM-DOC-003 the console gives the link a signatory signs by", () => {
  assert.match(read("../app/(console)/entrance/constative-protocols/page.tsx"), /myProtocolHref\(entranceId, documentId\)/);
});
