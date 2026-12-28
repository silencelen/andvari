#!/bin/bash -p
# tb-aside.sh [YYYY-MM-DD]: only for a retry of tb-on.sh. It moves evidence/p0-talkback-before.txt aside to
# evidence/p0-talkback-before.txt.aside-<stamp> (mv -n -T inside evidence/: never deleted, never overwritten), and
# before it evidence/p0-a11y-side-before.txt the same way when that file is there (the before-file restore needs goes
# last), ONLY when BOTH hold:
#  1. RESULT.md proves that tb-on.sh ended with no key changed. The run that counts is the last "## TalkBack on"
#     section holding step 1's line "run folder: no TalkBack or side before-file yet; ..." (a run refused at step 1
#     writes no before-file, so its section is skipped). The proving line is that run's last line "ended: no key was
#     changed (no write was sent)"; that run must also hold "before-file: evidence/p0-talkback-before.txt written
#     whole ..." and neither a write line ("<key>: put (exit", "ended: a write was sent") nor a stop for a key that changed between reads
#     ("STOP: a TalkBack key changed since the first read", or any "STOP: the second TalkBack keys read ..."). REFUSED
#     when the proving line is absent, and for each of the others.
#  2. a fresh read of the two keys (tb-on.sh's raw read: a carriage return refused) equals the before-file exactly.
# Otherwise REFUSED, nothing moved, with the fixed next step: after a write, restore-walk1.sh (in ../walk/) runs;
# after a stop for a key that changed between reads or differing reads, no restore by habit: stop and check it yourself; with no proof, stop and
# check it yourself. It changes nothing on the phone and deletes nothing. Both stamped names are checked free first; a
# name that appears meanwhile is kept by mv -n (the move is then refused, or STOPS when the side before-file has
# already moved). Each line also goes into RESULT.md under "## TalkBack aside". Prints only fixed words and the stamp:
# never a value or the serial. Run it DIRECTLY: ./tb-aside.sh <the run date>. Worst case about 1 minute (get-state
# 20 s, the read 30 s, each killed 5 s later): run it under a 120000 ms timeout.
# Exit: 0 moved aside (a retry of tb-on.sh may run); 2 usage, not run directly, ANDVARI_FOLD_BASE not set, no run
# folder for that day, a folder without the run record line, or a test setting outside the test tree; 3 refused,
# nothing moved; 4 stopped: the read did not finish (nothing moved), or the side before-file was moved and the
# before-file was not (run it again).
set -u
umask 077
case $- in *p*) ;; *) echo "error: run it directly (./tb-aside.sh), so its -p shebang holds"; exit 2 ;; esac
D=$(cd "$(/usr/bin/dirname "$0")" && pwd -P) || { echo "error"; exit 2; }
ME=$D/${0##*/}
cd / || { echo "error"; exit 2; }
ADB=/usr/bin/adb BASE=${ANDVARI_FOLD_BASE:-}
STAMP=$(/usr/bin/date +%Y%m%d-%H%M%S)
if [ -n "${WALK1_TB_TEST_ADB:-}${WALK1_TB_TEST_STAMP:-}" ]; then   # only the offline tests' copy, with that tree's fake
  case "$D" in */talkback/tests/work/tb/bin) ;; *) echo "error: test settings outside the test tree"; exit 2 ;; esac
  TT=${D%/work/tb/bin}
  [ "${WALK1_TB_TEST_ADB:-}" = "$TT/fake-adb-tb.sh" ] || { echo "error: test settings outside the test tree"; exit 2; }
  if [ -n "${WALK1_TB_TEST_STAMP:-}" ]; then
    [[ $WALK1_TB_TEST_STAMP =~ ^[0-9]{8}-[0-9]{6}$ ]] || { echo "error: test settings outside the test tree"; exit 2; }
    STAMP=$WALK1_TB_TEST_STAMP
  fi
  ADB=$WALK1_TB_TEST_ADB BASE=${D%/bin}/base
