# Android Fold walk tools

These shell tools help run one manual test walk of the andvari dev build on a
foldable Android phone over adb, and put the phone back the way it was after
the walk. The folder also holds offline tests for the tools.

The tools only talk to the phone through adb. They print fixed lines and
counts, never a serial, a setting value or a dump. Each line a tool prints also
goes into the run folder's RESULT.md, under a section named after the step.

## What you need

- bash, and adb at /usr/bin/adb. The tools call every program by its absolute
  path (/usr/bin/sed, /usr/bin/grep, /usr/bin/timeout and so on).
- A phone with USB or wireless debugging turned on, connected to adb.
- Your own debuggable build of the andvari dev app (package
  com.andvaripass.app.dev), as an APK file.
- An APK of the fill-target test app (package org.example.filltarget).
- Your own andvari app, the release (com.andvaripass.app), installed on the
  phone. The tools call it "your andvari". They never name it in a write, and
  they check that it is listed exactly once before and after.

Run each tool directly (./restore-walk1.sh, not bash restore-walk1.sh), so its
`#!/bin/bash -p` line holds: bash then reads no BASH_ENV file and imports no
function. Most tools refuse to run otherwise.

## Settings

| Setting | Default | Used by | What it is |
|---|---|---|---|
| ANDVARI_FOLD_BASE | required | install, restore, uninstall | The folder that holds the run folders (run-YYYY-MM-DD). |
| ANDVARI_FOLD_APK | required | install, delete-apk | The path of your dev APK. |
| ANDVARI_FOLD_APK_SHA256 | required | install, delete-apk | The sha256 of that APK (64 hex characters). |
| ANDVARI_FOLD_FILLTARGET_APK | required | install | The path of the fill-target APK. |
| ANDVARI_FOLD_FILLTARGET_SHA256 | required | install | The sha256 of that APK. |

If a required setting is not set, the tool stops at once with exit code 2 and a
line that names it, before it does anything else.

The two sums are a safety check: a tool installs or deletes a file only when
its sha256 is exactly the one you set. Take the sum of your own build with
`sha256sum <file>`.

The offline tests use WALK1_TEST_ADB, WALK1_2C_TEST_ADB and WALK1_2C_TEST_SSH
to name their fakes. Never set them yourself: the tools accept them only from
the tests' own work folders, and refuse otherwise.

## The run folder

The tools act on one run folder: ANDVARI_FOLD_BASE/run-YYYY-MM-DD. The day is
the tool's argument, and today by default. Make this folder yourself before
the walk: no tool here makes it. A tool refuses the folder unless it is a real
folder (not a symlink) and its RESULT.md is a plain file (not a symlink) that
starts with this exact line:

    # Fold walk: run record

The run folder holds:

- RESULT.md: the run record. Write its first line yourself; each tool then
  adds a section with its own lines.
- run.env, mode 600. It is parsed, never sourced. Its lines:
  - `S=<serial>`: the phone's adb serial (for wireless debugging, the
    ip:port that adb shows). Letters, digits and `. _ : -` only, at most 64
    characters.
  - `DISP=<id>`: the id of the phone's inner display (digits). The screen
    readers of the walk use it; the tools here do not.
- evidence/p0-settings-before.txt: the phone's settings before the walk, three
  lines in this order: `autofill_service=<value>`, `credential_service=<value>`,
  `credential_service_primary=<value>`. An empty value stays empty. `null`
  means the key was not set. Values use only `A-Z a-z 0-9 . _ / : $ -`.
- evidence/p0-talkback-before.txt (only when ../talkback/tb-on.sh turned
  TalkBack on for the walk; it writes this file):
  `enabled_accessibility_services=<value>` and
  `accessibility_enabled=<value>`, in the same form.

## The tools, in walk order

1. Make the run folder (above) and connect the phone to adb.
2. install-walk1.sh [YYYY-MM-DD]: installs the two test apps. For each APK it
   makes a private copy in the run folder, checks the copy's sha256 against
   the setting, runs `adb install` on the copy, removes the copy, and then
   checks by a count-only package read that the app is listed exactly once.
   Run it under a 400 second timeout.
   Exit: 0 both installed; 1 not confirmed; 2 usage or no run folder; 3
   refused; 4 a read did not finish.
3. displayed.sh mark | read '<MM-DD hh:mm:ss.mmm>': times how fast the dev
   app shows its screens. `mark` prints the phone's current time. `read`
   prints the "Displayed com.andvaripass.app.dev/..." log lines since that
   time. The log is filtered on the phone, so no other log line reaches this
   computer. It reads run.env from its own folder, so put a copy of it in the
   run folder and run it from there. It refuses while a file named
   STOP-window-dump is in that folder.
   Exit: 0 lines printed; 1 no such line; 2 usage or a bad time; 3 adb failed;
   5 STOP-window-dump is there.
4. restore-walk1.sh [YYYY-MM-DD]: puts the settings back from the before-files
   (the TalkBack keys first, when that file is there). A `null` value is put
   back with `settings delete`, an empty one as "", any other exactly. A key
   that is already right is not touched. Then it reads every key again and
   checks it. Run it before uninstall-walk1.sh, under a 360 second timeout.
   Exit: 0 every key same as before; 1 a key is still different; 2 usage, not
   run directly, no run folder for that day, a folder without the run record
   line, or a test setting outside the test tree; 3 refused, nothing changed;
   4 stopped: a read or a write did not finish (run it again).
5. uninstall-walk1.sh [YYYY-MM-DD]: removes the two test apps
   (com.andvaripass.app.dev and org.example.filltarget, by exact name). It
   refuses unless every recorded setting already reads as before, so run
   restore-walk1.sh first. Run it under a 450 second timeout.
   Exit: 0 both test apps gone and your andvari still listed once; 1
   not confirmed; 2 as for restore; 3 refused, nothing uninstalled; 4 stopped:
   a read did not finish (run it again).
6. Disconnect the phone from adb.
7. delete-apk-walk1.sh (no arguments): deletes the dev APK file named by
   ANDVARI_FOLD_APK, so the debuggable build does not stay on this computer.
   It deletes only a plain file (never a symlink) whose sha256 matches
   ANDVARI_FOLD_APK_SHA256. It never touches the fill-target APK.
   Exit: 0 deleted, or already gone; 1 the delete did not take; 2 usage, not
   run directly, or a test setting outside the test tree; 3 refused, nothing
   deleted.

restore-walk1.sh, uninstall-walk1.sh and delete-apk-walk1.sh are safe to run
twice: what is already done reads as done.

## Offline tests

The tests need no phone and no network, and never call the real adb. They run
copies of the tools with fakes in place of adb and ssh, under tests/work, and
remove that folder at the end. The tools accept the fakes only when this folder
is named walk, so keep its name.

    bash tests/run-tests.sh       # displayed.sh, and the talkback readers' .py files: 208 checks
    bash tests/run-2c-tests.sh    # restore, uninstall, delete-apk: 74 checks

tests/run-tests.sh also runs strips.py, bright.py and tbread.py from the
talkback folder beside this one (../talkback), so keep the two folders side by
side. It needs python3 at /usr/bin/python3 (called as python3).

Run them one after the other, never at the same time: both clean up
tests/work. The tool files must keep mode 700; one check looks for it. Each
script prints its FAIL lines, if any, and its count, and exits 0 only when every
check passed.
