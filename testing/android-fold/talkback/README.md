# Fold walk: TalkBack and screen tools

These tools help test andvari by hand on an Android phone (written for a Galaxy Fold) over adb. They read the
screen and a few settings, and they turn TalkBack on and off in a way that can always be undone. They never type
into the phone and never print a test value.

## What you need

- A Linux machine with `adb` at `/usr/bin/adb`, and the usual tools at their standard paths (`/usr/bin/timeout`,
  `sed`, `tr`, `sha256sum`, `tail`, `stat`, `sync`, `mv`, `rm`, `date`).
- `/usr/bin/python3` for `tbread.sh`, `strips.sh` and `bright.sh`; `/usr/bin/ffmpeg` for `bright.sh`.
- A phone connected over adb (USB or wireless), with a debuggable build of the andvari app installed.
- `restore-walk1.sh` in `../walk/`, which puts the settings back. The tools here only name it in their notes and
  printed lines; they do not call it.

## Settings

| Setting | Default | Used by | What it is |
| --- | --- | --- | --- |
| `ANDVARI_FOLD_BASE` | required, no default | `tb-on.sh`, `tb-aside.sh`, `tb-side-check.sh` | The folder that holds the run folders, one per day, named `run-YYYY-MM-DD`. Unset or empty: the tool prints one error line and exits 2. |

The test-only settings (`WALK1_TB_TEST_ADB`, `WALK1_TB_TEST_SYNC`, `WALK1_TB_TEST_STAMP`, `WALK1_TEST_ADB`,
`WALK1_TEST_RT`) are only accepted from the offline tests' own copies under `tests/work/`. Set anywhere else, the
tool refuses with exit 2 (`tbread.sh`, `strips.sh` and `bright.sh` print only `error`).

## The run folder and run.env

`tb-on.sh`, `tb-aside.sh` and `tb-side-check.sh` take the run's day (`YYYY-MM-DD`, default today) and work in
`$ANDVARI_FOLD_BASE/run-<day>/`. Make that folder yourself before the walk (`../walk/README.md` says how). It
holds:

- `RESULT.md`: the run record, a plain file (not a symlink) whose first line is exactly `# Fold walk: run record`;
  each tool adds its own section and lines to it.
- `run.env`: plain lines, parsed and never sourced.
  - `S=<adb serial>`: the phone's adb serial (letters, digits and `._:-`, at most 64). Required.
  - `DISP=<display id>`: the display to read (digits). Used by `strips.sh` and `bright.sh`.
- `evidence/p0-settings-before.txt`: the settings file `restore-walk1.sh` needs (`autofill_service=`,
  `credential_service=`, `credential_service_primary=`, one per line).
- `evidence/p0-talkback-before.txt` and `evidence/p0-a11y-side-before.txt`: written by `tb-on.sh`, mode 600.

`tbread.sh`, `strips.sh` and `bright.sh` read `run.env` (the same `S=` and `DISP=` lines) from the folder the
script itself is in, and stop while a file named `STOP-window-dump` is in that folder.

## The tools

### tb-on.sh [YYYY-MM-DD]

Turns TalkBack on for the walk's last step. Before it changes anything, it writes the two TalkBack settings
(`enabled_accessibility_services`, `accessibility_enabled`) whole to `evidence/p0-talkback-before.txt`, in the form
`restore-walk1.sh` reads, and the three side settings (`touch_exploration_enabled`, `accessibility_button_targets`,
`accessibility_shortcut_target_service`) to `evidence/p0-a11y-side-before.txt`. It refuses when another
accessibility service is already on. It uses the phone's own system TalkBack package (Samsung's when both are
there) and the one TalkBack service the phone lists, then reads both settings back. Run it directly, under a
560000 ms timeout. Nothing may be typed while TalkBack is on; `restore-walk1.sh` turns it off.

Exit codes: 0 TalkBack on, both settings as asked; 1 a setting not as asked after the writes (run
`restore-walk1.sh` now); 2 usage, not run directly, `ANDVARI_FOLD_BASE` not set, no run folder for that day, a
run folder without the run record line, or a test setting outside the test tree; 3 refused, nothing changed on the
phone; 4 stopped (a phone read or write did not finish, the second read did not match the first, or a before-file
could not be kept or synced). The last lines say what to do next.

