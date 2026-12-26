#!/usr/bin/env python3
"""Judges a run of the web test suite from vitest's own JSON report and the retry report: every web journey ran,
the run did not run less than its floor, no test carries a failed try, no test may be retried or repeated, no
journey test turns a failure into a pass, the run ended passed with no unhandled error, and nothing was skipped
that is not skipped by design.

usage: journey-count.py <vitest json> <retry report> <floor file> <skip list> <web dir>

The report is what vitest's json reporter writes. "testResults" holds one record per test file: "name" is the file's
path (absolute as vitest writes it; a relative one is read from <web dir>), "status" is passed or failed, and
"assertionResults" holds one record per test, each with a "fullName" (its describe titles and its own title joined
by single spaces), a "status" (passed, failed, skipped, pending or todo) and "failureMessages", one per error its
tries recorded. A test record of any status that carries a failure message fails the count: a passed one passed
only on a later try, and a skipped, pending or todo one failed a try before it skipped. Nothing else is read from
it: not the run's printed output, and not any summary an earlier step wrote.

The retry report is what scripts/ci/vitest-retry-report.mjs writes in the same run. Its "reporter" field is the
fixed text REPORTER below: any other value, or none, means that another reporter, or none, wrote the file, or that
an older format of that reporter did. A copy of that reporter writes the same text, so the field does not tell a
forged copy. Its "reason" is how vitest says the run ended (passed, failed or interrupted), and "unhandledErrors" is
how many errors the run raised outside any test. Its "tests" list holds one entry per test with its "file", its
"name" spelled as the json report spells it, its "retry" and "repeats" settings and its "retryCount" and
"repeatCount", each a whole number of 0 or more, and its "fails" option, true or false: vitest records a test with
that option as passed when it fails. The count fails unless the run ended passed with no unhandled error, unless the
two reports name the same tests (each file and name as many times in one as in the other), on any test with a retry
or repeats setting above 0, or that was retried or repeated, and on any test under src/journeys/ whose fails option
is true.

Known limits of vitest's json report. A failed try followed by a skip on a retry is not in it: vitest replaces the
test's result with the skip and drops the errors and the retry count of the earlier tries, so the record is a plain
skip with no failure message (and a listed one is excused). And it writes one failure message per error a try
recorded: a failed try that throws an empty array records no error (the runner records one per item of a thrown
array, and one per member of an AggregateError, so an AggregateError with no members records none either), and so
leaves no failure message. Both are caught only through the retry report: such a test has a retry setting above 0,
and that fails the count whether or not a retry happened. Neither report can show a failed try that test code hides
by changing its own result or settings at run time.

<web dir> is the web/ directory of a checkout of the commit that ran. Paths are shown and matched relative to it,
and its src/journeys/*.journey.test.ts files are the journeys.

The floor file's first line is "<tests> <files>": the least number of journey tests that ran (passed or failed) and
of journey files, each at least 1. A later line "suite <tests> <files>" sets the same floor for the whole run: the
tests that ran (passed or failed) in every test file, and the number of test file records in the report. Lines
starting with # are notes.

The skip list holds the tests that skip by design, one per line as "<file path> :: <full test name>", the path
relative to <web dir>. A character outside ASCII is written <U+XXXX>. Blank lines and lines starting with # are
ignored, and the list may be empty. Each line excuses one skipped, pending or todo test with that path and name: a
pair seen more times than it is listed fails. It never excuses a journey that ran nothing, and never a test that
carries a failure message.

It fails (JOURNEYS_EXIT=1) when:
- the report, the floor file or the skip list is missing or cannot be read, or the report is not a vitest report
  (a record without its name, its tests, a test's full name or status, or with failure messages that are not a list);
- the retry report is missing or cannot be read, or is not a retry report from scripts/ci/vitest-retry-report.mjs
  (no tests list, a reporter field other than REPORTER, a reason that is not text, an unhandled error count, a
  count or a setting that is not a whole number of 0 or more, a fails option that is not true or false, or an entry
  without its file or name);
- the run did not end passed, or had an unhandled error;
- the retry report and the report do not name the same tests, as many times each;
- any test in the retry report has a retry or repeats setting above 0, or was retried or repeated;
- any test under src/journeys/ in the retry report has the fails option set (a journey that fails would record as
  passed);
- the report holds no test file, or holds the same test file twice;
- <web dir> has no src/journeys directory, or a test file in the report is not under <web dir>;
- a journey file on disk is not in the report, or has no test that ran: a journey skips itself when the server or
  the command-line tools it runs were not built;
- there are fewer journey files, or fewer journey tests that ran, than the floor (and the same for the whole run
  when the floor file has a suite line);
- any test anywhere in the run is skipped, pending or todo, or has a status this does not know, and is not on the
  skip list, or is seen more times than the skip list lists it;
- any test record, whatever its status, carries a failure message;
- any test failed, or a test file failed outside its tests (a file that did not load, a failed hook).
vitest can also exit non-zero for an error that no record here shows, so the job judges vitest's exit status as
well; this count does not replace it.
It prints a short count table, one JOURNEY_FAULT line per reason (a skipped test in the skip list's own spelling;
at most SHOWN tests on each side of a name mismatch), a JOURNEY_NOTE for each listed test that skipped fewer times
than it is listed, and last JOURNEYS_EXIT=0 or JOURNEYS_EXIT=1, and exits with that number. A note is not a fault: a
listed test that runs is more of the suite running, not less.
"""
import json
import os
import re
import sys
from collections import Counter

