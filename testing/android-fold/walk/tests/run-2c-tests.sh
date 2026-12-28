#!/bin/bash
# run-2c-tests.sh: offline tests for restore-walk1.sh, uninstall-walk1.sh and delete-apk-walk1.sh. Nothing live: the
# scripts run as copies in tests/work/2c/bin with fake-adb-2c.sh and fake-ssh-2c.sh (no test here makes an ssh call;
# the phone is the stand-in folder tests/work/2c/phone). work/2c is cleared at the start and removed at the end file
# by file (the literal names in FILES) and folder by folder (rmdir, the names in DIRS); an unknown file left there
# fails the last test. Prints FAIL lines and the count. Run: bash tests/run-2c-tests.sh
set -u
TT=$(cd "$(/usr/bin/dirname "$0")" && pwd -P)
case $TT in */walk/tests) ;; *) echo "error: not in walk/tests"; exit 2 ;; esac
SRC=${TT%/tests}
WK=$TT/work/2c
BIN=$WK/bin PH=$WK/phone
RUNF=$WK/base/run-2026-12-19 EV=$WK/base/run-2026-12-19/evidence
DAY=2026-12-19
SCRIPTS="restore-walk1.sh uninstall-walk1.sh delete-apk-walk1.sh"
HEAD1='# Fold walk: run record'
OWNV='com.example.owner/.fill.OwnerFill$Service'
DEVV='com.andvaripass.app.dev/com.andvaripass.app.autofill.AndvariAutofillService'
TBV='com.google.android.marvin.talkback/com.google.android.marvin.talkback.TalkBackService'
FILES=(all-output.txt adb.log ssh.log apk-kept outside-target
  bin/restore-walk1.sh bin/uninstall-walk1.sh bin/delete-apk-walk1.sh elsewhere/bin/restore-walk1.sh
  base/run-2026-12-19/RESULT.md base/run-2026-12-19/run.env base/run-2026-12-19/evidence/p0-settings-before.txt
  base/run-2026-12-19/evidence/p0-talkback-before.txt base/run-2026-12-19/evidence/away.txt base/run-2026-12-20/RESULT.md
  phone/pkgs phone/pkgs.kept phone/ops.log phone/s-autofill_service phone/s-credential_service
  phone/s-credential_service_primary phone/s-enabled_accessibility_services phone/s-accessibility_enabled
  apk/andvari-dev-test.apk)
