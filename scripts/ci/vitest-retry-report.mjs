// A vitest reporter for the web journeys job (.github/workflows/web-journeys.yml), kept in scripts/ci with the count
// that reads its output. It writes one JSON file, at the path in the JOURNEYS_RETRY_REPORT environment variable,
// that holds a fixed "reporter" field, how vitest says the run ended ("reason": passed, failed or interrupted), how
// many unhandled errors the run had (errors raised outside any test), and every test of the run with its file, its
// name as vitest's json reporter spells it, its retry setting, its repeats setting, how many times vitest retried
// and repeated it, and its fails option. scripts/ci/journey-count.py fails the job when the reporter field is not
// this one, when the run did not end passed or had an unhandled error, when this list and the json report do not
// name the same tests, on any test with a retry or repeats setting above 0, or that vitest retried or repeated, and
// on any test under src/journeys/ with the fails option set.
//
// The reporter field only shows that this file, or a copy of it, wrote the report: it catches a run where another
// reporter, or none, wrote the file, not a forged copy written by test code.
//
// Why vitest's json report is not enough on its own: it has no retry count, and it shows a failed try only through
// the errors that try recorded, one failure message per error. A failed try that throws an empty array records no
// error (vitest's runner records one error per item of a thrown array, and one per member of an AggregateError, so
// an AggregateError with no members records none either), and so leaves no failure message. A failed try followed
// by a skip on a retry leaves a plain skip: vitest replaces the test's result with the skip and drops the errors and
// the retry count of the earlier tries. The retry setting stays on the test, so this report shows it, and the count
// fails it whether or not a retry happened. And a test with the fails option set shows as passed when it fails;
// only its options show that it has the option.
//
// It reads each test through vitest's reporter API only: its module's path, its name and its parents' names, its
// state, its options (TestCase.options) and its counts (TestCase.diagnostic()). It never reads a test's body, its
// errors, its output or any page text.
//
// Without JOURNEYS_RETRY_REPORT it refuses to start, so vitest fails instead of running without this report.
import { writeFileSync } from 'node:fs';

// The fixed field the count checks. Change it only together with REPORTER in scripts/ci/journey-count.py.
const REPORTER = 'scripts/ci/vitest-retry-report.mjs, format 3';

// vitest takes a retry as a number or as { count, delay, condition }, and runs count more tries. Anything else is
// written as it is, and the count fails on a value that is not a whole number.
function tries(value) {
  if (value === undefined || value === null) return 0;
  if (typeof value === 'number') return value;
  if (typeof value === 'object') return value.count ?? 0;
  return String(value);
}

// vitest's fails option turns a test's result around: it passes when its body fails. For a test,
// TestCase.options.fails is the runner's task.fails as it is, and the runner applies it as "if (test.fails)", so
// any truthy value sets it. It is written as true or false the same way.
function failsSet(value) {
  return value ? true : false;
}

// A test's name as vitest's json reporter writes it ("fullName"): the names of the describe blocks around it,
// outermost first, then its own name, joined by single spaces; an empty name of its own adds nothing. That is the
// json reporter's join, [...ancestorTitles, t.name].join(" "), over the chain of t.suite. A test's parent here is
// built from that same t.suite (the parent suite, or the module when there is none), so the chain is the same.
// TestCase.fullName joins with " > " instead, so it is not used.
function jsonName(test) {
  const titles = [];
  for (let parent = test.parent; parent && parent.type === 'suite'; parent = parent.parent) {
    titles.unshift(parent.name);
  }
  return test.name ? [...titles, test.name].join(' ') : titles.join(' ');
}

export default class RetryReport {
  constructor() {
    this.path = process.env.JOURNEYS_RETRY_REPORT;
    if (!this.path) {
      throw new Error('JOURNEYS_RETRY_REPORT is not set: the retry report has no file to write');
    }
  }

  onTestRunEnd(testModules, unhandledErrors, reason) {
    const tests = [];
    for (const testModule of testModules) {
      for (const test of testModule.children.allTests()) {
        const counts = test.diagnostic();
        tests.push({
          file: testModule.moduleId,
          name: jsonName(test),
          state: test.result().state,
          retry: tries(test.options.retry),
          repeats: tries(test.options.repeats),
          retryCount: counts ? counts.retryCount : 0,
          repeatCount: counts ? counts.repeatCount : 0,
          fails: failsSet(test.options.fails),
        });
      }
    }
    const report = {
      reporter: REPORTER,
      reason,
      // Written as it is when it is not a list, and the count fails on a value that is not a whole number.
      unhandledErrors: Array.isArray(unhandledErrors) ? unhandledErrors.length : String(unhandledErrors),
      tests,
    };
    writeFileSync(this.path, JSON.stringify(report, null, 1) + '\n');
  }
}
