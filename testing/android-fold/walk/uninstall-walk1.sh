#!/bin/bash -p
# uninstall-walk1.sh [YYYY-MM-DD]: the two test apps off the phone after the
# walk: `adb uninstall com.andvaripass.app.dev` and `adb uninstall org.example.filltarget` (exact package names), each
# checked by a count-only `pm list packages --user 0` read (grep -c -x on the phone: only numbers come back): both 0
# after. It never names your com.andvaripass.app in a write, and checks by count that it is listed exactly once
# before and after. It refuses (nothing uninstalled) unless the settings already read as the before-files (the same
# v: read as restore-walk1.sh's; so restore-walk1.sh runs first and the autofill setting is back before
# its service is removed) and your andvari is listed once. A package already gone is not uninstalled again:
# safe to run twice. Run it DIRECTLY (./uninstall-walk1.sh), after restore-walk1.sh and before
# adb is disconnected. Each line also goes into RESULT.md under "## Uninstall". Prints only fixed words and counts.
# Worst case about 6 minutes (get-state 20 s, two settings reads of 30 s, two package reads of 60 s, two uninstalls of
# 90 s): run it under a 450000 ms timeout.
# Exit: 0 both test apps gone and your andvari still listed once; 1 not confirmed (the line says which); 2
# usage, not run directly, no run folder for that day, a folder without the run record line, or a test setting outside
# the test tree; 3 refused, nothing uninstalled; 4 stopped: a read did not finish (run it again).
set -u
umask 077
case $- in *p*) ;; *) echo "error: run it directly (./uninstall-walk1.sh), so its -p shebang holds"; exit 2 ;; esac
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
USAGE="usage: uninstall-walk1.sh [YYYY-MM-DD] (the run folder's day; default today)"
[ $# -le 1 ] || { echo "$USAGE"; exit 2; }
DAY=${1:-$(/usr/bin/date +%F)}
[[ $DAY =~ ^20[0-9]{2}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])$ ]] || { echo "$USAGE"; exit 2; }
RUN=$BASE/run-$DAY
{ [ -d "$RUN" ] && [ ! -L "$RUN" ]; } || { echo "error: there is no run folder for that day"; exit 2; }
REC=$RUN/RESULT.md
{ [ ! -L "$REC" ] && [ "$("$SED" -n '1p' "$REC" 2>/dev/null)" = "$HEAD1" ]; } || { echo "error: that run folder has no run record: RESULT.md must be a plain file whose first line is # Fold walk: run record"; exit 2; }
say() {
  local l
  l="[uninstall $(/usr/bin/date +%H:%M:%S)] $*"
  printf '%s\n' "$l"
  printf -- '- %s\n' "$l" 2>/dev/null >> "$REC"
  return 0
}
printf '\n## Uninstall (uninstall-walk1.sh sha256 %s, %s)\n\n' "$("$SHA" 2>/dev/null < "$ME" | "$SED" -n -E 's/^([0-9a-f]{64})  -$/\1/p')" \
  "$(/usr/bin/date '+%Y-%m-%d %H:%M:%S %Z')" 2>/dev/null >> "$REC"
