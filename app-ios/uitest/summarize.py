#!/usr/bin/env python3
"""Prints the UI tests' summary: the counts, the tests that failed and then passed, the tests that failed, the
skipped tests with their reasons, and a table of every try.

usage: summarize.py <uitest-summary.json> [--markdown] [--fail-on-crash-or-timeout] [--log <xcodebuild-test.log>]

The file is written by the tests themselves (AndvariUITests/Support/Recorder.swift): a list of
{"test", "status", "message", "seconds", "screenshots", "issues"}, one entry per try, so a retried test has one
entry per try, in the order they ran. Each item of "issues" is {"type", "inBundle"}: the XCTIssue type of one of
the try's issues, and whether its source location is a file of the test bundle. Files written before the issues
were kept have no "issues".

A test that fails and then passes is not a pass. A failed try is a crash or a timeout when any one of these holds:
  a. one of its issues has the type system, uncaughtException or unknown;
  b. its message holds one of CRASH_OR_TIMEOUT_PHRASES, in upper or lower case;
  c. one of its issues is an assertion failure with no source location in the test bundle: XCTest raised it on
     its own, so it is no check of this bundle.
Any other failed try is another failure. A file without "issues" is judged by (b) alone. A test with a crash or
a timeout in any of its failed tries is listed as "crash or timeout"; a test that failed and then passed with
other failures only is listed as "unsteady: to mend".

--log reads xcodebuild's own log of the same run. The test runner can report a try that ran past its time
allowance as passed, and a summary file can lack the tries of a test runner that xcodebuild stopped. So each test
that the log names as over its allowance gets a failed try with the log's words as its message: its passed try
that ran at least as long as the allowance, else its try that never finished, else a new try put before its
other tries. The summary then also gives the log's numbers of finished tries and of test runner restarts.

Exit status 1 when the file is missing or empty. With --fail-on-crash-or-timeout, also 1 when a test had a crash
or a timeout in one of its failed tries, whatever its outcome: passed, skipped or failed in a later try, or no
other try at all (a try that never finished counts, by its message); and 1 when --log was given and the log could
not be read. 0 otherwise.
"""
import json
import re
import sys

# The Recorder's message for a try that never finished holds this.
UNFINISHED = "the test runner stopped during this try"
# Words in a failed try's message that mark a crash or a timeout (rule b). XCTest says "failed to terminate" when
# the app will not quit, as after a hang.
CRASH_OR_TIMEOUT_PHRASES = (
    "exceeded execution time allowance",
    "is not running at the end of the test",
    "crashed",
    "lost connection to the application",
    "failed to terminate",
    UNFINISHED,
)
# Issue types that mark a crash or a timeout (rule a).
CRASH_OR_TIMEOUT_TYPES = ("system", "uncaughtException", "unknown")

# Lines of xcodebuild's log: a try over its time allowance, a finished try, a restarted test runner.
TIMEOUT_LINE = re.compile(r"Test Case '-\[([^\] ]+) ([^\] ]+)\]' (exceeded execution time allowance of (\d+) minutes?)")
FINISHED_LINE = re.compile(r"Test Case '-\[[^\]]+\]' (passed|failed|skipped) \(")
RESTART_TEXT = "Restarting after unexpected exit, crash, or test timeout"


def brief(message):
    """The first lines of a message: XCTest appends whole UI trees to some failures. The file keeps all of it."""
    lines = (message or "").splitlines()
    text = "\n".join(lines[:3])
    if len(lines) > 3 or len(text) > 400:
        text = text[:400] + " […]"
    return text


def headline(message):
    """The first line of a message that holds anything, cut at 200 characters."""
    for line in (message or "").splitlines():
        if line.strip():
            return line if len(line) <= 200 else line[:200] + " [...]"
    return ""


def short(name):
    """A test's name as Class.method, without the module that some names start with."""
    return ".".join(name.split(".")[-2:])


