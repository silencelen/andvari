#!/bin/bash -p
# restore-walk1.sh [YYYY-MM-DD]: after the walk, puts the phone's autofill and credential provider settings back,
# from the run folder's evidence/p0-settings-before.txt (the starting state: autofill_service, credential_service,
# credential_service_primary as key=value lines, each value from the same "v:" read as below).
# A before-value "null" (settings get prints null for an unset key) is restored with `settings delete secure <key>`:
# the word null is NEVER put back. An empty value goes back as "" (settings put secure <key> ""). Any other value goes
# back exactly, single-quoted on the phone (the allowlist [A-Za-z0-9._/:$-] holds no quote and no space). A key that
# already reads as before is not touched. Then the SAME "v:" read must equal the before-file key by key ("same" per
# key), so the phone's autofill and credential provider are again exactly as before.
# If the run folder also holds evidence/p0-talkback-before.txt (the same key=value form, for
# enabled_accessibility_services and accessibility_enabled), those two are restored FIRST, the same way, with the
# same check.
# Both files are checked before any change: plain files (no symlink), exactly their keys in order, every value on
# the allowlist. Run it DIRECTLY (./restore-walk1.sh): BEFORE uninstall-walk1.sh (the autofill setting must be back
# before its service is removed) and before adb is disconnected. Safe to run twice. Each line also goes into
# RESULT.md under "## Restore". Prints only key names, fixed words and counts: never a value or the serial.
# Worst case about 6 minutes (get-state 20 s; per set two reads and up to three writes of 30 s): run it under a
# 360000 ms timeout.
# Exit: 0 every key same as before; 1 a key still different after the restore (its line says which); 2 usage, not
# run directly, no run folder for that day, a folder without the run record line, or a test setting outside the test
# tree; 3 refused, nothing changed: a before-file missing, a symlink or malformed, no serial, or the Fold not
# connected; 4 stopped: a read or a write did not finish (run it again).
set -u
umask 077
case $- in *p*) ;; *) echo "error: run it directly (./restore-walk1.sh), so its -p shebang holds"; exit 2 ;; esac
D=$(cd "$(/usr/bin/dirname "$0")" && pwd -P) || { echo "error"; exit 2; }
ME=$D/${0##*/}
cd / || { echo "error"; exit 2; }
ADB=/usr/bin/adb BASE=${ANDVARI_FOLD_BASE:-}
[ -n "$BASE" ] || { echo "error: ANDVARI_FOLD_BASE is not set (the folder that holds the run-YYYY-MM-DD folders)"; exit 2; }
if [ -n "${WALK1_2C_TEST_ADB:-}" ]; then   # only the offline tests' copies, with that tree's fake
  case "$D" in */walk/tests/work/2c/bin) ;; *) echo "error: test settings outside the test tree"; exit 2 ;; esac
  TT=${D%/work/2c/bin}
  [ "$WALK1_2C_TEST_ADB" = "$TT/fake-adb-2c.sh" ] || { echo "error: test settings outside the test tree"; exit 2; }
  ADB=$WALK1_2C_TEST_ADB BASE=${D%/bin}/base
fi
TO=/usr/bin/timeout SED=/usr/bin/sed TR=/usr/bin/tr SHA=/usr/bin/sha256sum TAIL=/usr/bin/tail
HEAD1='# Fold walk: run record'
USAGE="usage: restore-walk1.sh [YYYY-MM-DD] (the run folder's day; default today)"
[ $# -le 1 ] || { echo "$USAGE"; exit 2; }
DAY=${1:-$(/usr/bin/date +%F)}
[[ $DAY =~ ^20[0-9]{2}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])$ ]] || { echo "$USAGE"; exit 2; }
RUN=$BASE/run-$DAY
{ [ -d "$RUN" ] && [ ! -L "$RUN" ]; } || { echo "error: there is no run folder for that day"; exit 2; }
REC=$RUN/RESULT.md
{ [ ! -L "$REC" ] && [ "$("$SED" -n '1p' "$REC" 2>/dev/null)" = "$HEAD1" ]; } || { echo "error: that run folder has no run record: RESULT.md must be a plain file whose first line is # Fold walk: run record"; exit 2; }
say() {
  local l
  l="[restore $(/usr/bin/date +%H:%M:%S)] $*"
  printf '%s\n' "$l"
  printf -- '- %s\n' "$l" 2>/dev/null >> "$REC"
  return 0
}
printf '\n## Restore (restore-walk1.sh sha256 %s, %s)\n\n' "$("$SHA" 2>/dev/null < "$ME" | "$SED" -n -E 's/^([0-9a-f]{64})  -$/\1/p')" \
  "$(/usr/bin/date '+%Y-%m-%d %H:%M:%S %Z')" 2>/dev/null >> "$REC"