DIRS=(base/run-2026-12-19/evidence base/run-2026-12-19 base/run-2026-12-20 base phone apk bin elsewhere/bin elsewhere)
clean() {   # the known names only: files (or planted symlinks) by rm -f, folders by rmdir; anything unknown stays
  local f p
  case $WK in */walk/tests/work/2c) ;; *) return 1 ;; esac
  for f in "${FILES[@]}"; do p=$WK/$f; if [ -L "$p" ] || [ -f "$p" ]; then /usr/bin/rm -f -- "$p"; fi; done
  for f in "${DIRS[@]}"; do p=$WK/$f; if [ -L "$p" ]; then /usr/bin/rm -f -- "$p"; elif [ -d "$p" ]; then /usr/bin/rmdir -- "$p" 2>/dev/null; fi; done
  if [ -d "$WK" ] && [ ! -L "$WK" ]; then /usr/bin/rmdir -- "$WK" 2>/dev/null; fi
  /usr/bin/rmdir -- "$TT/work" 2>/dev/null
  return 0
}
pass=0 fail=0 OUT="" RC="" XE=()
ok() { pass=$((pass + 1)); }
no() { fail=$((fail + 1)); printf 'FAIL %s (exit %s)\n' "$1" "$RC"; }
t() { local name=$1; shift; if "$@"; then ok; else no "$name"; fi; }
has() { printf '%s\n' "$OUT" | /usr/bin/grep -q -E -- "$1"; }
hasnt() { ! has "$1"; }
nofix() { ! /usr/bin/grep -q -F -e "$1" -- "${@:2}" 2>/dev/null; }
nore() { ! /usr/bin/grep -q -E -e "$1" -- "${@:2}" 2>/dev/null; }
lines() { if [ -f "$1" ]; then /usr/bin/grep -c '' "$1"; else echo 0; fi; }
cntx() { if [ -f "$2" ]; then /usr/bin/grep -c -x -F -e "$1" -- "$2"; else echo 0; fi; }
uns() { /usr/bin/grep -c ' uninstall ' "$WK/adb.log"; }
run() {   # run <script> [arg]: the test copy with both fakes and the env in XE; OUT and RC; every output kept
  local s=$1; shift
  OUT=$(cd / && /usr/bin/env "${XE[@]}" WALK1_2C_TEST_ADB="$TT/fake-adb-2c.sh" WALK1_2C_TEST_SSH="$TT/fake-ssh-2c.sh" "$BIN/$s" "$@" 2>&1); RC=$?
  XE=()
  printf '%s\n' "$OUT" >> "$WK/all-output.txt"
}
allow() {   # allow <ERE>: every line of OUT matches it
  local l
  while IFS= read -r l; do [ -n "$l" ] || continue; [[ $l =~ $1 ]] || { printf 'not on the allowlist: %s\n' "$l"; return 1; }; done < <(printf '%s\n' "$OUT")
}
setkey() { printf 'set\n%s\n' "$2" > "$PH/s-$1"; }
getkey() { if [ "$(/usr/bin/sed -n 1p "$PH/s-$1")" = set ]; then /usr/bin/sed -n 2p "$PH/s-$1"; else echo null; fi; }
goodbefore() { printf 'autofill_service=%s\ncredential_service=null\ncredential_service_primary=\n' "$OWNV" > "$EV/p0-settings-before.txt"; }
ops() { if [ -f "$PH/ops.log" ]; then /usr/bin/tr '\n' ' ' < "$PH/ops.log"; fi; }
setup() {
  local f
  /usr/bin/mkdir -p "$BIN" "$EV" "$WK/base/run-2026-12-20" "$PH" "$WK/apk" "$WK/elsewhere/bin" || exit 1
  for f in $SCRIPTS; do /usr/bin/install -m 0700 "$SRC/$f" "$BIN/$f" || exit 1; done
  printf '%s\n- started (test)\n' "$HEAD1" > "$RUNF/RESULT.md"
  printf 'S=192.0.2.10:5555\nDISP=1\n' > "$RUNF/run.env"
  printf '# not a start record\n' > "$WK/base/run-2026-12-20/RESULT.md"
  goodbefore
  setkey autofill_service "$DEVV"; setkey credential_service "$DEVV"; setkey credential_service_primary "$DEVV"
  printf 'com.andvaripass.app\ncom.andvaripass.app.dev\norg.example.filltarget\ncom.android.settings\n' > "$PH/pkgs"
  printf 'walk1-2c test placeholder, not an apk\n' > "$WK/apk/andvari-dev-test.apk"
  printf 'outside\n' > "$WK/outside-target"
}

clean
[ ! -e "$WK" ] || { echo "error: work/2c holds a file this runner does not know: look by hand"; exit 2; }
setup
# the tools' required settings: the test copies use the test tree's own values, so these name nothing real
export ANDVARI_FOLD_BASE=$WK/not-used ANDVARI_FOLD_APK=$WK/not-used.apk ANDVARI_FOLD_APK_SHA256=not-used
SS=(); for s in $SCRIPTS; do SS+=("$SRC/$s"); done
ALL2C=("${SS[@]}" "$TT/fake-adb-2c.sh" "$TT/fake-ssh-2c.sh" "$TT/run-2c-tests.sh")

# --- static: syntax, modes, shebangs, banned words
for s in $SCRIPTS; do t "$s: bash -n" /bin/bash -n "$SRC/$s"; done
for s in $SCRIPTS; do t "$s: mode 700" [ "$(/usr/bin/stat -c %a "$SRC/$s")" = 700 ]; done
for s in restore-walk1.sh uninstall-walk1.sh delete-apk-walk1.sh; do
  t "$s: -p shebang and set -u" eval '[ "$(/usr/bin/sed -n 1p "$SRC/$s")" = "#!/bin/bash -p" ] && /usr/bin/grep -q -x "set -u" "$SRC/$s"'
