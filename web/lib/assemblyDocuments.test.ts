import assert from "node:assert/strict";
import { test } from "node:test";
import { papersOf, shownOf } from "./assemblyDocuments.ts";

const item = (ordinal: number, text: string) => ({ agendaItemId: `id-${ordinal}`, ordinal, text });
const documents = { notice: "ПОКАНА\n1. А", attendanceSheet: "СПИСЪК", ballots: [item(1, "Б1"), item(2, "Б2")], protocol: "ПРОТОКОЛ\n1. А", extracts: [item(1, "И1")] };

test("PM-GA-026 the five papers are shown with the API's text unchanged, none typed in the web", () => {
  const papers = papersOf(documents);
  assert.deepEqual(papers.map((p) => p.key), ["notice", "attendance", "ballot-1", "ballot-2", "protocol", "extract-1"]);
  assert.deepEqual(papers.map((p) => p.text), ["ПОКАНА\n1. А", "СПИСЪК", "Б1", "Б2", "ПРОТОКОЛ\n1. А", "И1"]);
  assert.deepEqual(shownOf(papers, "protocol").map((p) => p.key), ["protocol"]);
  assert.equal(shownOf(papers, undefined).length, 6);
  assert.equal(shownOf(papers, "extract-9").length, 6);
});