A() { "$TO" -k 5 "$1" "$ADB" "${@:2}" </dev/null 2>/dev/null; }
P() {   # P <seconds> <phone command>: its output, \r stripped, only if the last line is walk1-end (then dropped)
  local o
  o=$(A "$1" -s "$S" shell "$2" | "$TR" -d '\r')
  [ "$(printf '%s\n' "$o" | "$TAIL" -n 1)" = walk1-end ] || return 1
  printf '%s\n' "$o" | "$SED" '$d'
}
VAL='^[A-Za-z0-9._/:$-]{0,1024}$'
VRE='^v:[A-Za-z0-9._/:$-]{0,1024}$'
# the form of evidence/p0-settings-before.txt, and the same form for the two TalkBack keys
SCMD='for k in autofill_service credential_service credential_service_primary; do if v=$(settings get secure $k); then printf "v:%s\n" "$v"; else echo walk1-fail; fi; done; echo walk1-end'
TCMD='for k in enabled_accessibility_services accessibility_enabled; do if v=$(settings get secure $k); then printf "v:%s\n" "$v"; else echo walk1-fail; fi; done; echo walk1-end'
PK=(autofill_service credential_service credential_service_primary)
TK=(enabled_accessibility_services accessibility_enabled)
B1=$RUN/evidence/p0-settings-before.txt B2=$RUN/evidence/p0-talkback-before.txt
BV=() NV=() WANT=() same=0 total=0
before() {   # before <file> <key>...: BV = its values in key order; 1 unless a plain file (no symlink) holding exactly
  local f=$1 i=0 k v lines=()   # those keys, in order, each value on the before-files' allowlist
  shift
  BV=()
  { [ ! -L "$f" ] && [ -f "$f" ]; } || return 1
  mapfile -t lines < "$f" 2>/dev/null || return 1
  [ "${#lines[@]}" -eq $# ] || return 1
  for k in "$@"; do
    case ${lines[$i]} in "$k="*) ;; *) return 1 ;; esac
    v=${lines[$i]#"$k="}
    [[ $v =~ $VAL ]] || return 1
    BV+=("$v")
    i=$((i + 1))
  done
}
now() {   # now <read command> <n>: NV = the phone's values by the v: read that made the before-files; 1 unless exactly <n> allowlisted lines
  local o l
  NV=()
  o=$(P 30 "$1") || return 1
  while IFS= read -r l; do [[ $l =~ $VRE ]] || return 1; NV+=("${l#v:}"); done < <(printf '%s\n' "$o")
  [ "${#NV[@]}" -eq "$2" ]
}
restore_set() {   # restore_set <read command> <key>...: with WANT = the before values; puts back what differs, reads again
  local cmd=$1 i k w c o what
  shift
  now "$cmd" $# || { say "STOP: the settings read did not finish or is unparsable: nothing more was changed"; exit 4; }
  i=0
  for k in "$@"; do
    w=${WANT[$i]}
    if [ "${NV[$i]}" = "$w" ]; then
      say "$k: as before (not touched)"
    else
      case $w in
        null) c="settings delete secure $k" what="deleted (the before-value was null)" ;;   # never the word null put back
        "") c="settings put secure $k \"\"" what="put back as empty" ;;
        *) c="settings put secure $k '$w'" what="put back as recorded" ;;
      esac
      o=$(P 30 "$c >/dev/null 2>&1; echo rc:\$?; echo walk1-end") || { say "STOP: $k: the write did not finish"; exit 4; }
      [[ $o =~ ^rc:([0-9]{1,3})$ ]] || { say "STOP: $k: the write gave no exit"; exit 4; }
      say "$k: $what (exit ${BASH_REMATCH[1]})"
    fi
    i=$((i + 1))
  done
  now "$cmd" $# || { say "STOP: the settings read after the restore did not finish or is unparsable"; exit 4; }
  i=0
  for k in "$@"; do
    total=$((total + 1))
    if [ "${NV[$i]}" = "${WANT[$i]}" ]; then say "after: $k same"; same=$((same + 1)); else say "after: $k DIFFERENT"; fi
    i=$((i + 1))
  done
}

S=$("$SED" -n -E 's/^S=([A-Za-z0-9._:-]{1,64})$/\1/p' "$RUN/run.env" 2>/dev/null)
[[ $S =~ ^[A-Za-z0-9._:-]{1,64}$ ]] || S=""
# 1. both before-files, before any change
before "$B1" "${PK[@]}" || { say "REFUSED: evidence/p0-settings-before.txt is missing, a symlink or malformed: nothing was changed"; exit 3; }
PB=("${BV[@]}") TB=() TON=""
if [ -e "$B2" ] || [ -L "$B2" ]; then
  before "$B2" "${TK[@]}" || { say "REFUSED: evidence/p0-talkback-before.txt is a symlink or malformed: nothing was changed"; exit 3; }
  TB=("${BV[@]}") TON=1
fi
BV=()
[ -n "$S" ] || { say "REFUSED: run.env holds no serial: nothing was changed"; exit 3; }
[ "$(A 20 -s "$S" get-state | "$TR" -d '\r')" = device ] || { say "REFUSED: the Fold is not connected: nothing was changed"; exit 3; }
say "before-files: the 3 provider keys${TON:+ and the 2 TalkBack keys} read and on the allowlist"
# 2. TalkBack's two keys first (when recorded), then the three provider keys
if [ -n "$TON" ]; then WANT=("${TB[@]}"); restore_set "$TCMD" "${TK[@]}"; fi
WANT=("${PB[@]}"); restore_set "$SCMD" "${PK[@]}"
say "restore: $same of $total keys same as before"
[ "$same" -eq "$total" ] && exit 0
say "a key is still different: check it yourself (nothing more is changed here)"
exit 1
