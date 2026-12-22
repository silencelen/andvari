#!/bin/bash -p
# tb-side-check.sh [YYYY-MM-DD]: the side keys' check. Run it after restore-walk1.sh (in ../walk/), at the very end of
# the TalkBack step: ./tb-on.sh, the taps and tbread.sh, restore-walk1.sh, then this. It reads
# touch_exploration_enabled, accessibility_button_targets and accessibility_shortcut_target_service by the same raw
# read as tb-on.sh's (XCMD, judged line by line) and compares each with evidence/p0-a11y-side-before.txt, tb-on.sh's
# side before-file, printing per key ONLY "same", "differs" or "not comparable" (not comparable: the before-file holds
# the marker !not-comparable, or the value read now holds a carriage return, is off the allowlist, or its get failed;
# all 3 when the answer is not 3 lines). A difference is a NOTE for a person to check, never a write: this script
# writes no setting (no put, no delete) and changes nothing on the phone or in evidence/. Each line also goes into
# RESULT.md under "## TalkBack side check". Prints only key names, fixed words and counts: never a value or the
# serial. Run it DIRECTLY: ./tb-side-check.sh <the run date>.
# Worst case about 1 minute (get-state 20 s, the read 30 s, each killed 5 s later): run it under a 120000 ms timeout.
# Exit: 0 all 3 same; 1 a key differs or is not comparable (a NOTE line says which); 2 usage, not run directly,
# ANDVARI_FOLD_BASE not set, no run folder for that day, a folder without the run record line, or a test setting
# outside the test tree; 3 refused, nothing compared: the side before-file missing, a symlink or malformed, evidence/
# or run.env a symlink, no serial, or the Fold not connected; 4 stopped: the read did not finish (run it again).
set -u
umask 077
case $- in *p*) ;; *) echo "error: run it directly (./tb-side-check.sh), so its -p shebang holds"; exit 2 ;; esac
D=$(cd "$(/usr/bin/dirname "$0")" && pwd -P) || { echo "error"; exit 2; }
ME=$D/${0##*/}
cd / || { echo "error"; exit 2; }
ADB=/usr/bin/adb BASE=${ANDVARI_FOLD_BASE:-}
if [ -n "${WALK1_TB_TEST_ADB:-}" ]; then   # only the offline tests' copy, with that tree's fake
  case "$D" in */talkback/tests/work/tb/bin) ;; *) echo "error: test settings outside the test tree"; exit 2 ;; esac
  TT=${D%/work/tb/bin}
  [ "$WALK1_TB_TEST_ADB" = "$TT/fake-adb-tb.sh" ] || { echo "error: test settings outside the test tree"; exit 2; }
  ADB=$WALK1_TB_TEST_ADB BASE=${D%/bin}/base
