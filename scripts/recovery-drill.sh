#!/usr/bin/env bash
# Automated account-recovery drill (spec 04 §7 assisted recovery, with kit recovery):
# builds the server, andvari-cli and recovery-cli from this tree, then runs two web journeys
# against scratch servers the journey harness starts on free ports with `andvari setup --test`
# (mail sink and test clock). Journey 7 drives a browser-made account through the full assisted
# recovery with the REAL `recovery-cli assist`, and checks that an item saved before the request
# opens unchanged under the new password; journey 2 recovers with the typed kit on a fresh
# browser. Nothing here touches prod.
set -euo pipefail

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LOCK="${ANDVARI_GRADLE_LOCK:-/tmp/andvari-gradle.lock}"
# A host that shares its Gradle slots names its wrapper here (or puts gradle-locked.sh on PATH);
# without one, the build runs ./gradlew under the lock above.
GRADLE_LOCKED="${ANDVARI_GRADLE_LOCKED:-$(command -v gradle-locked.sh || true)}"
JOURNEYS=(src/journeys/j7-assisted.journey.test.ts src/journeys/j2-settings.journey.test.ts)
# The number of cases in those two files together (journey 7: 1, journey 2: 8). A change to the
# cases of either file changes this number in the same commit.
EXPECTED_TESTS=9
WORK="$(mktemp -d /tmp/andvari-drill.XXXXXX)"

cleanup() { rm -rf "$WORK"; }
trap cleanup EXIT

echo "==> building the server, andvari-cli and recovery-cli dists the journeys start"
TASKS=(:server:installDist :tools:andvari-cli:installDist :tools:recovery-cli:installDist)
if [ -n "$GRADLE_LOCKED" ]; then
  (cd "$REPO_DIR" && "$GRADLE_LOCKED" --offline --no-daemon "${TASKS[@]}" -q)
else
  (cd "$REPO_DIR" && flock "$LOCK" ./gradlew --offline --no-daemon "${TASKS[@]}" -q)
fi

echo "==> running journey 7 (assisted recovery) and journey 2 (kit recovery)"
# The banner below is a claim that both journeys RAN every case and passed, so it is gated on
# vitest's own summary, not on its exit code: a journey skips itself when the dists are missing,
# and a file that is not found, a skipped case or a lost case exits 0 having proved nothing. The
# whole log is printed on failure, not the last 30 lines.
DRILL_LOG="$WORK/drill.log"
rc=0
(cd "$REPO_DIR/web" && npx --offline vitest run "${JOURNEYS[@]}") >"$DRILL_LOG" 2>&1 || rc=$?
refuse() {
  cat "$DRILL_LOG" >&2
  echo "==> RECOVERY DRILL FAILED: $*" >&2
  echo "    A drill that did not run every case of both journeys is not a drill that passed — refusing the banner." >&2
  exit 1
}
[ "$rc" -eq 0 ] || refuse "vitest exit $rc — full output above"
summary="$(sed 's/\x1b\[[0-9;]*m//g' "$DRILL_LOG" | grep -E '^[[:space:]]*(Test Files|Tests)[[:space:]]')" || true
# vitest prints its summary last, so the last such line is the one that counts (a test's own output
# that looks like a summary comes earlier).
files_line="$(grep -E '^[[:space:]]*Test Files' <<<"$summary" | tail -1)" || true
tests_line="$(grep -E '^[[:space:]]*Tests[[:space:]]' <<<"$summary" | tail -1)" || true
if grep -qiE 'skipped|todo|failed' <<<"$summary"; then
  refuse "vitest reported a skipped or failed journey or case: $files_line / $tests_line"
fi
nfiles=${#JOURNEYS[@]}
grep -qE "^[[:space:]]*Test Files[[:space:]]+$nfiles passed \($nfiles\)[[:space:]]*$" <<<"$files_line" \
  || refuse "expected exactly $nfiles journey files to run and pass, vitest reported: ${files_line:-no file summary}"
grep -qE "^[[:space:]]*Tests[[:space:]]+$EXPECTED_TESTS passed \($EXPECTED_TESTS\)[[:space:]]*$" <<<"$tests_line" \
  || refuse "expected exactly $EXPECTED_TESTS passing cases, vitest reported: ${tests_line:-no test summary}"
passed=$EXPECTED_TESTS
tail -30 "$DRILL_LOG"

echo "==> RECOVERY DRILL PASSED ($passed test(s)): assisted recovery → offline tool → new password → vault intact; kit recovery"
