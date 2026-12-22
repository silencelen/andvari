# Android Fold walk tools: typing and reading

Shell tools that drive an Android phone over adb during a hand-run test walk of the andvari app's dev build
(package com.andvaripass.app.dev). They tap, type and read the screen, and keep the test values out of every
argument, log and printed line. They were written for a Galaxy Fold: some fixed positions and sizes (for example the
1968x2184 inner screen in chipfind.sh) assume that phone.

## What you need

- adb at /usr/bin/adb, with the phone paired and authorized (USB or wireless debugging).
- A phone with a debuggable dev build of the app installed (com.andvaripass.app.dev).
- bash, grep, sed, flock and python3 on the computer that runs the tools.
- A run folder (ANDVARI_FOLD_RUN) and a values command (ANDVARI_FOLD_VALUES), below.

## Settings

- ANDVARI_FOLD_RUN: required, no default. The run folder of one walk. Every tool stops at once when it is not set.
  Use a new run folder for every walk: capture tags and the crash-check state belong to one run.
- ANDVARI_FOLD_VALUES: required by the tools that read test values (signin2.sh, type-value.sh, valcheck.sh,
  valclean.sh, labels.sh, count.sh, tdump.sh, sdump.sh, adump.sh post, chipfind.sh). No default. The path of an
  executable command; see "The values command".

## The run folder

Make it before the walk:

- run.env: shell lines that the tools source (chipfind.sh reads only its S= line). The tools here read one line:
  S=<adb serial of the phone>, for example the ip:port of wireless debugging. chipfind.sh accepts only letters,
  digits and . _ : - (at most 64 characters). Keep the file to plain NAME=value lines.
- evidence/: an empty folder. Screen dumps, screenshots and capture files go here.
- A copy of these tools. Some tools call others from the run folder (signin2.sh, unlock.sh and confirm.sh call
  $ANDVARI_FOLD_RUN/focus.sh, type-value.sh and adump.sh; nav-to-signin.sh calls fold.sh; sdump.sh calls
  scrub.py), so copy the tool files into the run folder and run them from there.

The tools also write there: fold.sh's capture pid files, death.mark, death.log and .death.lock.

## The values command

The tools never hold a test value in a file or an argument. They run the command named by ANDVARI_FOLD_VALUES and
keep its output only in a shell variable or a pipe. Its output is secret: never log it, never print it.

- `all`: every test value the walk may type or show (account emails, passwords, recovery kits), one per line, each
  line at least 6 characters. The tools use them as fixed-string patterns to screen dumps, and refuse the answer
  when fewer than 4 come back or any line is shorter than 6 characters (an empty line too).
- `two <account>`: that account's email, then its password, one per line, no empty lines. The tools refuse fewer
  than 2, and any empty line.
- `one <name>`: the one value to type: exactly one line, not empty, with no ' (the phone shell's quote) and no
  carriage return. Anything else, and nothing is typed.
- A non-zero exit means "no values": every caller fails closed (the dump is deleted unread, nothing is typed). The
  tools never show the command's error output.
- When ANDVARI_FOLD_VALUES is not set, or is not an executable file, the tool takes the same fail-closed road, with
  one line naming the setting.

The tools accept two test accounts, `member` and `operator` (any other is refused). `two` gets the account, for
example `member`; `one` gets `<account>/email` or `<account>/password`.

## The tools

Every reading tool pulls a uiautomator dump to evidence/ and deletes the phone's copy at once. A dump that may hold a
test value is deleted unread.

- fold.sh <command>: general helpers. dump <name> [lines], shot <name>, settings, pkgs, logstart <tag> [filterspec],
  logstop <tag>, syslogstart <tag>, syslogstop <tag>, crashscan, deathmark, deathcheck [--restart-expected],
  tap <text> [nth], tapxy <x> <y>, type <text> (never for secrets), key <NAME>, fields. Exit 0 done, 1 refused or
  failed; deathcheck has its own exits (below).
- focus.sh email|password: exit 0 only when the focused field is the dev app's email (or password) field; 1 STOP.
- pos.sh <label>...: the bounds of nodes whose text or content-desc equals a label; nothing else. 1 no dump.
- labels.sh <label>... and count.sh <text>...: the given labels with bounds, or the given texts with node counts.
  0 printed; 1 no dump; 2 a test value on screen, deleted unread; 3 refused, deleted unread (values command failed
  or too few values, or a count that is not a number).
- toggles.sh <label>...: each label's bounds and the checked flag of the switch on its row. 1 no dump.
- tdump.sh <name> [lines]: a text dump after sign-in. 0 text printed (first [lines], default 60); 1 usage or no
  dump; 2 a password node or a test value, deleted unread; 3 refused, deleted unread (values command failed or too
  few values, or a count that is not a number).