def crash_or_timeout(entry):
    """Whether a failed try is a crash or a timeout, by the rules in this file's docstring."""
    message = (entry.get("message") or "").lower()
    if any(phrase in message for phrase in CRASH_OR_TIMEOUT_PHRASES):
        return True
    issues = entry.get("issues")
    if not isinstance(issues, list):
        return False
    for issue in issues:
        if not isinstance(issue, dict):
            continue
        if issue.get("type") in CRASH_OR_TIMEOUT_TYPES:
            return True
        if issue.get("type") == "assertionFailure" and not issue.get("inBundle"):
            return True
    return False


def read_log(path):
    """From xcodebuild's log: the tries over their time allowance as (Class.method, allowance in seconds, words),
    the number of finished tries, and the number of test runner restarts."""
    timeouts, finished, restarts = [], 0, 0
    with open(path, encoding="utf-8", errors="replace") as handle:
        for line in handle:
            found = TIMEOUT_LINE.search(line)
            if found:
                test = "%s.%s" % (found.group(1).split(".")[-1], found.group(2))
                timeouts.append((test, int(found.group(4)) * 60, "Test " + found.group(3)))
            elif FINISHED_LINE.search(line):
                finished += 1
            if RESTART_TEXT in line:
                restarts += 1
    return timeouts, finished, restarts


def add_timeouts(entries, timeouts):
    """The entries, with a failed try for each try that the log names as over its time allowance, as this file's
    docstring says."""
    entries = [dict(entry) for entry in entries]
    taken = set()
    for test, allowance, words in timeouts:
        message = "%s (xcodebuild's log)" % words
        tries = [entry for entry in entries if short(entry["test"]) == test]
        free = [entry for entry in tries if id(entry) not in taken]
        hit = None
        for entry in free:
            if entry["status"] == "passed" and entry.get("seconds", 0) >= allowance:
                hit = entry
                entry["status"] = "failed"
                entry["message"] = message + "; the test runner reported this try as passed"
                break
        if hit is None:
            for entry in free:
                if entry["status"] == "failed" and UNFINISHED in (entry.get("message") or "").lower():
                    hit = entry
                    entry["message"] = "%s\n%s" % (message, entry["message"])
                    break
        if hit is None:
            hit = {"test": tries[0]["test"] if tries else test, "status": "failed", "message": message,
                   "seconds": float(allowance), "screenshots": []}
            first = next((index for index, entry in enumerate(entries) if tries and entry is tries[0]), len(entries))
            entries.insert(first, hit)
        taken.add(id(hit))
    return entries


def verdict(tries):
    """A test's outcome from its tries: passed, failed then passed, failed or skipped."""
    statuses = [entry["status"] for entry in tries]
    if "failed" in statuses:
        return "failed then passed" if "passed" in statuses else "failed"
    if "passed" in statuses:
        return "passed"
    return "skipped"


def judge(entries):
    """Each test's tries, in the order the tests first ran, with its outcome and whether a failed try of it was a
    crash or a timeout: {test: (tries, outcome, crash or timeout)}."""
    tests = {}
    for entry in entries:
        tests.setdefault(entry["test"], []).append(entry)
    return dict((test, (tries, verdict(tries), any(crash_or_timeout(entry) for entry in tries if entry["status"] == "failed")))
                for test, tries in tests.items())


def lists(tests):
    """The tests that failed and then passed, that failed, and that were skipped: [(title, [(test, what, words)])],
    where "what" is None for a skip and "words" is its reason."""
    flaky, failed, skipped = [], [], []
    for test, (tries, outcome, crash) in tests.items():
        statuses = ", ".join(entry["status"] for entry in tries)
        failures = [entry for entry in tries if entry["status"] == "failed"]
        if outcome == "failed then passed":
            flaky.append((test, "(%s): %s" % (statuses, "crash or timeout" if crash else "unsteady: to mend"), headline(failures[0].get("message")) or "no message"))
        elif outcome == "failed":
            failed.append((test, "(%s): %s" % (statuses, "crash or timeout" if crash else "other failure"), headline(failures[0].get("message")) or "no message"))
        reasons = [entry.get("message") for entry in tries if entry["status"] == "skipped"]
        if reasons:
            skipped.append((test, None, headline(reasons[-1]) or "no reason given"))
    return [("Failed, then passed", flaky), ("Failed", failed), ("Skipped", skipped)]


