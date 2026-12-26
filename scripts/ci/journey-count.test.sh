#!/usr/bin/env bash
# Self-test for scripts/ci/journey-count.py, the count the web journeys job (.github/workflows/web-journeys.yml)
# judges its run by, and for scripts/ci/journey-unzip.py, which unpacks the test job's report for it. The job's
# count step runs this first, from the same checkout, before it fetches the report and runs the count.
#
# The count only ever adds a failure, so what matters is that each way a run can do less than it should is caught:
# a journey that skipped itself or holds no test, fewer journeys, journey tests or suite tests than the floor, a skip
# that is not on the list or is seen more often than it is listed, a todo, a status the count does not know, a test
# record of any status that carries a failure message, a test with a retry or repeats setting or that was retried
# or repeated, a journey test with the fails option set, a run that did not end passed or had an unhandled error, a
# retry report from another reporter or an older format of it, or that does not name the same tests as the report,
# a file listed twice, and a report, a retry report, a floor or a skip list that is empty, malformed or cannot be
# read. Each case below runs the count on a small made-up vitest JSON report and retry report and checks its exit
# code, its last line (JOURNEYS_EXIT=0 or 1) and, for a failure, the reason it gives. The reports are in
# fixtures/journey-count/ or are made here from its clean.json or retry-clean.json, one record changed. A case about
# something other than the retry report gets a retry report that names the same tests as its vitest report, made
# here by fixtures/journey-count/retry-for.py, so that it shows only the fault it is about. The web directories the
# count reads its journeys from are made here too, empty files under a temporary src/journeys/.
#
# Three cases check a JOURNEY_NOTE or a count line with exit 0, and only their output text can show it: a listed
# test that did not skip, or skipped fewer times than it is listed, is more of the suite running, so the count never
# fails on it; and a test outside src/journeys/ with the fails option set is counted, not failed. The exit-code side
# of the first two is the case where the same names skip more times than listed, and of the third the case where a
# journey test has the option; both exit 1.
#
# The unpacking cases make small zips here with zip(1) and check that only the three report files are taken, and
# that the size cap counts all the members together.
#
# Usage: scripts/ci/journey-count.test.sh
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
COUNT="$HERE/journey-count.py"
UNZIP="$HERE/journey-unzip.py"
FIX="$HERE/fixtures/journey-count"

tmp=$(mktemp -d) && [ -d "$tmp" ] || { echo "journey-count.test.sh: mktemp failed" >&2; exit 1; }
trap 'rm -rf "$tmp"' EXIT
for w in webA webB webC; do mkdir -p "$tmp/$w/src/journeys"; done
mkdir -p "$tmp/webNone/src" "$tmp/r"
touch "$tmp/webA/src/journeys/j1-alpha.journey.test.ts" "$tmp/webA/src/journeys/j2-beta.journey.test.ts" \
      "$tmp/webA/src/journeys/harness.ts" \
      "$tmp/webB/src/journeys/j1-alpha.journey.test.ts" \
      "$tmp/webC/src/journeys/j1-alpha.journey.test.ts" "$tmp/webC/src/journeys/j2-beta.journey.test.ts" \
      "$tmp/webC/src/journeys/j3-gamma.journey.test.ts"
# vitest writes absolute paths: the same report as clean.json, with the paths under webA.
json=$(<"$FIX/abs-template.json")
printf '%s\n' "${json//@WEB@/$tmp/webA}" > "$tmp/abs.json"

fails=0 ran=0
clean=$(<"$FIX/clean.json")
rclean=$(<"$FIX/retry-clean.json")
change() {  # change <file name under $tmp> <source text> <text of the source> <the text to put in its place>
  local src="$2" find="$3" put="$4"
  if [[ "$src" != *"$find"* ]]; then
    echo "  FAIL the fixture no longer holds: $find" >&2
    fails=$((fails + 1))
  fi
  printf '%s\n' "${src//"$find"/"$put"}" > "$tmp/$1"
}
variant() { change "$1" "$clean" "$2" "$3"; }    # a variant of clean.json
rvariant() { change "$1" "$rclean" "$2" "$3"; }  # a variant of retry-clean.json
UTIL_ADDS='"status": "passed", "title": "util adds", "duration": 1, "failureMessages": []'
variant unknown-status.json "$UTIL_ADDS" '"status": "flaky", "title": "util adds", "duration": 1, "failureMessages": []'
variant retried.json "$UTIL_ADDS" \
  '"status": "passed", "title": "util adds", "duration": 1, "failureMessages": ["Error: the first try fails"]'
