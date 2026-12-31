// WEB-172: each resident page is run as it is written, with the api stubbed to record what it is asked. The page's
// TSX is transpiled by the project's own TypeScript; its "@/lib/..." imports are the real modules.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import ts from "typescript";
import { occupantOnly } from "./occupant.ts";
import { blocks } from "./mine.ts";

const E = "11111111-1111-4111-8111-111111111111";
const U = "22222222-2222-4222-8222-222222222222";
const row = (titleRole: string, unitId = U) => ({ unitId, entranceId: E, entranceLabel: "вх. А", designation: "ап. 1", unitType: "APARTMENT", titleRole });
const OCCUPANT = [row("OCC")];

type El = { type: unknown; props: Record<string, unknown> };
type Page = (props: unknown) => unknown;

/** Runs a resident page or component for a person holding [rows]; gives what it asked the api and what it put on screen. */
async function run(file: string, rows: object[]) {
  const asked: string[] = [];
  const api = { GET: async (path: string) => {
    asked.push(path);
    const data = path === "/api/registry/me/units" ? rows : path.endsWith("/statement") ? { lines: [], remissions: [], balanceMinor: 0 } : path.endsWith("/posted-notices") ? { invitations: [], protocols: [] } : undefined;
    return { data, error: {}, response: { status: data ? 200 : 403 } };
  } };
  const jsx = (type: unknown, props: Record<string, unknown>) => ({ type, props });
  const load = async (path: URL): Promise<Page> => {
    const code = ts.transpileModule(readFileSync(path, "utf8"), { compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, jsx: ts.JsxEmit.ReactJSX, esModuleInterop: true } }).outputText;
    const modules = new Map<string, unknown>();
    for (const [, name] of code.matchAll(/require\("([^"]+)"\)/g)) {
      modules.set(name,
        name === "react/jsx-runtime" ? { jsx, jsxs: jsx, Fragment: "" }
        : name === "next/server" ? { connection: async () => {} }
        : name === "next/headers" ? { cookies: async () => ({ get: () => undefined }) }
        : name === "@/lib/api/client" ? { api }
        : name === "@/lib/auth/server" ? { currentSession: async () => ({ name: "Обитател" }) }
        : name === "@/lib/auth/gate" ? { LOGOUT: "/auth/logout" }
        : name === "@/lib/console" ? {}   // console helpers reach the client through an alias Node does not resolve; no occupant page gets to them
        : name.startsWith("@/lib/") ? await import(new URL(`${name.slice(6)}.ts`, import.meta.url).href)
        : name.endsWith(".css") || name.endsWith("actions") || name === "node:crypto" || name === "./Assistant" || name === "./Certificate" ? {}
        : { default: await load(new URL(`${name}.tsx`, path)) });
    }
    const exports: Record<string, unknown> = {};
    new Function("require", "exports", code)((name: string) => modules.get(name), exports);
    return (exports.default ?? exports.GET) as Page;
  };
  const text: string[] = [];
  const hrefs: string[] = [];
  const walk = async (node: unknown): Promise<void> => {
    if (Array.isArray(node)) { for (const n of node) await walk(n); return; }
    if (typeof node === "string") { text.push(node); return; }
    if (!node || typeof node !== "object") return;
    const { type, props } = node as El;
    if (typeof type === "function") return walk(await (type as Page)(props));
    if (typeof props.href === "string") hrefs.push(props.href);
    await walk(props.children);
  };
  const page = await load(new URL(`../app/(resident)/${file}`, import.meta.url));
  const params = Promise.resolve({ entranceId: E, unitId: U, assemblyId: U, documentId: U });
  if (file.endsWith("route.ts")) {
    const answer = await (page as unknown as (request: unknown, context: unknown) => Promise<Response>)(null, { params });
    text.push(await answer.text());
  } else await walk(await page({ params, searchParams: Promise.resolve({ entrance: E, id: U }), children: null }));
  return { asked, hrefs, text: text.join(" ") };
}

const UNITS = "/api/registry/me/units";   // the asker's own rows: how a page knows the role
const GRANTED = [UNITS, "/api/money/units/{unitId}/statement", "/api/assembly/entrances/{entranceId}/posted-notices"];
const PAGES = ["layout.tsx", "my/page.tsx", "my/statement/[unitId]/page.tsx", "my/assistant/page.tsx", "my/declaration/[unitId]/page.tsx",
  "my/building/[entranceId]/page.tsx", "my/building/[entranceId]/assembly/[assemblyId]/page.tsx", "my/building/[entranceId]/defects/page.tsx", "my/building/[entranceId]/defects/photo/[documentId]/route.ts",
  "my/building/[entranceId]/execution/page.tsx", "my/building/[entranceId]/finances/page.tsx", "my/building/[entranceId]/fund/page.tsx", "my/building/[entranceId]/petition/page.tsx"];
const OPEN = new Set(["layout.tsx", "my/page.tsx", "my/statement/[unitId]/page.tsx"]);

test("PM-SEC-002 an occupant's pages ask for nothing but the unit's charges and the posted notices", async () => {
  for (const file of PAGES) {
    const { asked, text } = await run(file, OCCUPANT);
    assert.deepEqual(asked.filter((p) => !GRANTED.includes(p)), [], file);
    if (!OPEN.has(file)) assert.match(text, /Нямате право да четете .+PM-SEC-002/, file);
  }
  const home = await run("my/page.tsx", OCCUPANT);
  assert.deepEqual([...new Set(home.asked)].sort(), [...GRANTED].sort());
  assert.match(home.text, /Обявени съобщения/);
});

test("PM-SEC-001 an occupant is linked to the statement and to no page OCC is refused; an owner or user there keeps theirs", async () => {
  assert.deepEqual((await run("my/page.tsx", OCCUPANT)).hrefs, [`/my/statement/${U}`]);
  assert.deepEqual((await run("layout.tsx", OCCUPANT)).hrefs, ["/manifest.webmanifest", "/my"]);
  for (const role of ["OWN", "USR"]) {
    const held = [row(role), row("OCC")];
    assert.ok((await run("layout.tsx", held)).hrefs.includes("/my/assistant"), role);
    assert.ok((await run("my/page.tsx", held)).hrefs.includes(`/my/building/${E}`), role);
    assert.ok((await run("my/building/[entranceId]/fund/page.tsx", held)).asked.length > 1, role);
    assert.ok((await run("my/declaration/[unitId]/page.tsx", held)).asked.length > 1, role);
  }
  // an owner of one unit who also occupies another of the same entrance: the entrance's pages are theirs
  assert.equal(occupantOnly([row("OWN"), row("OCC", E)], { entranceId: E }), false);
  assert.equal(occupantOnly([], { entranceId: E }), false);
  // the statement is linked once per unit: by the OWN block, else by the OCC one
  assert.deepEqual(blocks([row("OCC"), row("OWN")]).map((b) => b.statementHref), [null, `/my/statement/${U}`]);
  assert.deepEqual(blocks([row("OCC"), row("USR")]).map((b) => b.statementHref), [`/my/statement/${U}`, null]);
});