done
t "no a""wk in any 2c file" nore '(^|[^a-z])a''wk([^a-z]|$)' "${ALL2C[@]}"
t "no CLI adm""in command in any 2c file" nore 'adm''in +(accounts|operator|audit)' "${ALL2C[@]}"

# --- guards: run directly, the test tree only, usage, the run folder
OUT=$(cd / && /bin/bash "$BIN/restore-walk1.sh" "$DAY" 2>&1); RC=$?
t "restore: refuses unless run directly" eval '[ "$RC" -eq 2 ] && has "run it directly"'
for s in restore-walk1.sh; do /usr/bin/install -m 0700 "$SRC/$s" "$WK/elsewhere/bin/$s"; done
OUT=$(cd / && /usr/bin/env WALK1_2C_TEST_ADB="$TT/fake-adb-2c.sh" "$WK/elsewhere/bin/restore-walk1.sh" "$DAY" 2>&1); RC=$?
t "restore: a test setting outside the test tree is refused" eval '[ "$RC" -eq 2 ] && has "outside the test tree"'
OUT=$(cd / && /usr/bin/env WALK1_2C_TEST_ADB=/usr/bin/true "$BIN/uninstall-walk1.sh" "$DAY" 2>&1); RC=$?
t "uninstall: a fake outside the test tree is refused" eval '[ "$RC" -eq 2 ] && has "outside the test tree"'
run restore-walk1.sh 2026-13-01; t "restore: a bad date is usage" eval '[ "$RC" -eq 2 ] && has "^usage: "'
run uninstall-walk1.sh 2026-12-21; t "uninstall: no run folder for that day" eval '[ "$RC" -eq 2 ] && has "no run folder for that day"'
run delete-apk-walk1.sh extra; t "apk: an argument is usage" eval '[ "$RC" -eq 2 ] && has "^usage: "'
t "guards: no phone write, no ssh" eval '[ ! -e "$PH/ops.log" ] && [ "$(lines "$WK/ssh.log")" -eq 0 ]'