variant skipped-failure.json "$UTIL_ADDS" \
  '"status": "skipped", "title": "util adds", "duration": 1, "failureMessages": ["Error: the first try fails"]'
variant todo-failure.json "$UTIL_ADDS" \
  '"status": "todo", "title": "util adds", "duration": 1, "failureMessages": ["Error: the first try fails"]'
variant messages-not-list.json "$UTIL_ADDS" '"status": "passed", "title": "util adds", "duration": 1, "failureMessages": "Error"'
variant no-fullname.json '"fullName": "util adds", ' ''
variant journey-twice.json '"name": "src/util.test.ts"' '"name": "src/journeys/j1-alpha.journey.test.ts"'
variant file-twice.json '"name": "src/journeys/j2-beta.journey.test.ts"' '"name": "src/util.test.ts"'
R1='"name": "journey 1 signs up", "state": "passed", "retry": 0, "repeats": 0, "retryCount": 0, "repeatCount": 0'
rvariant retry-setting.json "$R1" \
  '"name": "journey 1 signs up", "state": "passed", "retry": 2, "repeats": 0, "retryCount": 0, "repeatCount": 0'
rvariant repeats-setting.json "$R1" \
  '"name": "journey 1 signs up", "state": "passed", "retry": 0, "repeats": 1, "retryCount": 0, "repeatCount": 0'
rvariant retry-count.json "$R1" \
  '"name": "journey 1 signs up", "state": "passed", "retry": 0, "repeats": 0, "retryCount": 1, "repeatCount": 0'
rvariant repeat-count.json "$R1" \
  '"name": "journey 1 signs up", "state": "passed", "retry": 0, "repeats": 0, "retryCount": 0, "repeatCount": 1'
rvariant retry-object.json "$R1" \
  '"name": "journey 1 signs up", "state": "passed", "retry": {"count": 1}, "repeats": 0, "retryCount": 0, "repeatCount": 0'
rvariant retry-bool.json "$R1" \
  '"name": "journey 1 signs up", "state": "passed", "retry": true, "repeats": 0, "retryCount": 0, "repeatCount": 0'
rvariant retry-no-count.json "$R1" '"name": "journey 1 signs up", "state": "passed", "retry": 0, "repeats": 0'
# The fails option: on a journey test, on a test outside src/journeys/, not true or false, and missing.
R1F="$R1"', "fails": false'
rvariant fails-journey.json "$R1F" "$R1"', "fails": true'
rvariant fails-number.json "$R1F" "$R1"', "fails": 1'
# The same journey test with the fails option set, its path absolute as the reporter writes it.
rvariant fails-journey-abs.json '"file": "src/journeys/j1-alpha.journey.test.ts", '"$R1F" \
  "\"file\": \"$tmp/webA/src/journeys/j1-alpha.journey.test.ts\", $R1"', "fails": true'
rvariant fails-missing.json "$R1F" "$R1"
U1F='"name": "util adds", "state": "passed", "retry": 0, "repeats": 0, "retryCount": 0, "repeatCount": 0, "fails": false'
rvariant fails-util.json "$U1F" \
  '"name": "util adds", "state": "passed", "retry": 0, "repeats": 0, "retryCount": 0, "repeatCount": 0, "fails": true'
MARK='"reporter": "scripts/ci/vitest-retry-report.mjs, format 3",'
rvariant other-reporter.json "$MARK" '"reporter": "another reporter",'
rvariant no-reporter.json "$MARK" ''
# A retry report in format 2, as the reporter wrote it before the fails option: no fails field, the old marker.
NO_FAILS=', "fails": false'
r2="${rclean//"$NO_FAILS"/}"
if [[ "$r2" == *fails* ]]; then
  echo "  FAIL the format 2 retry report still holds a fails field" >&2
  fails=$((fails + 1))
