#!/usr/bin/env python3
"""A helper of scripts/ci/journey-count.test.sh, which runs it; never used by the count step.

usage: retry-for.py <vitest json>

Writes to standard output a retry report, in the form scripts/ci/vitest-retry-report.mjs writes, that names exactly
the tests of a made-up vitest json report (each file and full name, as many times as the report holds it), each with
no retry or repeats setting, never retried or repeated, and without the fails option, for a run that ended "passed"
with no unhandled error. The self-test gives it to the cases that judge something else, so that their two reports
agree and the case shows only the fault it is about. The cases about the retry report itself use
fixtures/journey-count/retry-clean.json and variants of it made by hand.
"""
import json
import sys

REPORTER = 'scripts/ci/vitest-retry-report.mjs, format 3'


def main(argv):
    if len(argv) != 2:
        sys.exit('usage: retry-for.py <vitest json>')
    with open(argv[1], encoding='utf-8') as f:
        data = json.load(f)
    tests = []
    for record in data['testResults']:
        for test in record['assertionResults']:
            tests.append({'file': record['name'], 'name': test['fullName'], 'state': test['status'],
                          'retry': 0, 'repeats': 0, 'retryCount': 0, 'repeatCount': 0, 'fails': False})
    report = {'reporter': REPORTER, 'reason': 'passed', 'unhandledErrors': 0, 'tests': tests}
    sys.stdout.write(json.dumps(report, indent=1) + '\n')


if __name__ == '__main__':
    main(sys.argv)
