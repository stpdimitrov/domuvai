/**
 * Rule: PM-SEC-012 — "Personal data from the owners' book MUST NOT persist on a device beyond the session. Only the
 * viewer's own data MAY be cached for offline use." The web keeps nothing on the device but the vote queue and, for
 * the browser session only, the flag that the assistant's disclosure was shown (WEB-138): a source scan fails the
 * build if any other file touches the browser's stores, and the queue's record holds the
 * viewer's own pending vote — ids, a choice and a key — never a name, a unit or an amount of the book.
 */
import assert from "node:assert/strict";
import { readdirSync, readFileSync, statSync } from "node:fs";
import { join, relative } from "node:path";
import { test } from "node:test";
import { enqueue, type QueuedVote, type Shelf } from "./voteQueue.ts";

const WEB = new URL("..", import.meta.url).pathname;
const SKIP = new Set(["node_modules", ".next", "api"]);   // lib/api is the generated contract: types, no code that runs
const code = (s: string) => s.replace(/\/\*[^]*?\*\/|(^|[^:])\/\/.*$/gm, "$1");
const sources = (dir: string): string[] => readdirSync(dir).flatMap((n) => {
  const p = join(dir, n);
  if (statSync(p).isDirectory()) return SKIP.has(n) ? [] : sources(p);
  return /\.(ts|tsx|js|mjs)$/.test(n) && !/\.test\.ts$/.test(n) ? [relative(WEB, p)] : [];
});
// The browser's stores that outlive a page: Web Storage, IndexedDB, the Cache API, a service worker's, a script-set cookie.
const LASTING = /\b(localStorage|sessionStorage|indexedDB|caches|serviceWorker|openDatabase)\b|document\.cookie\s*=/;
const QUEUE = "app/(console)/entrance/assembly/VoteForm.tsx";
const FLAG = "app/(resident)/my/assistant/Assistant.tsx";

test("PM-SEC-012 no file but the vote queue keeps anything on the device", () => {
  const all = [...sources(join(WEB, "app")), ...sources(join(WEB, "lib")), "middleware.ts"];
  assert.ok(all.includes(QUEUE) && all.includes("lib/book.ts"), "the scan reaches the console's pages and its helpers");
  const keeping = all.filter((f) => LASTING.test(code(readFileSync(join(WEB, f), "utf8"))));
  assert.deepEqual(keeping, [QUEUE, FLAG], "only the vote form and the assistant's disclosure flag");
  const flag = code(readFileSync(join(WEB, FLAG), "utf8"));
  assert.deepEqual(flag.match(/\b(localStorage|sessionStorage|indexedDB|caches)\b/g), ["sessionStorage"]);
  assert.match(flag, /firstContact\(sessionStorage\)/, "handed to the flag alone, which writes a constant");
  const form = code(readFileSync(join(WEB, QUEUE), "utf8"));
  assert.deepEqual([...new Set(form.match(/\b(localStorage|sessionStorage|indexedDB|caches)\b/g))], ["localStorage"]);
  assert.doesNotMatch(form, /localStorage\.(setItem|getItem)/, "the form writes nothing itself: the queue does, and only votes");
});

test("PM-SEC-012 a stolen phone exposes one household's data at most — the queue holds the viewer's own vote, no name, no unit", () => {
  const m = new Map<string, string>();
  const shelf: Shelf = { getItem: (k) => m.get(k) ?? null, setItem: (k, v) => void m.set(k, v) };
  const id = (n: number) => `${n}0000000-0000-4000-8000-000000000000`;
  const vote = { key: id(1), by: id(2), entrance: id(3), assembly: id(4), item: id(5), ownerPartyId: id(6), choice: "FOR", correction: "" };
  // A caller that hands the queue more than a vote — the owner's name, a unit, a debt — has it dropped, not kept.
  assert.ok(enqueue(shelf, { ...vote, ownerName: "Иван Петров", unit: "ап. 7", debtMinor: 12345 } as QueuedVote));
  assert.deepEqual([...m.keys()], ["domuvai.queue.votes"], "one entry on the device, the queue's");
  const kept = JSON.parse(m.get("domuvai.queue.votes")!) as Record<string, string>[];
  assert.deepEqual(kept, [vote]);
  assert.deepEqual(Object.keys(kept[0]).sort(), ["assembly", "by", "choice", "correction", "entrance", "item", "key", "ownerPartyId"]);
  assert.doesNotMatch(m.get("domuvai.queue.votes")!, /Иван|ап\. 7|12345/);
});