fi
change format-2.json "$r2" "$MARK" '"reporter": "scripts/ci/vitest-retry-report.mjs, format 2",'
rvariant run-failed.json '"reason": "passed",' '"reason": "failed",'
rvariant run-interrupted.json '"reason": "passed",' '"reason": "interrupted",'
rvariant no-reason.json '"reason": "passed",' ''
rvariant unhandled.json '"unhandledErrors": 0,' '"unhandledErrors": 1,'
rvariant unhandled-text.json '"unhandledErrors": 0,' '"unhandledErrors": "0",'
# The same number of tests, one name not in the report; and one test named twice, another never.
rvariant other-name.json '"name": "journey 1 signs up"' '"name": "journey 1 signs out"'
rvariant twice-missing.json '"name": "journey 1 signs in"' '"name": "journey 1 signs up"'
: > "$tmp/zero.json"
printf '{"testResults": []}\n' > "$tmp/no-files.json"
printf '{"testResults": [1]}\n' > "$tmp/record-not-object.json"
printf '{"tests": "none"}\n' > "$tmp/retry-not-report.json"
printf '{"reporter": "scripts/ci/vitest-retry-report.mjs, format 3", "reason": "passed", "unhandledErrors": 0, "tests": []}\n' \
  > "$tmp/retry-empty.json"
printf 'src/util.test.ts :: util adds\n' > "$tmp/skips-util.txt"
# A retry report that agrees with each vitest report other than clean.json, for the cases about something else.
for f in "$FIX"/listed-skip.json "$FIX"/skip-twice.json "$FIX"/journey-skipped.json "$FIX"/journey-no-tests.json \
         "$FIX"/below-files.json "$FIX"/below-tests.json "$FIX"/unlisted-skip.json "$FIX"/todo.json \
         "$FIX"/pending.json "$FIX"/failed.json "$FIX"/file-error.json "$FIX"/outside.json \
         "$tmp"/journey-twice.json "$tmp"/file-twice.json; do
  if ! python3 -I "$FIX/retry-for.py" "$f" > "$tmp/r/${f##*/}"; then
    echo "  FAIL fixtures/journey-count/retry-for.py did not read $f" >&2
    fails=$((fails + 1))
  fi
done

expect() {  # expect <want-exit> <label> <text the output must hold, or ""> <count arguments...>
  local want="$1" label="$2" needle="$3"; shift 3
  local out rc last
  out=$(python3 -I "$COUNT" "$@" 2>&1); rc=$?
  last=$(printf '%s\n' "$out" | tail -n 1)
  ran=$((ran + 1))
  if [ "$rc" = "$want" ] && [ "$last" = "JOURNEYS_EXIT=$want" ] \
     && { [ -z "$needle" ] || printf '%s\n' "$out" | grep -qF -- "$needle"; }; then
    echo "  ok   $label (exit $rc)"
  else
    echo "  FAIL $label: wanted exit $want, last line JOURNEYS_EXIT=$want${needle:+ and \"$needle\"}; got exit $rc" >&2
    printf '%s\n' "$out" >&2
    fails=$((fails + 1))
  fi
}

F="$FIX/floor.txt" NONE="$FIX/skips-empty.txt" SKIPS="$FIX/skips.txt" A="$tmp/webA" RC="$FIX/retry-clean.json" RF="$tmp/r"
echo "==> journey-count self-test"
expect 0 "a clean pass, empty skip list" "JOURNEYS files 2" "$FIX/clean.json" "$RC" "$F" "$NONE" "$A"
expect 0 "a listed skip, its name outside ASCII" "2 excused by the skip list" \
  "$FIX/listed-skip.json" "$RF/listed-skip.json" "$F" "$SKIPS" "$A"
expect 0 "absolute paths, as vitest writes them, against relative ones" "" "$tmp/abs.json" "$RC" "$F" "$NONE" "$A"
expect 0 "the whole-run floor met" "SUITE files 3" "$FIX/clean.json" "$RC" "$FIX/floor-suite-ok.txt" "$NONE" "$A"
expect 0 "a listed test that did not skip is a note" "JOURNEY_NOTE" "$FIX/clean.json" "$RC" "$F" "$SKIPS" "$A"
expect 0 "a name listed twice, skipped twice" "3 excused by the skip list" \
  "$FIX/skip-twice.json" "$RF/skip-twice.json" "$F" "$FIX/skips-twice.txt" "$A"