fi
[ -n "$BASE" ] || { echo "error: ANDVARI_FOLD_BASE is not set (the folder that holds the run-YYYY-MM-DD folders)"; exit 2; }
TO=/usr/bin/timeout SED=/usr/bin/sed TR=/usr/bin/tr SHA=/usr/bin/sha256sum TAIL=/usr/bin/tail
HEAD1='# Fold walk: run record'
USAGE="usage: tb-side-check.sh [YYYY-MM-DD] (the run folder's day, from RESULT.md; default today)"
[ $# -le 1 ] || { echo "$USAGE"; exit 2; }
DAY=${1:-$(/usr/bin/date +%F)}
[[ $DAY =~ ^20[0-9]{2}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])$ ]] || { echo "$USAGE"; exit 2; }
RUN=$BASE/run-$DAY
{ [ -d "$RUN" ] && [ ! -L "$RUN" ]; } || { echo "error: there is no run folder for that day"; exit 2; }
REC=$RUN/RESULT.md
{ [ ! -L "$REC" ] && [ "$("$SED" -n '1p' "$REC" 2>/dev/null)" = "$HEAD1" ]; } || { echo "error: that run folder has no run record: RESULT.md must be a plain file whose first line is # Fold walk: run record"; exit 2; }
say() {
  local l
  l="[side-check $(/usr/bin/date +%H:%M:%S)] $*"
  printf '%s\n' "$l"
  printf -- '- %s\n' "$l" 2>/dev/null >> "$REC"
  return 0
}
sum() { "$SHA" 2>/dev/null < "$1" | "$SED" -n -E 's/^([0-9a-f]{64})  -$/\1/p'; }
printf '\n## TalkBack side check (tb-side-check.sh sha256 %s, %s)\n\n' "$(sum "$ME")" "$(/usr/bin/date '+%Y-%m-%d %H:%M:%S %Z')" 2>/dev/null >> "$REC"
A() { "$TO" -k 5 "$1" "$ADB" "${@:2}" </dev/null 2>/dev/null; }
PX() {   # PX <seconds> <phone command>: the raw answer, nothing deleted; 1 unless its last line is walk1-end (a carriage
  local o   # return after it allowed); the lines before it are judged one by one by side()
  o=$(A "$1" -s "$S" shell "$2")
  case $(printf '%s\n' "$o" | "$TAIL" -n 1) in walk1-end|walk1-end$'\r') ;; *) return 1 ;; esac
  printf '%s\n' "$o" | "$SED" '$d'
}
VAL='^[A-Za-z0-9._/:$-]{0,1024}$'
VRE='^v:[A-Za-z0-9._/:$-]{0,1024}$'
# tb-on.sh's side read, unchanged
XCMD='for k in touch_exploration_enabled accessibility_button_targets accessibility_shortcut_target_service; do if v=$(settings get secure $k); then printf "v:%s\n" "$v"; else echo walk1-fail; fi; done; echo walk1-end'
SK=(touch_exploration_enabled accessibility_button_targets accessibility_shortcut_target_service)
NC='!not-comparable'
BV=() SV=() WB=()
sideform() {   # sideform <file>: BV = its 3 values in key order; 1 unless a plain file (no symlink) holding exactly the
  local f=$1 i=0 k v lines=()   # 3 side keys, in order, each value on the allowlist or exactly the marker
  BV=()
  { [ ! -L "$f" ] && [ -f "$f" ]; } || return 1
  mapfile -t lines < "$f" 2>/dev/null || return 1
  [ "${#lines[@]}" -eq 3 ] || return 1
  for k in "${SK[@]}"; do
    case ${lines[$i]} in "$k="*) ;; *) return 1 ;; esac
    v=${lines[$i]#"$k="}
    { [ "$v" = "$NC" ] || [[ $v =~ $VAL ]]; } || return 1
    BV+=("$v")
    i=$((i + 1))
  done
}
side() {   # SV = the 3 side keys by XCMD, raw, line by line: a value on the allowlist, else the marker (a carriage return,
  local o l c=()   # a failed get, an odd line; all 3 when the answer is not 3 lines); 2 if the read did not finish
  SV=()
  o=$(PX 30 "$XCMD") || return 2
  mapfile -t c < <(printf '%s\n' "$o")
  o=""
  if [ "${#c[@]}" -ne 3 ]; then c=(); SV=("$NC" "$NC" "$NC"); return 0; fi
  for l in "${c[@]}"; do
    case $l in *$'\r'*) SV+=("$NC"); continue ;; esac
    if [[ $l =~ $VRE ]]; then SV+=("${l#v:}"); else SV+=("$NC"); fi
  done
  c=() l=""
}
refuse() { say "REFUSED: $*: nothing was compared"; exit 3; }

S=""
[ -L "$RUN/run.env" ] || S=$("$SED" -n -E 's/^S=([A-Za-z0-9._:-]{1,64})$/\1/p' "$RUN/run.env" 2>/dev/null)
[[ $S =~ ^[A-Za-z0-9._:-]{1,64}$ ]] || S=""
EV=$RUN/evidence B3=$RUN/evidence/p0-a11y-side-before.txt
{ [ -d "$EV" ] && [ ! -L "$EV" ]; } || refuse "evidence/ is missing or a symlink"
sideform "$B3" || refuse "evidence/p0-a11y-side-before.txt is missing, a symlink or malformed"
WB=("${BV[@]}") BV=()
[ -n "$S" ] || refuse "run.env is a symlink or holds no serial"
[ "$(A 20 -s "$S" get-state | "$TR" -d '\r')" = device ] || refuse "the Fold is not connected"
say "side before-file: evidence/p0-a11y-side-before.txt read (3 keys); the Fold connected"
side || { WB=(); say "STOP: the side keys read did not finish: nothing was compared (run it again)"; exit 4; }
ns=0 nd=0 nn=0 i=0
for k in "${SK[@]}"; do
  if [ "${WB[$i]}" = "$NC" ] || [ "${SV[$i]}" = "$NC" ]; then say "$k: not comparable"; nn=$((nn + 1))
  elif [ "${WB[$i]}" = "${SV[$i]}" ]; then say "$k: same"; ns=$((ns + 1))
  else say "$k: differs"; nd=$((nd + 1)); fi
  i=$((i + 1))
done
WB=() SV=()
say "side check: $ns same, $nd differ, $nn not comparable (of 3)"
[ "$nd" -eq 0 ] || say "NOTE: a side key differs from before TalkBack: check it yourself; nothing is put back here"
[ "$nn" -eq 0 ] || say "NOTE: a side key is not comparable: check it yourself; nothing is put back here"
[ $((nd + nn)) -eq 0 ] && exit 0
exit 1