JOURNEY = re.compile(r'^src/journeys/[A-Za-z0-9_-]+\.journey\.test\.ts$')
JOURNEY_DIR = 'src/journeys/'
ESCAPE = re.compile(r'<U\+([0-9A-F]{4,6})>')
NOT_RUN = ('skipped', 'pending', 'todo')
STATUSES = ('passed', 'failed') + NOT_RUN
RETRY_KEYS = (('retry', 'a retry setting of %d'), ('repeats', 'a repeats setting of %d'),
              ('retryCount', 'retried %d time(s)'), ('repeatCount', 'repeated %d time(s)'))
# The fixed field scripts/ci/vitest-retry-report.mjs writes; change the two together.
REPORTER = 'scripts/ci/vitest-retry-report.mjs, format 3'
SHOWN = 20
USAGE = 'usage: journey-count.py <vitest json> <retry report> <floor file> <skip list> <web dir>'


def finish(faults):
    for f in faults:
        print('JOURNEY_FAULT ' + f)
    code = 1 if faults else 0
    print('JOURNEYS_EXIT=%d' % code)
    sys.exit(code)


def encode(text):
    """The skip list's spelling of a name: printable ASCII as it is, every other character as <U+XXXX>."""
    return ''.join(c if 32 <= ord(c) < 127 else '<U+%04X>' % ord(c) for c in text)


def decode(text):
    return ESCAPE.sub(lambda m: chr(int(m.group(1), 16)), text)


def whole(value):
    return type(value) is int and value >= 0


def pair(words, what):
    if len(words) != 2 or not all(w.isdigit() and w.isascii() for w in words):
        raise ValueError('%s is not "<tests> <files>"' % what)
    tests, files = int(words[0]), int(words[1])
    if tests < 1 or files < 1:
        raise ValueError('%s: a floor of 0 judges nothing' % what)
    return tests, files


def read_floor(path):
    with open(path, encoding='ascii') as f:
        lines = f.read().splitlines()
    if not lines:
        raise ValueError('empty')
    journeys = pair(lines[0].split(), 'the first line')
    suite = None
    for n, line in enumerate(lines[1:], 2):
        words = line.split()
        if not words or words[0].startswith('#'):
            continue
        if words[0] == 'suite' and suite is None:
            suite = pair(words[1:], 'line %d' % n)
            continue
        raise ValueError('line %d is not understood' % n)
    return journeys, suite


def read_skips(path):
    """Each (path, full name) and how many lines list it."""
    skips = {}
    with open(path, encoding='ascii') as f:
        for n, line in enumerate(f.read().splitlines(), 1):
            text = line.strip()
            if not text or text.startswith('#'):
                continue
            if ' :: ' not in text:
                raise ValueError('line %d is not "<file path> :: <full test name>"' % n)
            file_path, name = text.split(' :: ', 1)
            key = (file_path.strip(), decode(name.strip()))
            skips[key] = skips.get(key, 0) + 1
    return skips


def read_report(path):
    with open(path, encoding='utf-8') as f:
        data = json.load(f)
    results = data.get('testResults') if isinstance(data, dict) else None
    if not isinstance(results, list):
        raise ValueError('no testResults list: not a vitest json report')
    files = []
    for tr in results:
        if not (isinstance(tr, dict) and isinstance(tr.get('name'), str) and isinstance(tr.get('assertionResults'), list)):
            raise ValueError('a testResults record without a name or assertionResults: not a vitest json report')
        tests = []
        for a in tr['assertionResults']:
            if not (isinstance(a, dict) and isinstance(a.get('fullName'), str) and isinstance(a.get('status'), str)
                    and isinstance(a.get('failureMessages', []), list)):
                raise ValueError('a test record without a fullName or status, or with failureMessages that are not '
                                 'a list, in %s' % encode(tr['name']))
            tests.append((a['fullName'], a['status'], len(a.get('failureMessages', []))))
        message = tr.get('message') if isinstance(tr.get('message'), str) else ''
        files.append((tr['name'], tr.get('status'), message, tests))
    return files