### tb-aside.sh [YYYY-MM-DD]

Only for a retry of `tb-on.sh`. It moves the two before-files aside to `<name>.aside-<stamp>` (never deleted,
never overwritten), but only when `RESULT.md` shows that the last `tb-on.sh` run wrote its before-file and ended
with no setting changed, and a fresh read of the two TalkBack settings equals the before-file. Run it under a
120000 ms timeout.

Exit codes: 0 moved aside (a retry may run); 2 usage, not run directly, `ANDVARI_FOLD_BASE` not set, no run
folder, a run folder without the run record line, or a test setting outside the test tree; 3 refused, nothing moved;
4 stopped (the read did not finish, or the side file moved and the main one did not: run it again).

### tb-side-check.sh [YYYY-MM-DD]

Run it after `restore-walk1.sh`. It reads the three side settings again and says, per setting, only `same`,
`differs` or `not comparable` against `evidence/p0-a11y-side-before.txt`. It never writes a setting. Run it
under a 120000 ms timeout.

Exit codes: 0 all three the same; 1 one differs or is not comparable (a NOTE line says which); 2 usage, not run
directly, `ANDVARI_FOLD_BASE` not set, no run folder, a run folder without the run record line, or a test
setting outside the test tree; 3 refused, nothing compared; 4 the read did not finish (run it again).

### tbread.sh (with tbread.py)

Takes one uiautomator window dump of the screen through adb (three ways, in order) and pipes it straight into
`tbread.py`, which prints only `refused`, `error`, or three answers: `account: yes|no`, `server: yes|no` and
`field: yes|no|absent|n/a` (whether the password field's spoken description names both). Typed content always
shows as `refused`. Afterwards it checks that uiautomator left no `/sdcard/window_dump.xml` on the phone; if it
did, it writes `STOP-window-dump`, removes the phone file and exits 5.

Exit codes: 0 answers; 2 error; 4 refused; 5 STOP. `tbread.py` alone: 0 answers; 2 error; 3 no XML at all;
4 refused.

### strips.sh place|read <strips.json> (with strips.py)

Reads one raw screen frame of display `DISP` and pipes it into `strips.py`. Use it with the fill-target pages:
every input there has a gray border while empty and a green one once filled, and a control box never changes.
`place` (from a frame of the empty page) finds the boxes and writes their strips to `strips.json`; `read` prints
each strip's mean color and one verdict line. Nothing is stored but `strips.json`.

Exit codes: 0 done; 2 unreadable frame, strips file, arguments or error; 3 the control changed or the frame size
changed (place again); 4 the control reads `grey` but a field is unclear; 5 place refused, or `STOP-window-dump` set.

### bright.sh <seconds 1-180> (with bright.py)

Records the display for that many seconds, decodes it in memory with ffmpeg at 32x32 gray, and prints one line
per frame: its index and mean brightness (0-255). andvari's windows record black, so a flash between the pick and
the fill shows as a dark frame.

Exit codes: 0 frames read; 1 none; 2 usage or error; 5 `STOP-window-dump` set.

### pages/login.html and pages/card.html

Two static fill targets for `strips.sh`: a login form (username, password) and a card form (name, month, year,
code, number). They hold no values and submit nowhere. Load them in the phone's browser.

## Offline tests

`tests/run-tb-tests.sh` tests `tb-on.sh`, `tb-side-check.sh` and `tb-aside.sh` with no phone and no network. Each
tool runs as a copy in `tests/work/tb/bin` with `tests/fake-adb-tb.sh` (and `tests/fake-sync-tb.sh` for
`tb-on.sh`), against a fake run folder and a fake phone with a made-up serial. One case uses the real
`/usr/bin/sync` on the test folder. The test folder must be named `talkback/tests`, and the tools and tests must
keep mode 700. Run it from anywhere:

    bash tests/run-tb-tests.sh

It prints a `FAIL` line for each failed case and then `tests: <n> passed, <m> failed`; it exits 0 only when
nothing failed. It removes its `tests/work/` folder when it ends.