# --- restore: refusals first (nothing written), then the three cases, the read-back, twice, a stuck key, TalkBack
/usr/bin/mv "$EV/p0-settings-before.txt" "$EV/away.txt"
run restore-walk1.sh "$DAY"
t "restore: a missing before-file is refused" eval '[ "$RC" -eq 3 ] && has "REFUSED: evidence/p0-settings-before.txt is missing"'
/usr/bin/ln -s "$EV/away.txt" "$EV/p0-settings-before.txt"
run restore-walk1.sh "$DAY"
t "restore: a symlinked before-file is refused" eval '[ "$RC" -eq 3 ] && has "REFUSED: evidence/p0-settings-before.txt is missing, a symlink or malformed"'
/usr/bin/rm -f -- "$EV/p0-settings-before.txt"
/usr/bin/mv "$EV/away.txt" "$EV/p0-settings-before.txt"
printf "autofill_service=it's\ncredential_service=null\ncredential_service_primary=\n" > "$EV/p0-settings-before.txt"
run restore-walk1.sh "$DAY"; t "restore: a value off the allowlist is refused" [ "$RC" -eq 3 ]
printf 'credential_service=null\nautofill_service=%s\ncredential_service_primary=\n' "$OWNV" > "$EV/p0-settings-before.txt"
run restore-walk1.sh "$DAY"; t "restore: keys out of order are refused" [ "$RC" -eq 3 ]
goodbefore
XE=(FAKE_ADB_STATE=offline); run restore-walk1.sh "$DAY"
t "restore: a Fold not connected is refused" eval '[ "$RC" -eq 3 ] && has "REFUSED: the Fold is not connected"'
XE=(FAKE_SETTINGS_FAIL=1); run restore-walk1.sh "$DAY"
t "restore: a failed read stops" eval '[ "$RC" -eq 4 ] && has "STOP: the settings read did not finish"'
t "restore: nothing written to the phone by any refusal or stop" [ ! -e "$PH/ops.log" ]
run restore-walk1.sh "$DAY"
t "restore: exit 0" [ "$RC" -eq 0 ]
t "restore: a value goes back exactly" has '\] autofill_service: put back as recorded \(exit 0\)$'
t "restore: null goes back by settings delete" has '\] credential_service: deleted \(the before-value was null\) \(exit 0\)$'
t "restore: empty goes back as empty" has '\] credential_service_primary: put back as empty \(exit 0\)$'
t "restore: the read-back, same per key" eval 'has "after: autofill_service same$" && has "after: credential_service same$" && has "after: credential_service_primary same$"'
t "restore: 3 of 3 same" has 'restore: 3 of 3 keys same as before$'
t "restore: the phone got put, delete, put-empty" [ "$(ops)" = "put autofill_service delete credential_service put-empty credential_service_primary " ]
t "restore: the word null never put" nofix put-null "$PH/ops.log"
t "restore: the phone holds the before-values exactly" eval '[ "$(getkey autofill_service)" = "$OWNV" ] && [ "$(getkey credential_service)" = null ] && [ "$(getkey credential_service_primary)" = "" ] && [ "$(/usr/bin/sed -n 1p "$PH/s-credential_service_primary")" = set ]'
RA='^\[restore [0-9]{2}:[0-9]{2}:[0-9]{2}\] (before-files: the 3 provider keys( and the 2 TalkBack keys)? read and on the allowlist|(autofill_service|credential_service|credential_service_primary|enabled_accessibility_services|accessibility_enabled): (as before \(not touched\)|deleted \(the before-value was null\) \(exit [0-9]{1,3}\)|put back as empty \(exit [0-9]{1,3}\)|put back as recorded \(exit [0-9]{1,3}\))|after: (autofill_service|credential_service|credential_service_primary|enabled_accessibility_services|accessibility_enabled) (same|DIFFERENT)|restore: [0-9]{1,2} of [0-9]{1,2} keys same as before|a key is still different: check it yourself \(nothing more is changed here\)|(REFUSED|STOP): [a-z0-9 ,:./_()-]+)$'
t "restore: output on the allowlist" allow "$RA"
: > "$PH/ops.log"
run restore-walk1.sh "$DAY"
t "restore: twice: exit 0" [ "$RC" -eq 0 ]
t "restore: twice: all 3 not touched" [ "$(printf '%s\n' "$OUT" | /usr/bin/grep -c 'as before (not touched)$')" -eq 3 ]
t "restore: twice: no write" [ ! -s "$PH/ops.log" ]
setkey credential_service "$DEVV"
XE=(FAKE_SETTINGS_STUCK=credential_service); run restore-walk1.sh "$DAY"
t "restore: a key that will not change: exit 1, DIFFERENT" eval '[ "$RC" -eq 1 ] && has "after: credential_service DIFFERENT$" && has "restore: 2 of 3 keys same as before$"'
t "restore: stuck: output on the allowlist" allow "$RA"
run restore-walk1.sh "$DAY"; t "restore: then put right" [ "$RC" -eq 0 ]
printf 'enabled_accessibility_services=null\naccessibility_enabled=0\n' > "$EV/p0-talkback-before.txt"
setkey enabled_accessibility_services "$TBV"; setkey accessibility_enabled 1
: > "$PH/ops.log"
run restore-walk1.sh "$DAY"
t "restore TalkBack: exit 0, 5 of 5" eval '[ "$RC" -eq 0 ] && has "restore: 5 of 5 keys same as before$" && has "the 3 provider keys and the 2 TalkBack keys"'
t "restore TalkBack: first; null deleted, the value put" [ "$(ops)" = "delete enabled_accessibility_services put accessibility_enabled " ]
t "restore TalkBack: the phone holds the before-values" eval '[ "$(getkey enabled_accessibility_services)" = null ] && [ "$(getkey accessibility_enabled)" = 0 ]'
t "restore TalkBack: output on the allowlist" allow "$RA"
/usr/bin/mv "$EV/p0-talkback-before.txt" "$WK/outside-target"
/usr/bin/ln -s "$WK/outside-target" "$EV/p0-talkback-before.txt"
run restore-walk1.sh "$DAY"
t "restore: a symlinked TalkBack file is refused" eval '[ "$RC" -eq 3 ] && has "p0-talkback-before.txt is a symlink or malformed"'
/usr/bin/rm -f -- "$EV/p0-talkback-before.txt"
printf 'enabled_accessibility_services=null\naccessibility_enabled=0\n' > "$EV/p0-talkback-before.txt"
t "restore: no settings value in any output" eval 'nofix OwnerFill "$WK/all-output.txt" && nofix AndvariAutofillService "$WK/all-output.txt" && nofix marvin "$WK/all-output.txt"'
t "restore: no settings value in RESULT.md" eval 'nofix OwnerFill "$RUNF/RESULT.md" && nofix AndvariAutofillService "$RUNF/RESULT.md" && nofix marvin "$RUNF/RESULT.md"'
t "restore: RESULT.md holds its section" /usr/bin/grep -q -E '^## Restore \(restore-walk1\.sh sha256 [0-9a-f]{64}, ' "$RUNF/RESULT.md"

