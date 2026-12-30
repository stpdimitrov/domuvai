#!/usr/bin/env python3
"""T-10 (#342), T-11 (#533, #534): what tools/check.sh does per lane, and what a failing gate prints.
A copy of check.sh runs against a stub gates.sh, gradlew and docker."""
import json
import os
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

CHECK = Path(__file__).with_name("check.sh")
GUARDS = ("--tests zues.app.compliance.ProcessingRegisterTest --tests zues.app.law.LawVersionIT "
          "--tests zues.app.money.BasisAsStoredIT --tests zues.app.identity_org.BasisAsStoredIT")


def check(lane, gradle='echo "GRADLE $*" >> ran', docker="exit 1", **extra):
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        (root / "tools").mkdir()
        (root / "app/src/test/kotlin/zues/app/money").mkdir(parents=True)
        (root / "app/src/test/kotlin/zues/app/law").mkdir()
        for module in ("kernel", "law", "charges"):
            (root / module).mkdir()
            (root / module / "build.gradle.kts").touch()
        shutil.copy(CHECK, root / "tools/check.sh")
        gates = 'cat ran 2>/dev/null; echo "TESTS=$GATES_TESTS"'   # prints what Gradle ran before the gate pack
        for stub, body in (("tools/gates.sh", gates), ("gradlew", gradle), ("docker", docker)):
            (root / stub).write_text(f"#!/bin/sh\n{body}\n")
            (root / stub).chmod(0o755)
        env = {**os.environ, "PATH": f"{root}{os.pathsep}{os.environ['PATH']}"}
        env.pop("GATES_TESTS", None)
        env.pop("DOMUVAI_NO_DOCKER", None)
        env.update(extra)
        done = subprocess.run(["bash", str(root / "tools/check.sh"), lane], env=env, capture_output=True, text=True)
        return done.returncode, done.stdout


class CheckSh(unittest.TestCase):
    def test_web_builds_the_spec_then_selects_the_web_check_and_says_nothing_about_docker(self):
        self.assertEqual(check("web"), (0,
            "GRADLE -q :app:test --tests zues.app.OpenApiContractTest\n"
            "TESTS=npm --prefix web run --silent check\n"))

    def test_web_stops_with_one_line_naming_the_cause_when_the_spec_cannot_be_built(self):
        cause = "ERROR: JAVA_HOME is not set and no 'java' command could be found in your PATH."
        self.assertEqual(check("web", f'printf "\\n%s\\n\\nPlease set it.\\n" "{cause}" >&2; exit 1'),
                         (1, f"check.sh: could not build the API spec (needs JDK 21): {cause}\n"))

    def test_gradles_headings_are_skipped_for_the_line_that_says_why(self):
        log = ["", "FAILURE: Build failed with an exception.", "", "* What went wrong:",
               "Execution failed for task ':app:test'.", "> No matching toolchains found."]
        printf = "printf '%s\\n' " + " ".join(f'"{line}"' for line in log)
        self.assertEqual(check("web", f"{printf}; exit 1"),
                         (1, "check.sh: could not build the API spec (needs JDK 21): > No matching toolchains found.\n"))

    def test_the_gate_pack_prints_a_budget_overrun_and_a_failing_node_test(self):
        function = re.search(r"^errors\(\) \{.*?^\}$", CHECK.with_name("gates.sh").read_text(), re.M | re.S).group()
        wanted = ["/me is over the budget: 9 B, 1 B over", "PM-SYS-015: no entry of web/budget.json is in force",
                  "✖ the resident page renders (3ms)"]   # one line for each part of the pattern
        with tempfile.NamedTemporaryFile("w", suffix=".log", encoding="utf-8") as log:
            log.write("\n".join(["✔ a refusal is not an error", *wanted]) + "\n")   # a passing line matches too
            log.flush()
            shown = subprocess.run(["bash", "-c", f'{function}\nerrors "$1"', "-", log.name],
                                   capture_output=True, text=True).stdout.splitlines()
        for line in wanted:
            self.assertIn(line, shown)

    def test_the_web_script_runs_test_types_build_and_budget_failing_on_the_first(self):
        package = json.loads((CHECK.parent.parent / "web/package.json").read_text())
        self.assertEqual(package["scripts"]["check"], "npm test && tsc --noEmit && npm run build && npm run budget")

    def test_unknown_lane_exits_2_with_the_message(self):
        self.assertEqual(check("nope"), (2, "check.sh: no tests for lane 'nope'\n"))

    def test_a_lane_runs_its_package_and_the_whole_schema_guards(self):
        self.assertEqual(check("money", docker="exit 0"), (0,
            f"TESTS=./gradlew -q :charges:test :app:test --tests zues.app.money.* --tests zues.app.OpenApiContractTest {GUARDS}\n"))
        self.assertEqual(check("kernel", docker="exit 0"), (0,
            f"TESTS=./gradlew -q :kernel:test :app:test --tests zues.app.OpenApiContractTest {GUARDS}\n"))

    def test_a_pure_module_runs_its_own_tests_beside_the_app_side(self):
        self.assertEqual(check("law", docker="exit 0"), (0,
            f"TESTS=./gradlew -q :law:test :app:test --tests zues.app.law.* --tests zues.app.OpenApiContractTest {GUARDS}\n"))
        self.assertEqual(check("charges", docker="exit 0"), (0,
            f"TESTS=./gradlew -q :charges:test :app:test --tests zues.app.OpenApiContractTest {GUARDS}\n"))

    def test_every_guard_names_a_test_class_that_exists(self):
        sources = CHECK.parent.parent / "app/src/test/kotlin"
        for name in GUARDS.replace("--tests ", "").split():
            self.assertTrue((sources / (name.replace(".", "/") + ".kt")).is_file(), name)

    def test_docker_down_stops_the_check_unless_it_is_waived(self):
        code, out = check("money")
        self.assertEqual(code, 1)
        self.assertIn("Docker is down", out)
        self.assertNotIn("TESTS=", out)
        code, out = check("money", DOMUVAI_NO_DOCKER="1")
        self.assertEqual(code, 0)
        self.assertIn("! Docker is down — every *IT will SKIP\nTESTS=", out)


if __name__ == "__main__":
    unittest.main()