expect 0 "a name listed twice, skipped once, is a note" "on the skip list 2 time(s), skipped 1 time(s)" \
  "$FIX/listed-skip.json" "$RF/listed-skip.json" "$F" "$FIX/skips-twice.txt" "$A"
expect 1 "a listed name skipped more times than it is listed" \
  "skipped more times than the skip list lists it (1): src/e2e/live.e2e.test.ts :: live server e2e phase A: enroll" \
  "$FIX/skip-twice.json" "$RF/skip-twice.json" "$F" "$SKIPS" "$A"
expect 1 "a journey file whose tests all skipped, though listed" "j2-beta.journey.test.ts ran no test" \
  "$FIX/journey-skipped.json" "$RF/journey-skipped.json" "$FIX/floor-low.txt" "$FIX/skips-journey.txt" "$A"
expect 1 "a journey record with no tests" "j2-beta.journey.test.ts ran no test" \
  "$FIX/journey-no-tests.json" "$RF/journey-no-tests.json" "$FIX/floor-low.txt" "$NONE" "$A"
expect 1 "below the file floor" "below the floor of 2 journey files" \
  "$FIX/below-files.json" "$RF/below-files.json" "$F" "$NONE" "$tmp/webB"
expect 1 "below the test floor" "below the floor of 4 journey tests" \
  "$FIX/below-tests.json" "$RF/below-tests.json" "$F" "$NONE" "$A"
expect 1 "below the whole-run floor" "below the floor of 8" "$FIX/clean.json" "$RC" "$FIX/floor-suite-high.txt" "$NONE" "$A"
expect 1 "a skip elsewhere, not on the list" "skipped, not on the skip list: src/b.test.ts :: b waits for a flag" \
  "$FIX/unlisted-skip.json" "$RF/unlisted-skip.json" "$F" "$SKIPS" "$A"
expect 1 "a listed skip with an empty list" "skipped, not on the skip list: src/e2e/live.e2e.test.ts" \
  "$FIX/listed-skip.json" "$RF/listed-skip.json" "$F" "$NONE" "$A"
expect 1 "a todo" "todo, not on the skip list" "$FIX/todo.json" "$RF/todo.json" "$F" "$NONE" "$A"
expect 1 "a pending test" "pending, not on the skip list" "$FIX/pending.json" "$RF/pending.json" "$F" "$NONE" "$A"
expect 1 "a status the count does not know" "flaky, not on the skip list: src/util.test.ts :: util adds" \
  "$tmp/unknown-status.json" "$RC" "$F" "$NONE" "$A"
expect 1 "a status the count does not know, though listed" "flaky, not on the skip list: src/util.test.ts :: util adds" \
  "$tmp/unknown-status.json" "$RC" "$F" "$tmp/skips-util.txt" "$A"
expect 1 "a test that passed after a failed try" \
  "passed after a failed try (a retry), 1 failure message(s): src/util.test.ts :: util adds" \
  "$tmp/retried.json" "$RC" "$F" "$NONE" "$A"
expect 1 "a listed skipped test with a failure message" \
  "skipped with 1 failure message(s), a failed try that no skip list excuses: src/util.test.ts :: util adds" \
  "$tmp/skipped-failure.json" "$RC" "$F" "$tmp/skips-util.txt" "$A"
expect 1 "a listed todo test with a failure message" \
  "todo with 1 failure message(s), a failed try that no skip list excuses: src/util.test.ts :: util adds" \
  "$tmp/todo-failure.json" "$RC" "$F" "$tmp/skips-util.txt" "$A"
expect 1 "a failed journey test" "failed: src/journeys/j1-alpha.journey.test.ts" \
  "$FIX/failed.json" "$RF/failed.json" "$F" "$NONE" "$A"
expect 1 "a test file that failed outside its tests" "src/c.test.ts failed outside its tests" \
  "$FIX/file-error.json" "$RF/file-error.json" "$F" "$NONE" "$A"
expect 1 "a journey on disk, not in the report" "j3-gamma.journey.test.ts is on disk but not in the report" \
  "$FIX/clean.json" "$RC" "$F" "$NONE" "$tmp/webC"
expect 1 "a journey file listed twice" "src/journeys/j1-alpha.journey.test.ts appears twice in the report" \
  "$tmp/journey-twice.json" "$RF/journey-twice.json" "$F" "$NONE" "$A"