fi
[ -n "$BASE" ] || { echo "error: ANDVARI_FOLD_BASE is not set (the folder that holds the run-YYYY-MM-DD folders)"; exit 2; }
[[ $STAMP =~ ^[0-9]{8}-[0-9]{6}$ ]] || { echo "error"; exit 2; }
TO=/usr/bin/timeout SED=/usr/bin/sed TR=/usr/bin/tr SHA=/usr/bin/sha256sum TAIL=/usr/bin/tail
HEAD1='# Fold walk: run record'
USAGE="usage: tb-aside.sh [YYYY-MM-DD] (the run folder's day, from RESULT.md; default today)"
[ $# -le 1 ] || { echo "$USAGE"; exit 2; }
DAY=${1:-$(/usr/bin/date +%F)}
[[ $DAY =~ ^20[0-9]{2}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])$ ]] || { echo "$USAGE"; exit 2; }
RUN=$BASE/run-$DAY
{ [ -d "$RUN" ] && [ ! -L "$RUN" ]; } || { echo "error: there is no run folder for that day"; exit 2; }
REC=$RUN/RESULT.md
{ [ ! -L "$REC" ] && [ "$("$SED" -n '1p' "$REC" 2>/dev/null)" = "$HEAD1" ]; } || { echo "error: that run folder has no run record: RESULT.md must be a plain file whose first line is # Fold walk: run record"; exit 2; }
say() {
  local l
  l="[aside $(/usr/bin/date +%H:%M:%S)] $*"
  printf '%s\n' "$l"
  printf -- '- %s\n' "$l" 2>/dev/null >> "$REC"
  return 0
}
sum() { "$SHA" 2>/dev/null < "$1" | "$SED" -n -E 's/^([0-9a-f]{64})  -$/\1/p'; }
printf '\n## TalkBack aside (tb-aside.sh sha256 %s, %s)\n\n' "$(sum "$ME")" "$(/usr/bin/date '+%Y-%m-%d %H:%M:%S %Z')" 2>/dev/null >> "$REC"
A() { "$TO" -k 5 "$1" "$ADB" "${@:2}" </dev/null 2>/dev/null; }
PR() {   # PR <seconds> <phone command>: tb-on.sh's raw read: 3 if the raw answer holds a carriage return, 1 unless its
  local o   # last line is walk1-end (then dropped)
  o=$(A "$1" -s "$S" shell "$2")
  case $o in *$'\r'*) return 3 ;; esac
  [ "$(printf '%s\n' "$o" | "$TAIL" -n 1)" = walk1-end ] || return 1
  printf '%s\n' "$o" | "$SED" '$d'
}
VAL='^[A-Za-z0-9._/:$-]{0,1024}$'
VRE='^v:[A-Za-z0-9._/:$-]{0,1024}$'
# restore-walk1.sh's read of the two TalkBack keys, unchanged (the before-files' form)
TCMD='for k in enabled_accessibility_services accessibility_enabled; do if v=$(settings get secure $k); then printf "v:%s\n" "$v"; else echo walk1-fail; fi; done; echo walk1-end'
TK=(enabled_accessibility_services accessibility_enabled)
BV=() NV=() WB=()
before() {   # restore-walk1.sh's before(), unchanged: BV = its values in key order; 1 unless a plain file (no symlink) holding exactly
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
refuse() { say "REFUSED: $*: nothing was moved"; exit 3; }
EV=$RUN/evidence B2=$RUN/evidence/p0-talkback-before.txt B3=$RUN/evidence/p0-a11y-side-before.txt
D2=$B2.aside-$STAMP D3=$B3.aside-$STAMP

# 1. the files: no symlink, the before-file in restore's form, the side before-file a plain file if there, both
#    stamped names free
S=""
[ -L "$RUN/run.env" ] || S=$("$SED" -n -E 's/^S=([A-Za-z0-9._:-]{1,64})$/\1/p' "$RUN/run.env" 2>/dev/null)
[[ $S =~ ^[A-Za-z0-9._:-]{1,64}$ ]] || S=""
{ [ -d "$EV" ] && [ ! -L "$EV" ]; } || refuse "evidence/ is missing or a symlink"
before "$B2" "${TK[@]}" || refuse "evidence/p0-talkback-before.txt is missing, a symlink or malformed"
WB=("${BV[@]}") BV=()
HAS3=""
if [ -e "$B3" ] || [ -L "$B3" ]; then
  { [ -f "$B3" ] && [ ! -L "$B3" ]; } || refuse "evidence/p0-a11y-side-before.txt is a symlink or not a plain file"
  HAS3=1
fi
for x in "$D2" "$D3"; do
  if [ -e "$x" ] || [ -L "$x" ]; then refuse "the stamped name evidence/${x##*/} already exists: nothing is overwritten"; fi
done

# 2. the proof in RESULT.md: the last TalkBack on run past its step 1 wrote the before-file and ended with no key changed
P0='^- \[tb-on [0-9]{2}:[0-9]{2}:[0-9]{2}\] run folder: no TalkBack or side before-file yet; '
P1='^- \[tb-on [0-9]{2}:[0-9]{2}:[0-9]{2}\] before-file: evidence/p0-talkback-before\.txt written whole '
P2='^- \[tb-on [0-9]{2}:[0-9]{2}:[0-9]{2}\] ended: no key was changed \(no write was sent\)$'
P3='^- \[tb-on [0-9]{2}:[0-9]{2}:[0-9]{2}\] ((enabled_accessibility_services|accessibility_enabled): put \(exit |ended: a write was sent$)'
P4='^- \[tb-on [0-9]{2}:[0-9]{2}:[0-9]{2}\] STOP: (a TalkBack key changed since the first read|the second TalkBack keys read )'
ins=0 h0=0 h1=0 h2=0 h3=0 h4=0 W=0 R1=0 R2=0 R3=0 R4=0
sect() {   # a section ends: it counts when it is a TalkBack on section past step 1; the last such one wins
  if [ "$ins" -eq 1 ] && [ "$h0" -eq 1 ]; then W=1 R1=$h1 R2=$h2 R3=$h3 R4=$h4; fi
  ins=0 h0=0 h1=0 h2=0 h3=0 h4=0
}
while IFS= read -r l; do
  case $l in "## "*) sect; case $l in "## TalkBack on ("*) ins=1 ;; esac; continue ;; esac
  [ "$ins" -eq 1 ] || continue
  if [[ $l =~ $P0 ]]; then h0=1; fi
  if [[ $l =~ $P1 ]]; then h1=1; fi
  if [[ $l =~ $P2 ]]; then h2=1; fi
  if [[ $l =~ $P3 ]]; then h3=1; fi
  if [[ $l =~ $P4 ]]; then h4=1; fi