# --- uninstall: the restore gate, refusals, a failed uninstall, then both gone with your andvari kept, twice
setkey autofill_service "$DEVV"
un0=$(uns)
run uninstall-walk1.sh "$DAY"
t "uninstall: refused before the restore" eval '[ "$RC" -eq 3 ] && has "1 of 5 settings are not back as before: run restore-walk1.sh first"'
t "uninstall: nothing uninstalled then" [ "$(uns)" -eq "$un0" ]
run restore-walk1.sh "$DAY"; t "uninstall: the restore first" [ "$RC" -eq 0 ]
/usr/bin/cp "$PH/pkgs" "$PH/pkgs.kept"
printf 'com.andvaripass.app.dev\norg.example.filltarget\ncom.android.settings\n' > "$PH/pkgs"
run uninstall-walk1.sh "$DAY"
t "uninstall: refused when your andvari is not listed once" eval '[ "$RC" -eq 3 ] && has "your andvari is not listed exactly once"'
/usr/bin/cp "$PH/pkgs.kept" "$PH/pkgs"
XE=(FAKE_PM=fail); run uninstall-walk1.sh "$DAY"
t "uninstall: a failed package read stops" eval '[ "$RC" -eq 4 ] && has "STOP: the package read did not finish"'
t "uninstall: nothing uninstalled by a refusal or stop" [ "$(uns)" -eq "$un0" ]
XE=(FAKE_UNINSTALL=fail); run uninstall-walk1.sh "$DAY"
t "uninstall: a failed uninstall is not confirmed" eval '[ "$RC" -eq 1 ] && has "andvari dev: NOT gone$" && has "the fill-target app: NOT gone$"'
t "uninstall: the packages unchanged by a failed uninstall" /usr/bin/cmp -s "$PH/pkgs" "$PH/pkgs.kept"
un1=$(uns)
run uninstall-walk1.sh "$DAY"
t "uninstall: exit 0" [ "$RC" -eq 0 ]
t "uninstall: both gone, your andvari kept" has "both test apps are gone; your andvari is still installed \(listed once\)$"
t "uninstall: counts before and after" eval 'has "before: andvari dev 1, the fill-target app 1, your andvari 1 \(of 4 packages\)$" && has "after: andvari dev 0, the fill-target app 0, your andvari 1 \(of 2 packages\)$"'
t "uninstall: exactly the two test packages" eval '[ "$(uns)" -eq $((un1 + 2)) ] && /usr/bin/grep -q -x -F -- "-s 192.0.2.10:5555 uninstall com.andvaripass.app.dev" "$WK/adb.log" && /usr/bin/grep -q -x -F -- "-s 192.0.2.10:5555 uninstall org.example.filltarget" "$WK/adb.log"'
t "uninstall: your andvari's package never in an uninstall" nore 'uninstall com\.andvaripass\.app$' "$WK/adb.log" "$PH/ops.log"
t "uninstall: your andvari's package still on the phone" [ "$(cntx com.andvaripass.app "$PH/pkgs")" -eq 1 ]
UA='^\[uninstall [0-9]{2}:[0-9]{2}:[0-9]{2}\] (settings: all [0-9] recorded keys read as before \(restore-walk1\.sh ran\)|(before|after): andvari dev [0-9]+, the fill-target app [0-9]+, your andvari [0-9]+ \(of [0-9]+ packages\)|(andvari dev|the fill-target app): (adb uninstall exit [0-9]{1,3}|not installed \(already gone\)|NOT gone)|both test apps are gone; your andvari is still installed \(listed once\)|your andvari: NOT listed once after the uninstalls: check the phone at once|(REFUSED|STOP): [a-z0-9 ,:./_()'\''-]+)$'
t "uninstall: output on the allowlist" allow "$UA"
run uninstall-walk1.sh "$DAY"
t "uninstall: twice is safe" eval '[ "$RC" -eq 0 ] && has "andvari dev: not installed \(already gone\)$" && has "the fill-target app: not installed \(already gone\)$"'
t "uninstall: twice: no new uninstall" [ "$(uns)" -eq $((un1 + 2)) ]