expect 1 "a test file listed twice" "src/util.test.ts appears twice in the report" \
  "$tmp/file-twice.json" "$RF/file-twice.json" "$F" "$NONE" "$A"
expect 1 "a test file outside the web directory" "is not under the web directory" \
  "$FIX/outside.json" "$RF/outside.json" "$F" "$NONE" "$A"
expect 1 "missing JSON" "unreadable" "$FIX/no-such-report.json" "$RC" "$F" "$NONE" "$A"
expect 1 "a zero-byte report" "unreadable" "$tmp/zero.json" "$RC" "$F" "$NONE" "$A"
expect 1 "JSON that does not parse" "unreadable" "$FIX/bad.json" "$RC" "$F" "$NONE" "$A"
expect 1 "JSON that is not a vitest report" "not a vitest json report" "$FIX/not-report.json" "$RC" "$F" "$NONE" "$A"
expect 1 "a report with an empty testResults" "the report holds no test file" "$tmp/no-files.json" "$RC" "$F" "$NONE" "$A"
expect 1 "a testResults record that is not an object" "a testResults record without a name" \
  "$tmp/record-not-object.json" "$RC" "$F" "$NONE" "$A"
expect 1 "a test record without a fullName" "a test record without a fullName or status" \
  "$tmp/no-fullname.json" "$RC" "$F" "$NONE" "$A"
expect 1 "failure messages that are not a list" "failureMessages that are not a list, in src/util.test.ts" \
  "$tmp/messages-not-list.json" "$RC" "$F" "$NONE" "$A"
expect 1 "a missing retry report" "retry report $FIX/no-such-retry.json unreadable" \
  "$FIX/clean.json" "$FIX/no-such-retry.json" "$F" "$NONE" "$A"
expect 1 "a zero-byte retry report" "unreadable" "$FIX/clean.json" "$tmp/zero.json" "$F" "$NONE" "$A"
expect 1 "a retry report that does not parse" "unreadable" "$FIX/clean.json" "$FIX/bad.json" "$F" "$NONE" "$A"
expect 1 "a vitest report given as the retry report" "no tests list: not a retry report" \
  "$FIX/clean.json" "$FIX/clean.json" "$F" "$NONE" "$A"
expect 1 "a retry report whose tests are not a list" "no tests list: not a retry report" \
  "$FIX/clean.json" "$tmp/retry-not-report.json" "$F" "$NONE" "$A"
expect 1 "a retry report that names no tests" \
  "do not name the same tests: 7 only in the report, 0 only in the retry report (the report 7 tests, the retry report 0)" \
  "$FIX/clean.json" "$tmp/retry-empty.json" "$F" "$NONE" "$A"
expect 1 "the same number of tests, one of them another name" \
  "do not name the same tests: 1 only in the report, 1 only in the retry report (the report 7 tests, the retry report 7)" \
  "$FIX/clean.json" "$tmp/other-name.json" "$F" "$NONE" "$A"
expect 1 "one test named twice and another missing: the one twice" \
  "1 time(s) more in the retry report than in the report: src/journeys/j1-alpha.journey.test.ts :: journey 1 signs up" \
  "$FIX/clean.json" "$tmp/twice-missing.json" "$F" "$NONE" "$A"
expect 1 "one test named twice and another missing: the one missing" \
  "1 time(s) more in the report than in the retry report: src/journeys/j1-alpha.journey.test.ts :: journey 1 signs in" \
  "$FIX/clean.json" "$tmp/twice-missing.json" "$F" "$NONE" "$A"
expect 1 "a retry report from another reporter" \
  "its reporter field is 'another reporter', not \"scripts/ci/vitest-retry-report.mjs, format 3\"" \
  "$FIX/clean.json" "$tmp/other-reporter.json" "$F" "$NONE" "$A"
expect 1 "a retry report without the reporter field" "its reporter field is None" \
  "$FIX/clean.json" "$tmp/no-reporter.json" "$F" "$NONE" "$A"
expect 1 "a retry report in format 2, without the fails option" \
  "its reporter field is 'scripts/ci/vitest-retry-report.mjs, format 2', not \"scripts/ci/vitest-retry-report.mjs, format 3\"" \
  "$FIX/clean.json" "$tmp/format-2.json" "$F" "$NONE" "$A"