- sdump.sh <name> <account> [lines]: a dump while an account is signed in, with that account's values replaced by
  scrub.py before anything is printed. 0 printed (scrub.py's count line first); 1 usage, not a test account, or no
  dump; 2 a sign-in or password field on screen, deleted unread; 3 refused, deleted unread; 4 scrub.py failed,
  deleted unread.
- adump.sh pre|post <name> [account]: the allowlist dump: never any text or content-desc, only class, resource-id,
  clickable, focused, password and bounds. pre: before the first typed character (0 or 1 only). post: after typing;
  0 printed; 1 usage, no dump, or post without a test account; 2 a password node or a value of the account, deleted
  unread; 3 refused, deleted unread.
- type-value.sh <account>/<email|password>: types that one value into the focused field (values command, then
  `adb shell -T` on stdin). 0 typed; 1 a name that is not on the list; 2 ANDVARI_FOLD_VALUES not set or not an
  executable file; 3 no usable value, nothing typed; 4 adb failed, so part of the value may be in the field.
- signin2.sh <account> <x> <y>: signs an account in: checks both fields are empty, types the email and the password
  with a focus check before each, taps Sign in at x,y, then runs adump.sh post. 5 refused BEFORE typing (values
  command failed, too few values, or a count that is not a number); 1 STOP (read the STOP line: it says whether
  anything was typed; when a value was not typed, or not in full, andvari dev is force-stopped first and nothing is
  tapped after it); 0, 2 or 3 from adump.sh post after typing.
- unlock.sh <account> and confirm.sh <account>: the unlock screen and the confirm dialog. 1 their own STOP (also
  when the password was not typed, or not in full: andvari dev is force-stopped first and nothing is tapped after
  it); 0 to 3 from adump.sh post after typing.
- nav-to-signin.sh <port> <admin key words>: from the app's first screen to the sign-in screen of a test server at
  http://127.0.0.1:<port>, checking the server card's admin key by count only. 1 STOP.
- valcheck.sh <account>: count only: files in the run folder that hold either value of that account. 1 STOP (also
  when the values command fails or its answer holds an empty line).
- valclean.sh: deletes unread every evidence/*.xml that holds a test value; a hit in any other file is printed as a
  FINDING (file name only). 1 STOP, with nothing deleted, when the values command fails, fewer than 4 values come
  back, or any is shorter than 6 characters.
- scrub.py <file>...: values on stdin, one per line; replaces each in the files with "<test value>" and prints only
  file names and counts. 1 when no values came. Run it with python3 -I.
- chipfind.sh labels <label>... | clickables <package>: an all-windows dump (inline autofill chips live in the
  keyboard's window). Password nodes are allowed only in the fill-target app (org.example.filltarget). 0 printed;
  1 usage or no dump; 2 a value or another password node, deleted unread; 3 refused (values command failed, too few
  values, or a count that is not a number).

## Crash checks (fold.sh)

The walk is cut into windows; each deathcheck ends one window and opens the next, so windows tile.

- Start both captures: fold.sh syslogstart <tag> and fold.sh logstart <tag> AndvariAskKey:S. Each first dumps the
  phone's buffered history: wait until both files stop growing (about 10 s), then fold.sh deathmark. Only deathmark
  opens the first window; it is refused unless one syslog and one logcat capture run, and once the walk has started.
- After every step: fold.sh deathcheck (with --restart-expected only for a step that relaunches the app on purpose).
- deathcheck exits: 0 clean; 1 FAIL; 2 READ; 3 NOTE.
  - FAIL: a crash or ANR line (FATAL EXCEPTION, Fatal signal, ANR in, am_anr, am_crash); no window start; no syslog
    or no logcat capture in the window; a capture not live, closed, restarted, late, shrunk or badly named;
    death.log not written; the next mark not written. Without --restart-expected also a death or kill line
    (am_proc_died, am_kill, has died) or the dev app's pid changed, gone or unknown.
  - READ: --restart-expected and none of the first FAILs. Never clean: classify each death or kill line by hand.
  - NOTE: the dev app was not running at the window start.
  - Refused (1, nothing written but the empty lock file): deathcheck before deathmark.
- Each check prints "n=<n> deathcheck counts: ..." and "n=<n> deathcheck: <verdict>", and appends both, with a UTC
  stamp, to death.log before the next mark moves in. For one n, the last verdict line in death.log counts.
- One at a time: deathmark and deathcheck hold the run's lock ($ANDVARI_FOLD_RUN/.death.lock); a second one is
  refused at once. Never remove .death.lock by hand.
- Capture tags are [A-Za-z0-9_-]+ and single-use. Once the walk has started, logstop and syslogstop refuse a tag that
  no deathcheck has seen yet: run deathcheck first.
- End of the walk: at least 20 s after the last step, deathcheck; then one idle deathcheck that must be clean; then
  logstop and syslogstop each tag; then crashscan. If the idle check is not clean, close nothing and read the verdict.
- After an adb drop: the window with the drop FAILs. Reconnect, close each dead tag, start NEW tags, wait until their
  files stop growing, then deathcheck (an expected FAIL: capture-closed late-capture). Redo the step whose window
  failed.
- death.mark lost or off its shapes: run deathcheck, never deathmark. It FAILs (no-window-start) and opens a fresh
  window.
- No line that names the release app (com.andvaripass.app, the whole name) is stored or counted.
- Known limits: other run-folder paths follow symlinks (death.log never does); a line that names both apps is dropped;
  a late capture can count lines from before the walk (a false FAIL, never a miss); a hung adb reads as an unknown
  pid (FAIL, or READ); a hand edit of a capture file that keeps its shape is not detected.

## Offline tests

Neither test uses a phone, the network or the real adb.

- deathlock-test.sh: tests fold.sh's run lock on a copy with a stand-in adb, in a scratch folder next to the script
  that is removed at the end. Run: bash deathlock-test.sh. It prints PASS or FAIL per check and a total (28 checks);
  exit 0 only when every check passes. It takes about a minute.
- tests-chipfind/run-tests.sh <path to chipfind.sh>: 7 cases on a copy of chipfind.sh with a fake adb (fake-adb.sh,
  which hands back the fixtures in fx/) and a fake values command (fake-values.sh). Before the first run, make the
  rig's run folder: tests-chipfind/run/run.env holding a made-up serial (for example S=fake-serial-0001) and an empty
  tests-chipfind/run/evidence/. It writes chipfind-under-test.sh (removed at the end) and a file named current in
  tests-chipfind/. It prints PASS or FAIL per case and a total.
