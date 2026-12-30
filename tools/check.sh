#!/usr/bin/env bash
# T-05 — one quiet call before any push: a lane's tests + every python gate, generator and the
# "generated files committed" check of tools/gates.sh. Prints one line per step, error lines only on failure.
#   tools/check.sh            all tests (as CI)
#   tools/check.sh law        also :law:test (kernel, charges likewise; money runs :charges:test)
#   tools/check.sh money      zues.app.money.* and the whole-schema guards below. Docker must be up (the session hook
#                             starts it); DOMUVAI_NO_DOCKER=1 goes on without it, and every *IT skips
#   tools/check.sh web        the web's own check: test, type-check, build, budget (web/package.json; no Docker),
#                             after building the API spec gate 6 reads (JDK 21)
set -uo pipefail
cd "$(dirname "$0")/.."
export LC_ALL=C.UTF-8 LANG=C.UTF-8 TESTCONTAINERS_RYUK_DISABLED=true   # non-ASCII test class names
lane=${1:-}
# These read every table the migrations create, so any lane's new table can break them; a lane's own tests miss it.
guards="--tests zues.app.compliance.ProcessingRegisterTest --tests zues.app.law.LawVersionIT"
guards+=" --tests zues.app.money.BasisAsStoredIT --tests zues.app.identity_org.BasisAsStoredIT"
if [ "$lane" = web ]; then export GATES_TESTS="npm --prefix web run --silent check"   # gates.sh word-splits it: no &&
  # No Gradle step among the web's checks: without this, gate 6 reads whatever spec an earlier run left, or none (#533).
  [ -z "${JAVA_HOME:-}" ] && [ -d /usr/local/opt/openjdk@21 ] && export JAVA_HOME=/usr/local/opt/openjdk@21   # as gates.sh
  spec=$(./gradlew -q :app:test --tests zues.app.OpenApiContractTest 2>&1) || {
    echo "check.sh: could not build the API spec (needs JDK 21): $(grep -m1 -vE '^[[:space:]]*$|^FAILURE:|What went wrong|Execution failed for task|Could not determine the dependencies' <<<"$spec")"; exit 1; }
elif [ -n "$lane" ]; then
  pkg=${lane//-/_}
  own=""   # a pure module's own tests, unfiltered: `--tests` binds only to the task before it (#1468)
  case $lane in law|kernel|charges) own=":$lane:test" ;; money) own=":charges:test" ;; esac
  if [ -d "app/src/test/kotlin/zues/app/$pkg" ]; then export GATES_TESTS="./gradlew -q $own :app:test --tests zues.app.$pkg.* --tests zues.app.OpenApiContractTest $guards"   # the openapi gate reads its spec
  elif [ -n "$own" ]; then export GATES_TESTS="./gradlew -q $own :app:test --tests zues.app.OpenApiContractTest $guards"
  else echo "check.sh: no tests for lane '$lane'"; exit 2; fi
fi
if [ "$lane" != web ] && ! docker info >/dev/null 2>&1; then
  [ "${DOMUVAI_NO_DOCKER:-}" = 1 ] || { echo "check.sh: Docker is down, so every *IT would skip and fail only in CI. Start it, or set DOMUVAI_NO_DOCKER=1 to go on without them"; exit 1; }
  echo "! Docker is down — every *IT will SKIP"
fi
GATES_QUIET=1 exec tools/gates.sh