# --- the dev APK: a symlink, a sum off the pin, then the match, twice
/usr/bin/mv "$WK/apk/andvari-dev-test.apk" "$WK/apk-kept"
/usr/bin/ln -s "$WK/apk-kept" "$WK/apk/andvari-dev-test.apk"
run delete-apk-walk1.sh
t "apk: a symlink is refused, its target kept" eval '[ "$RC" -eq 3 ] && has "REFUSED: the dev APK.s path is a symlink" && [ -f "$WK/apk-kept" ]'
/usr/bin/rm -f -- "$WK/apk/andvari-dev-test.apk"
/usr/bin/mv "$WK/apk-kept" "$WK/apk/andvari-dev-test.apk"
printf 'x' >> "$WK/apk/andvari-dev-test.apk"
run delete-apk-walk1.sh
t "apk: a sum off the pin is refused, the file kept" eval '[ "$RC" -eq 3 ] && has "does not match its pinned sum: nothing deleted" && [ -f "$WK/apk/andvari-dev-test.apk" ]'
printf 'walk1-2c test placeholder, not an apk\n' > "$WK/apk/andvari-dev-test.apk"
run delete-apk-walk1.sh
t "apk: the matching file deleted and checked gone" eval '[ "$RC" -eq 0 ] && has "the dev APK is deleted and checked gone$" && [ ! -e "$WK/apk/andvari-dev-test.apk" ]'
t "apk: the fill-target APK named as not ours" has "not touched: the fill-target APK"
AA='^\[apk [0-9]{2}:[0-9]{2}:[0-9]{2}\] (the dev APK matches its pinned sum|the dev APK is deleted and checked gone|the dev APK is STILL there|the dev APK is not at its path: already gone, nothing deleted|not touched: the fill-target APK \(this tool deletes only the dev APK\)|REFUSED: .+)$'
t "apk: output on the allowlist" allow "$AA"
run delete-apk-walk1.sh
t "apk: twice is safe" eval '[ "$RC" -eq 0 ] && has "already gone, nothing deleted$"'
t "apk: one rm" eval '[ "$(/usr/bin/grep -c "/usr/bin/rm " "$SRC/delete-apk-walk1.sh")" -eq 1 ]'

clean
t "work/2c removed (no unknown file left)" [ ! -e "$WK" ]
echo "tests: $pass passed, $fail failed"
[ "$fail" -eq 0 ]