expect 1 "a run that ended failed" 'the run ended "failed", not "passed"' \
  "$FIX/clean.json" "$tmp/run-failed.json" "$F" "$NONE" "$A"
expect 1 "a run that was interrupted" 'the run ended "interrupted", not "passed"' \
  "$FIX/clean.json" "$tmp/run-interrupted.json" "$F" "$NONE" "$A"
expect 1 "a retry report without the run's reason" "its reason is not text: not a retry report" \
  "$FIX/clean.json" "$tmp/no-reason.json" "$F" "$NONE" "$A"
expect 1 "a run with an unhandled error" "1 unhandled error(s) in the run" \
  "$FIX/clean.json" "$tmp/unhandled.json" "$F" "$NONE" "$A"
expect 1 "an unhandled error count that is not a number" "its unhandledErrors is not a whole number of 0 or more" \
  "$FIX/clean.json" "$tmp/unhandled-text.json" "$F" "$NONE" "$A"
expect 1 "a retry setting above 0" "a retry setting of 2: src/journeys/j1-alpha.journey.test.ts :: journey 1 signs up" \
  "$FIX/clean.json" "$tmp/retry-setting.json" "$F" "$NONE" "$A"
expect 1 "a repeats setting above 0" "a repeats setting of 1: src/journeys/j1-alpha.journey.test.ts :: journey 1 signs up" \
  "$FIX/clean.json" "$tmp/repeats-setting.json" "$F" "$NONE" "$A"
expect 1 "a test that was retried" "retried 1 time(s): src/journeys/j1-alpha.journey.test.ts :: journey 1 signs up" \
  "$FIX/clean.json" "$tmp/retry-count.json" "$F" "$NONE" "$A"
expect 1 "a test that was repeated" "repeated 1 time(s): src/journeys/j1-alpha.journey.test.ts :: journey 1 signs up" \
  "$FIX/clean.json" "$tmp/repeat-count.json" "$F" "$NONE" "$A"
expect 1 "a retry setting that is not a number" "retry of src/journeys/j1-alpha.journey.test.ts :: journey 1 signs up is not a whole number" \
  "$FIX/clean.json" "$tmp/retry-object.json" "$F" "$NONE" "$A"
expect 1 "a retry setting that is true" "retry of src/journeys/j1-alpha.journey.test.ts :: journey 1 signs up is not a whole number" \
  "$FIX/clean.json" "$tmp/retry-bool.json" "$F" "$NONE" "$A"
expect 1 "a retry report entry without its counts" "retryCount of src/journeys/j1-alpha.journey.test.ts :: journey 1 signs up is not a whole number" \
  "$FIX/clean.json" "$tmp/retry-no-count.json" "$F" "$NONE" "$A"
expect 1 "a journey test with the fails option set" \
  "the fails option is set, so a failure records as passed: src/journeys/j1-alpha.journey.test.ts :: journey 1 signs up" \
  "$FIX/clean.json" "$tmp/fails-journey.json" "$F" "$NONE" "$A"
expect 1 "a journey test with the fails option set, its path absolute" \
  "the fails option is set, so a failure records as passed: src/journeys/j1-alpha.journey.test.ts :: journey 1 signs up" \
  "$FIX/clean.json" "$tmp/fails-journey-abs.json" "$F" "$NONE" "$A"
expect 0 "a test outside src/journeys/ with the fails option set is counted, not failed" "tests with the fails option 1" \
  "$FIX/clean.json" "$tmp/fails-util.json" "$F" "$NONE" "$A"
expect 1 "a fails option that is not true or false" \
  "fails of src/journeys/j1-alpha.journey.test.ts :: journey 1 signs up is not true or false" \
  "$FIX/clean.json" "$tmp/fails-number.json" "$F" "$NONE" "$A"
expect 1 "a retry report entry without its fails option" \
  "fails of src/journeys/j1-alpha.journey.test.ts :: journey 1 signs up is not true or false" \
  "$FIX/clean.json" "$tmp/fails-missing.json" "$F" "$NONE" "$A"