def read_retry(path):
    """The run's end reason, its unhandled error count, and each test as
    (file, name, {setting or count: number}, fails option)."""
    with open(path, encoding='utf-8') as f:
        data = json.load(f)
    tests = data.get('tests') if isinstance(data, dict) else None
    if not isinstance(tests, list):
        raise ValueError('no tests list: not a retry report')
    if data.get('reporter') != REPORTER:
        raise ValueError('its reporter field is %s, not "%s": not written by scripts/ci/vitest-retry-report.mjs'
                         % (ascii(data.get('reporter')), REPORTER))
    if not isinstance(data.get('reason'), str):
        raise ValueError('its reason is not text: not a retry report')
    if not whole(data.get('unhandledErrors')):
        raise ValueError('its unhandledErrors is not a whole number of 0 or more: not a retry report')
    out = []
    for t in tests:
        if not (isinstance(t, dict) and isinstance(t.get('file'), str) and isinstance(t.get('name'), str)):
            raise ValueError('an entry without a file or a name: not a retry report')
        values = {}
        for key, _ in RETRY_KEYS:
            v = t.get(key)
            if not whole(v):
                raise ValueError('%s of %s :: %s is not a whole number of 0 or more'
                                 % (key, encode(t['file']), encode(t['name'])))
            values[key] = v
        if type(t.get('fails')) is not bool:
            raise ValueError('fails of %s :: %s is not true or false' % (encode(t['file']), encode(t['name'])))
        out.append((t['file'], t['name'], values, t['fails']))
    return data['reason'], data['unhandledErrors'], out


def relative(root, name):
    """A report path relative to the web directory, or None when it is not under it."""
    full = os.path.normpath(os.path.join(root, name))
    if full.startswith(root + os.sep):
        return os.path.relpath(full, root).replace(os.sep, '/')
    return None