def main():
    path = sys.argv[1]
    options = sys.argv[2:]
    markdown = "--markdown" in options
    fail_on_crash_or_timeout = "--fail-on-crash-or-timeout" in options
    log_path = options[options.index("--log") + 1] if "--log" in options[:-1] else None
    try:
        with open(path, encoding="utf-8") as handle:
            entries = json.load(handle)
    except (OSError, ValueError) as error:
        print("No summary: %s" % error)
        return 1
    if not entries:
        print("No summary: no test finished.")
        return 1
    log_note = None
    # Why a log that was given was not read, for the exit status with --fail-on-crash-or-timeout; None once it was read.
    log_unread = "--log names no file" if "--log" in options and not log_path else None
    if log_path:
        try:
            timeouts, finished, restarts = read_log(log_path)
        except OSError as error:
            log_note = "xcodebuild's log not read: %s" % error
            log_unread = str(error)
        else:
            log_note = ("xcodebuild's log: finished tries %d (in the summary file: %d); over the time allowance: %d; test runner restarts: %d"
                        % (finished, len(entries), len(timeouts), restarts))
            entries = add_timeouts(entries, timeouts)
    counts = {}
    for entry in entries:
        counts[entry["status"]] = counts.get(entry["status"], 0) + 1
    totals = ", ".join("%d %s" % (counts[key], key) for key in sorted(counts))
    tests = judge(entries)
    outcomes = [outcome for _, outcome, _ in tests.values()]
    count_line = "Tests: %d (%d passed, %d failed then passed, %d failed, %d skipped); %d with a crash or a timeout" % (
        len(tests), outcomes.count("passed"), outcomes.count("failed then passed"), outcomes.count("failed"),
        outcomes.count("skipped"), sum(1 for _, outcome, crash in tests.values() if crash and outcome != "skipped"))
    if markdown:
        print("### iOS UI tests: %s\n" % totals)
        print("%s\n" % count_line)
        for title, items in lists(tests):
            print("**%s**\n" % title)
            for test, what, words in items:
                if what is None:
                    print("- `%s`: %s" % (test, words))
                else:
                    print("- `%s` %s; first failure: %s" % (test, what, words))
            if not items:
                print("- none")
            print("")
        if log_note:
            print("%s\n" % log_note)
        print("| Test | Status | Seconds | Screenshots | Message |")
        print("|---|---|---|---|---|")
        for entry in entries:
            message = brief(entry.get("message")).replace("\n", "<br>").replace("|", "\\|")
            print("| %s | %s | %.0f | %d | %s |" % (entry["test"], entry["status"], entry.get("seconds", 0), len(entry.get("screenshots", [])), message))
    else:
        print(totals)
        print(count_line)
        for title, items in lists(tests):
            print("%s:%s" % (title, "" if items else " none"))
            for test, what, words in items:
                if what is None:
                    print("  %s: %s" % (test, words))
                else:
                    print("  %s %s" % (test, what))
                    print("      first failure: %s" % words)
        if log_note:
            print(log_note)
        width = max(len(entry["test"]) for entry in entries)
        for entry in entries:
            print("%-8s %-*s %4.0fs %2d shots" % (entry["status"], width, entry["test"], entry.get("seconds", 0), len(entry.get("screenshots", []))))
            for line in brief(entry.get("message")).splitlines():
                print("         %s" % line)
    if fail_on_crash_or_timeout:
        status = 0
        if log_unread is not None:
            print("\nExit status 1 (--fail-on-crash-or-timeout): xcodebuild's log was given and could not be read (%s), so a try"
                  " that ran past its time allowance may stand here as passed" % log_unread)
            status = 1
        hits = [(test, tries) for test, (tries, _, crash) in tests.items() if crash]
        if hits:
            print("\nExit status 1 (--fail-on-crash-or-timeout): %d test(s) had a crash or a timeout in a try, whatever their outcome: %s"
                  % (len(hits), ", ".join("%s (%s)" % (test, ", ".join(entry["status"] for entry in tries)) for test, tries in hits)))
            status = 1
        return status
    return 0


if __name__ == "__main__":
    sys.exit(main())