done < "$REC"
sect
[ "$W" -eq 1 ] || refuse "no TalkBack on run in RESULT.md got past its first step: whether this before-file is tb-on.sh's is unknown: stop and check it yourself"
[ "$R3" -eq 0 ] || refuse "the last TalkBack on run sent a write: ./restore-walk1.sh $DAY runs (it puts both keys back); decide yourself whether to retry"
[ "$R4" -eq 0 ] || refuse "the last TalkBack on run stopped because a TalkBack key changed between its reads: no restore by habit; stop and check it yourself"
[ "$R1" -eq 1 ] || refuse "the last TalkBack on run has no line 'before-file: evidence/p0-talkback-before.txt written whole': whether this before-file is that run's is unknown: stop and check it yourself"
[ "$R2" -eq 1 ] || refuse "the last TalkBack on run has no line 'ended: no key was changed (no write was sent)': whether a write was sent is unknown: stop and check it yourself"
say "the proof: the last TalkBack on run past its first step wrote the before-file and ended with its line 'ended: no key was changed (no write was sent)'; it holds no write line and no stop for a key that changed between reads"

# 3. a fresh read of the two keys by tb-on.sh's raw read: it must equal the before-file exactly
[ -n "$S" ] || refuse "run.env is a symlink or holds no serial"
[ "$(A 20 -s "$S" get-state | "$TR" -d '\r')" = device ] || refuse "the Fold is not connected"
o=$(PR 30 "$TCMD"); r=$?
if [ "$r" -eq 1 ]; then say "STOP: the fresh read did not finish: nothing was moved (run it again)"; exit 4; fi
[ "$r" -eq 0 ] || refuse "the fresh read holds a carriage return: no restore by habit; stop and check it yourself"
NV=()
while IFS= read -r l; do [[ $l =~ $VRE ]] || { NV=(); break; }; NV+=("${l#v:}"); done < <(printf '%s\n' "$o")
o="" l=""
[ "${#NV[@]}" -eq 2 ] || refuse "the fresh read is unparsable or a value is off the allowlist: no restore by habit; stop and check it yourself"
{ [ "${NV[0]}" = "${WB[0]}" ] && [ "${NV[1]}" = "${WB[1]}" ]; } \
  || { NV=(); refuse "the fresh read differs from the before-file: no restore by habit; stop and check it yourself"; }
NV=()
say "fresh read: both TalkBack keys equal the before-file exactly"

# 4. the moves: the side before-file first (when there), then the before-file; mv -n -T, each checked in its new place
if [ -n "$HAS3" ]; then
  /usr/bin/mv -n -T -- "$B3" "$D3" 2>/dev/null
  { [ ! -e "$B3" ] && [ ! -L "$B3" ] && [ -f "$D3" ] && [ ! -L "$D3" ]; } || refuse "evidence/p0-a11y-side-before.txt could not be moved aside (nothing is overwritten)"
  say "moved aside: evidence/p0-a11y-side-before.txt to evidence/${D3##*/}"
fi
/usr/bin/mv -n -T -- "$B2" "$D2" 2>/dev/null
if [ -e "$B2" ] || [ -L "$B2" ] || ! before "$D2" "${TK[@]}" || [ "${BV[0]}" != "${WB[0]}" ] || [ "${BV[1]}" != "${WB[1]}" ]; then
  BV=() WB=()
  if [ -n "$HAS3" ]; then say "STOP: the side before-file was moved aside but evidence/p0-talkback-before.txt was not: run ./tb-aside.sh $DAY again"; exit 4; fi
  refuse "evidence/p0-talkback-before.txt could not be moved aside (nothing is overwritten)"
fi
BV=() WB=()
say "moved aside: evidence/p0-talkback-before.txt to evidence/${D2##*/}"
say "a retry of ./tb-on.sh $DAY may run"
exit 0