expect 1 "a bad floor" "floor file" "$FIX/clean.json" "$RC" "$FIX/floor-bad.txt" "$NONE" "$A"
expect 1 "a floor of zero" "floor file" "$FIX/clean.json" "$RC" "$FIX/floor-zero.txt" "$NONE" "$A"
expect 1 "a missing floor" "floor file" "$FIX/clean.json" "$RC" "$FIX/no-such-floor.txt" "$NONE" "$A"
expect 1 "a bad skip list" "skip list" "$FIX/clean.json" "$RC" "$F" "$FIX/skips-bad.txt" "$A"
expect 1 "a missing skip list" "skip list" "$FIX/clean.json" "$RC" "$F" "$FIX/no-such-skips.txt" "$A"
expect 1 "a web directory without src/journeys" "src/journeys" "$FIX/clean.json" "$RC" "$F" "$NONE" "$tmp/webNone"
expect 1 "no arguments" "usage:"
expect 1 "the old four arguments, without a retry report" "usage:" "$FIX/clean.json" "$F" "$NONE" "$A"

unpack() {  # unpack <want-exit> <label> <text the output must hold> <zip> <files the directory must then hold...>
  local want="$1" label="$2" needle="$3" zip="$4"; shift 4
  local out rc last dir="$tmp/unzip-$ran" f missing=""
  out=$(python3 -I "$UNZIP" "$zip" "$dir" 2>&1); rc=$?
  last=$(printf '%s\n' "$out" | tail -n 1)
  ran=$((ran + 1))
  for f in "$@"; do [ -f "$dir/$f" ] || missing="$missing $f"; done
  if [ "$want" = 1 ] && [ -d "$dir" ] && [ -n "$(ls -A "$dir")" ]; then missing="$missing (the directory is not empty)"; fi
  if [ "$rc" = "$want" ] && [ "$last" = "UNZIP_EXIT=$want" ] && [ -z "$missing" ] \
     && printf '%s\n' "$out" | grep -qF -- "$needle"; then
    echo "  ok   $label (exit $rc)"
  else
    echo "  FAIL $label: wanted exit $want, last line UNZIP_EXIT=$want and \"$needle\"; got exit $rc;${missing:+ missing$missing}" >&2
    printf '%s\n' "$out" >&2
    fails=$((fails + 1))
  fi
}

echo "==> journey-unzip self-test"
mkdir -p "$tmp/z/web-journeys" "$tmp/z/big"
printf '0\n' > "$tmp/z/web-journeys/vitest-exit.txt"
cp "$FIX/clean.json" "$tmp/z/web-journeys/web-vitest.json"
cp "$RC" "$tmp/z/web-journeys/vitest-retry.json"
printf 'x\n' > "$tmp/z/web-journeys/other.txt"
( cd "$tmp/z/web-journeys" && zip -q "$tmp/good.zip" web-vitest.json vitest-retry.json vitest-exit.txt \
  && zip -q "$tmp/other.zip" web-vitest.json other.txt )
( cd "$tmp/z" && zip -q "$tmp/nested.zip" web-journeys/web-vitest.json )
# Two members of 20 MiB each: each is under the 32 MiB cap, the two together are over it.
head -c 20971520 /dev/zero > "$tmp/z/big/web-vitest.json"
head -c 20971520 /dev/zero > "$tmp/z/big/vitest-retry.json"
( cd "$tmp/z/big" && zip -q "$tmp/big.zip" web-vitest.json vitest-retry.json )
rm -rf "$tmp/z/big"
unpack 0 "the three report files" "UNZIPPED vitest-exit.txt, vitest-retry.json, web-vitest.json" "$tmp/good.zip" \
  web-vitest.json vitest-retry.json vitest-exit.txt
unpack 1 "a member that is not a report file" "a member it should not: 'other.txt'" "$tmp/other.zip"
unpack 1 "a report file under a directory" "a member it should not: 'web-journeys/web-vitest.json'" "$tmp/nested.zip"
unpack 1 "two members, each under the size cap, over it together" \
  "the report files unpack to more than 33554432 bytes in all (at vitest-retry.json)" "$tmp/big.zip"
unpack 1 "a file that is not a zip" "does not unpack" "$FIX/clean.json"
unpack 1 "a missing zip" "does not unpack" "$tmp/no-such.zip"
unpack 1 "an empty zip path" "does not unpack" ""

echo "==> $ran cases, $fails failed"
if [ "$ran" -lt 80 ] || [ "$fails" -ne 0 ]; then
  exit 1
fi