refuse() { say "REFUSED: $*"; exit 3; }
stop() { say "STOP: $*"; exit 4; }
A() { "$TO" -k 5 "$1" "$ADB" "${@:2}" </dev/null 2>/dev/null; }
P() {   # P <seconds> <phone command>: its output, \r stripped, only if the last line is walk1-end (then dropped)
  local o
  o=$(A "$1" -s "$S" shell "$2" | "$TR" -d '\r')
  [ "$(printf '%s\n' "$o" | "$TAIL" -n 1)" = walk1-end ] || return 1
  printf '%s\n' "$o" | "$SED" '$d'
}
VAL='^[A-Za-z0-9._/:$-]{0,1024}$'
VRE='^v:[A-Za-z0-9._/:$-]{0,1024}$'
SCMD='for k in autofill_service credential_service credential_service_primary; do if v=$(settings get secure $k); then printf "v:%s\n" "$v"; else echo walk1-fail; fi; done; echo walk1-end'
TCMD='for k in enabled_accessibility_services accessibility_enabled; do if v=$(settings get secure $k); then printf "v:%s\n" "$v"; else echo walk1-fail; fi; done; echo walk1-end'
PMC='if l=$(pm list packages --user 0 2>/dev/null); then for p in com.andvaripass.app.dev org.example.filltarget com.andvaripass.app; do printf "%s\n" "$l" | grep -c -x -F "package:$p"; done; printf "%s\n" "$l" | grep -c "^package:"; else echo walk1-fail; fi; echo walk1-end'
PK=(autofill_service credential_service credential_service_primary)
TK=(enabled_accessibility_services accessibility_enabled)
B1=$RUN/evidence/p0-settings-before.txt B2=$RUN/evidence/p0-talkback-before.txt
BV=() NV=() C=()
before() {   # as restore-walk1.sh: BV = the file's values in key order; 1 unless a plain file with exactly those keys
  local f=$1 i=0 k v lines=()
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
now() {   # as restore-walk1.sh: NV = the phone's values by the v: read that made the before-files
  local o l
  NV=()
  o=$(P 30 "$1") || return 1
  while IFS= read -r l; do [[ $l =~ $VRE ]] || return 1; NV+=("${l#v:}"); done < <(printf '%s\n' "$o")
  [ "${#NV[@]}" -eq "$2" ]
}
counts() {   # C = (andvari dev, fill target, your andvari, all packages) by the count-only read
  local o l
  C=()
  o=$(P 60 "$PMC") || return 1
  while IFS= read -r l; do [[ $l =~ ^[0-9]{1,6}$ ]] || return 1; C+=("$l"); done < <(printf '%s\n' "$o")
  [ "${#C[@]}" -eq 4 ] && [ "${C[3]}" -ge 1 ]
}
un() {   # un <package> <name> <count before>: adb uninstall of exactly that package, unless it is already gone
  if [ "$3" -eq 0 ]; then say "$2: not installed (already gone)"; return 0; fi
  A 90 -s "$S" uninstall "$1" >/dev/null
  say "$2: adb uninstall exit $?"
}

S=$("$SED" -n -E 's/^S=([A-Za-z0-9._:-]{1,64})$/\1/p' "$RUN/run.env" 2>/dev/null)
[[ $S =~ ^[A-Za-z0-9._:-]{1,64}$ ]] || S=""
before "$B1" "${PK[@]}" || refuse "evidence/p0-settings-before.txt is missing, a symlink or malformed: nothing was uninstalled"
PB=("${BV[@]}") TB=() TON=""
if [ -e "$B2" ] || [ -L "$B2" ]; then
  before "$B2" "${TK[@]}" || refuse "evidence/p0-talkback-before.txt is a symlink or malformed: nothing was uninstalled"
  TB=("${BV[@]}") TON=1
fi
[ -n "$S" ] || refuse "run.env holds no serial: nothing was uninstalled"
[ "$(A 20 -s "$S" get-state | "$TR" -d '\r')" = device ] || refuse "the Fold is not connected: nothing was uninstalled"
# 1. the gate: every recorded setting reads as before (restore-walk1.sh ran)
diff=0 n=3
now "$SCMD" 3 || stop "the settings read did not finish or is unparsable: nothing was uninstalled"
for i in 0 1 2; do [ "${NV[$i]}" = "${PB[$i]}" ] || diff=$((diff + 1)); done
if [ -n "$TON" ]; then
  n=5
  now "$TCMD" 2 || stop "the TalkBack settings read did not finish or is unparsable: nothing was uninstalled"
  for i in 0 1; do [ "${NV[$i]}" = "${TB[$i]}" ] || diff=$((diff + 1)); done
fi
[ "$diff" -eq 0 ] || refuse "$diff of $n settings are not back as before: run restore-walk1.sh first (nothing was uninstalled)"
say "settings: all $n recorded keys read as before (restore-walk1.sh ran)"
# 2. the count-only package read, the two uninstalls, the read again
counts || stop "the package read did not finish or is unparsable: nothing was uninstalled"
say "before: andvari dev ${C[0]}, the fill-target app ${C[1]}, your andvari ${C[2]} (of ${C[3]} packages)"
[ "${C[2]}" -eq 1 ] || refuse "your andvari is not listed exactly once: nothing was uninstalled (check the phone yourself)"
un com.andvaripass.app.dev "andvari dev" "${C[0]}"
un org.example.filltarget "the fill-target app" "${C[1]}"
counts || stop "the package read after the uninstalls did not finish or is unparsable"
say "after: andvari dev ${C[0]}, the fill-target app ${C[1]}, your andvari ${C[2]} (of ${C[3]} packages)"
bad=0
[ "${C[0]}" -eq 0 ] || { say "andvari dev: NOT gone"; bad=1; }
[ "${C[1]}" -eq 0 ] || { say "the fill-target app: NOT gone"; bad=1; }
[ "${C[2]}" -eq 1 ] || { say "your andvari: NOT listed once after the uninstalls: check the phone at once"; bad=1; }
[ "$bad" -eq 0 ] && say "both test apps are gone; your andvari is still installed (listed once)"
exit "$bad"