def main(argv):
    if len(argv) != 6:
        finish([USAGE])
    report, retry_path, floor_path, skips_path, web_dir = argv[1:]
    try:
        (floor_tests, floor_files), suite_floor = read_floor(floor_path)
    except (OSError, ValueError) as e:
        finish(['floor file %s unreadable: %s' % (floor_path, e)])
    try:
        skips = read_skips(skips_path)
    except (OSError, ValueError) as e:
        finish(['skip list %s unreadable: %s' % (skips_path, e)])
    root = os.path.normpath(os.path.abspath(web_dir))
    journey_dir = os.path.join(root, 'src', 'journeys')
    try:
        on_disk = sorted('src/journeys/' + n for n in os.listdir(journey_dir) if JOURNEY.match('src/journeys/' + n))
    except OSError as e:
        finish(['the web directory has no readable src/journeys: %s' % e])
    try:
        files = read_report(report)
    except (OSError, ValueError, RecursionError) as e:
        finish(['vitest report %s unreadable: %s' % (report, e)])

    faults = []
    # The retry report is judged after the rest, but a missing or unreadable one never stops the other checks.
    try:
        retry = read_retry(retry_path)
    except (OSError, ValueError, RecursionError) as e:
        faults.append('retry report %s unreadable: %s' % (retry_path, e))
        retry = None
    if not files:
        faults.append('the report holds no test file')
    totals = {}
    listed_seen = {}
    journeys = {}
    seen_files = set()
    named = Counter()
    run_files = run_ran = 0
    for name, file_status, message, tests in files:
        rel = relative(root, name)
        if rel is None:
            faults.append('%s is not under the web directory %s' % (encode(name), encode(root)))
            rel = encode(name)
        if rel in seen_files:
            faults.append('%s appears twice in the report' % rel)
        seen_files.add(rel)
        counts = {}
        for test, status, failures in tests:
            named[(rel, test)] += 1
            counts[status] = counts.get(status, 0) + 1
            totals[status] = totals.get(status, 0) + 1
            if failures and status == 'passed':
                faults.append('passed after a failed try (a retry), %d failure message(s): %s :: %s'
                              % (failures, rel, encode(test)))
            elif failures and status != 'failed':
                faults.append('%s with %d failure message(s), a failed try that no skip list excuses: %s :: %s'
                              % (encode(status), failures, rel, encode(test)))
            if status == 'passed':
                continue
            if status == 'failed':
                faults.append('failed: %s :: %s' % (rel, encode(test)))
            elif status in NOT_RUN and (rel, test) in skips:
                seen = listed_seen[(rel, test)] = listed_seen.get((rel, test), 0) + 1
                if seen == skips[(rel, test)] + 1:
                    faults.append('%s more times than the skip list lists it (%d): %s :: %s'
                                  % (status, skips[(rel, test)], rel, encode(test)))
            else:
                faults.append('%s, not on the skip list: %s :: %s' % (encode(status), rel, encode(test)))
        ran = counts.get('passed', 0) + counts.get('failed', 0)
        run_files += 1
        run_ran += ran
        if file_status != 'passed' and not counts.get('failed'):
            first = message.strip().splitlines()[0][:200] if message.strip() else 'no message'
            faults.append('%s failed outside its tests (file status %s): %s' % (rel, encode(str(file_status)), encode(first)))
        if JOURNEY.match(rel):
            if rel in journeys:
                old_counts, old_ran = journeys[rel]
                for k, v in old_counts.items():
                    counts[k] = counts.get(k, 0) + v
                ran += old_ran
            journeys[rel] = (counts, ran)

    for rel in sorted(journeys):
        counts, ran = journeys[rel]
        print('JOURNEY %s %s' % (rel, ' '.join('%s %d' % (encode(k), v) for k, v in sorted(counts.items())) or 'no tests'))
        if ran == 0:
            faults.append('%s ran no test' % rel)
    for rel in on_disk:
        if rel not in journeys:
            faults.append('%s is on disk but not in the report' % rel)
    known = ', '.join('%s %d' % (s, totals.get(s, 0)) for s in STATUSES)
    other = ''.join(', %s %d' % (encode(s), n) for s, n in sorted(totals.items()) if s not in STATUSES)
    excused = sum(min(n, skips[k]) for k, n in listed_seen.items())
    all_tests = sum(totals.values())
    print('RUN files %d, tests %d: %s%s; %d excused by the skip list' % (run_files, all_tests, known, other, excused))
    j_files = len(journeys)
    j_ran = sum(ran for _, ran in journeys.values())
    print('JOURNEYS files %d (floor %d, %d on disk), tests that ran %d (floor %d)' % (j_files, floor_files, len(on_disk), j_ran, floor_tests))
    if j_files < floor_files:
        faults.append('%d journey files, below the floor of %d journey files' % (j_files, floor_files))
    if j_ran < floor_tests:
        faults.append('%d journey tests ran, below the floor of %d journey tests' % (j_ran, floor_tests))
    if suite_floor is not None:
        print('SUITE files %d (floor %d), tests that ran %d (floor %d)' % (run_files, suite_floor[1], run_ran, suite_floor[0]))
        if run_files < suite_floor[1]:
            faults.append('%d test files in the whole run, below the floor of %d' % (run_files, suite_floor[1]))
        if run_ran < suite_floor[0]:
            faults.append('%d tests ran in the whole run, below the floor of %d' % (run_ran, suite_floor[0]))
    if retry is not None:
        reason, unhandled, retried = retry
        print('RETRY tests %d (the report holds %d), run ended %s, unhandled errors %d, tests with the fails option %d'
              % (len(retried), all_tests, encode(reason), unhandled, sum(1 for entry in retried if entry[3])))
        if reason != 'passed':
            faults.append('the run ended "%s", not "passed" (vitest\'s reason, in the retry report)' % encode(reason))
        if unhandled:
            faults.append('%d unhandled error(s) in the run (in the retry report): errors raised outside any test'
                          % unhandled)
        retry_named = Counter()
        for file_name, test, values, fails in retried:
            rel = relative(root, file_name) or encode(file_name)
            retry_named[(rel, test)] += 1
            for key, what in RETRY_KEYS:
                if values[key] > 0:
                    faults.append('%s: %s :: %s' % (what % values[key], rel, encode(test)))
            # vitest records a test with the fails option as passed when it fails. Elsewhere in the suite that marks
            # a test that is meant to fail; a journey never is.
            if fails and rel.startswith(JOURNEY_DIR):
                faults.append('the fails option is set, so a failure records as passed: %s :: %s' % (rel, encode(test)))
        # The same tests, each as many times: a count alone could match with other names, or one test twice and
        # another missing.
        only_report = named - retry_named
        only_retry = retry_named - named
        if only_report or only_retry:
            faults.append('the retry report and the report do not name the same tests: %d only in the report, %d only '
                          'in the retry report (the report %d tests, the retry report %d)'
                          % (sum(only_report.values()), sum(only_retry.values()), all_tests, len(retried)))
            for diff, more, less in ((only_report, 'the report', 'the retry report'),
                                     (only_retry, 'the retry report', 'the report')):
                for (rel, test), n in sorted(diff.items())[:SHOWN]:
                    faults.append('%d time(s) more in %s than in %s: %s :: %s' % (n, more, less, rel, encode(test)))
                if len(diff) > SHOWN:
                    faults.append('%d more test(s) more often in %s than in %s, not shown' % (len(diff) - SHOWN, more, less))
    for (rel, test), listed in sorted(skips.items()):
        seen = listed_seen.get((rel, test), 0)
        if seen < listed:
            print('JOURNEY_NOTE on the skip list %d time(s), skipped %d time(s) in this run: %s :: %s'
                  % (listed, seen, rel, encode(test)))
    finish(faults)


if __name__ == '__main__':
    main(sys.argv)
