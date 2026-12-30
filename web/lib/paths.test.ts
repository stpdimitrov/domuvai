// WEB-157: macOS's disk ignores case, and an import names no extension. So `./paperAct` beside `PaperAct.tsx` resolved
// to the component there and to the server action on Linux — CI could not see it.
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { test } from "node:test";

test("no two files under web/ differ only by letter case or extension", () => {
  // the tree as it stands, new files included; what git ignores (node_modules, .next, tsbuildinfo) is not source
  const files = execFileSync("git", ["ls-files", "--cached", "--others", "--exclude-standard"], {
    cwd: new URL("..", import.meta.url), encoding: "utf8",
  }).split("\n").filter(Boolean);
  const seen = new Map<string, string>();
  const clashes: string[] = [];
  for (const file of files) {
    const key = file.replace(/\.[^./]+$/, "").toLowerCase();
    const other = seen.get(key);
    if (other) clashes.push(`${other} <> ${file}`);
    else seen.set(key, file);
  }
  assert.ok(files.length > 0);
  assert.deepEqual(clashes, []);
});
