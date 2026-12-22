#!/bin/bash -p
# tb-on.sh [YYYY-MM-DD]: the TalkBack-on step of the Fold walk. It runs at the walk's last step, on the dev app's lock
# screen reached with TalkBack OFF. The order: ./tb-on.sh, then the taps and tbread.sh, then restore-walk1.sh
# (TalkBack's two keys first, then the provider keys), then ./tb-side-check.sh (the side keys against their
# before-file: notes only). ./tb-aside.sh is only for a retry. restore-walk1.sh is in ../walk/.
# The before-file evidence/p0-talkback-before.txt is written WHOLE before either key changes; the 3 side keys are read
# before the first write and kept WHOLE in their OWN before-file. In order, each step checked:
#  1. the run folder as restore-walk1.sh finds it ($ANDVARI_FOLD_BASE/run-<day>, its RESULT.md starting with the run record line,
#     S from run.env). REFUSED, nothing written or changed: evidence/p0-talkback-before.txt or
#     evidence/p0-a11y-side-before.txt already there (a before-file is never overwritten); the run folder, RESULT.md,
#     run.env, evidence/ or a before-file a symlink; run.env with no serial; evidence/p0-settings-before.txt failing
#     restore-walk1.sh's own form check (restore must be able to run); the Fold not connected. A leftover temp (either
#     before-file's .new: a run cut before its rename, no key changed after it) is removed by its literal path; a
#     symlink or a folder there is refused.
#  2. reads enabled_accessibility_services and accessibility_enabled by restore-walk1.sh's TCMD (the before-files'
#     form) and keeps the RAW answer: one holding a carriage return is REFUSED (adb shell without a terminal never
#     sends one; nothing is deleted from it); each value must be on restore's allowlist ^[A-Za-z0-9._/:$-]{0,1024}$;
#     else REFUSED, nothing written. Then the 3 side keys (touch_exploration_enabled, accessibility_button_targets,
#     accessibility_shortcut_target_service) by the same raw read, judged line by line: a value holding a carriage
#     return, off the allowlist or whose get failed (all 3 when the answer is not 3 lines) is kept ONLY as the marker
#     !not-comparable ("!" is outside the allowlist, so it never equals a value); that value is never printed or kept
#     anywhere, and it does not block the walk. A side read that does not finish STOPS, nothing written.
#  3. writes the before-file WHOLE in restore-walk1.sh's form (enabled_accessibility_services=<v>, then
#     accessibility_enabled=<v>; mode 0600): the temp <before-file>.new (made only if absent), read back by restore's
#     own form check and byte for byte, synced to disk (/usr/bin/sync), renamed into place (mv -n -T: never over a
#     file), read back again, then the before-file and evidence/ synced. Then the side before-file
#     evidence/p0-a11y-side-before.txt the same way (3 lines <key>=<value or marker>, mode 0600): never into
#     p0-talkback-before.txt, whose form restore pins. All of it BEFORE any change. A failure before a rename refuses;
#     after it (the file missing or someone else's, a failed sync) it STOPS; no key changed either way.
#  4. REFUSED, nothing changed on the phone, if enabled_accessibility_services was neither null nor empty: another
#     accessibility service is on, and TalkBack is not added beside the user's own services; the person running the walk decides that.
#  5. TalkBack by count only, among SYSTEM packages (a sideloaded APK of that name cannot pass): `pm list packages -s
#     --user 0` held on the phone and counted there by exact line for each of the 2 known packages (Samsung's
#     com.samsung.android.accessibility.talkback, Google's com.google.android.marvin.talkback); each count 0 or 1,
#     not both 0: one there, that one; both there, Samsung's, the phone's own. The chosen one's service is then the
#     one the phone LISTS, never a guess: `cmd package query-services --user 0 --components -a
#     android.accessibilityservice.AccessibilityService` held on the phone; back come only n:<its non-empty lines> and
#     the lines that begin with the chosen package's fixed prefix <pkg>/ (its dots literal; the list's other lines stay
#     on the phone), read raw by PR: an answer holding a carriage return is REFUSED, never deleted (as step 2's reads).
#     Every such line must match ^<pkg>/[A-Za-z0-9_.$]+$ (the full form, or the short form <pkg>/.Class that
#     --components may print) and restore's allowlist, and there must be exactly 1: that line, exactly as listed,
#     never rewritten or expanded, is the component, printed as the read-back. Otherwise REFUSED (counts only: the
#     package's lines and n), nothing changed on the phone.
#  6. just before the first write, both keys read AGAIN by the same raw read: both must still equal the first read
#     (the before-file's values), else STOP, nothing changed on the phone. Then `settings put secure
#     enabled_accessibility_services <that component>` and `settings put secure accessibility_enabled 1`; both read
#     back by TCMD: "same as asked: yes/no" per key, never a value.
#  7. the reminder: nothing is typed while TalkBack is on; restore-walk1.sh turns it off.
#  8. from step 3 on, every exit leaves the before-file in place and says so: restore-walk1.sh can always run from it.
#     Its last line is then "ended: no key was changed (no write was sent)" or "ended: a write was sent": the line
#     tb-aside.sh reads before a retry.
# Prints only fixed words, counts and the run date: never a value, a component (but step 5's one listed TalkBack
# component, a system name printed as the read-back), a package list or the serial. Each line also goes into
# RESULT.md under "## TalkBack on". Run it DIRECTLY: ./tb-on.sh <the run date from RESULT.md>.
# Worst case about 8.5 minutes (get-state 20 s; the keys read 30 s twice and the side read 30 s; the package and the
# service reads 60 s each; two writes and the read-back 30 s each; four syncs 30 s each; every one killed 5 s later:
# 505 s): run it under a 560000 ms timeout.
# Exit: 0 TalkBack on, both keys same as asked; 1 a key not as asked after the writes (run restore-walk1.sh now);
# 2 usage, not run directly, ANDVARI_FOLD_BASE not set, no run folder for that day, a folder without the run record
# line, or a test setting outside the test tree; 3 refused, nothing changed on the phone (the line says whether the
# before-file was written); 4 stopped: a phone read or write did not finish, the second read did not match the first,
# or a before-file was missing or someone else's after its rename or could not be synced (the last lines say what
# next).
set -u
umask 077
case $- in *p*) ;; *) echo "error: run it directly (./tb-on.sh), so its -p shebang holds"; exit 2 ;; esac
D=$(cd "$(/usr/bin/dirname "$0")" && pwd -P) || { echo "error"; exit 2; }
ME=$D/${0##*/}
cd / || { echo "error"; exit 2; }
ADB=/usr/bin/adb SYNC=/usr/bin/sync BASE=${ANDVARI_FOLD_BASE:-}
if [ -n "${WALK1_TB_TEST_ADB:-}${WALK1_TB_TEST_SYNC:-}" ]; then   # only the offline tests' copy, with that tree's fakes
  case "$D" in */talkback/tests/work/tb/bin) ;; *) echo "error: test settings outside the test tree"; exit 2 ;; esac
  TT=${D%/work/tb/bin}
  [ "${WALK1_TB_TEST_ADB:-}" = "$TT/fake-adb-tb.sh" ] || { echo "error: test settings outside the test tree"; exit 2; }
  case ${WALK1_TB_TEST_SYNC:-} in "") ;; "$TT/fake-sync-tb.sh") SYNC=$WALK1_TB_TEST_SYNC ;; *) echo "error: test settings outside the test tree"; exit 2 ;; esac
  ADB=$WALK1_TB_TEST_ADB BASE=${D%/bin}/base
fi
[ -n "$BASE" ] || { echo "error: ANDVARI_FOLD_BASE is not set (the folder that holds the run-YYYY-MM-DD folders)"; exit 2; }
TO=/usr/bin/timeout SED=/usr/bin/sed TR=/usr/bin/tr SHA=/usr/bin/sha256sum TAIL=/usr/bin/tail STAT=/usr/bin/stat
HEAD1='# Fold walk: run record'
USAGE="usage: tb-on.sh [YYYY-MM-DD] (the run folder's day, from RESULT.md; default today)"
[ $# -le 1 ] || { echo "$USAGE"; exit 2; }
DAY=${1:-$(/usr/bin/date +%F)}
[[ $DAY =~ ^20[0-9]{2}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])$ ]] || { echo "$USAGE"; exit 2; }
RUN=$BASE/run-$DAY
{ [ -d "$RUN" ] && [ ! -L "$RUN" ]; } || { echo "error: there is no run folder for that day"; exit 2; }
REC=$RUN/RESULT.md
{ [ ! -L "$REC" ] && [ "$("$SED" -n '1p' "$REC" 2>/dev/null)" = "$HEAD1" ]; } || { echo "error: that run folder has no run record: RESULT.md must be a plain file whose first line is # Fold walk: run record"; exit 2; }
say() {
  local l
  l="[tb-on $(/usr/bin/date +%H:%M:%S)] $*"
  printf '%s\n' "$l"
  printf -- '- %s\n' "$l" 2>/dev/null >> "$REC"
  return 0
}
sum() { "$SHA" 2>/dev/null < "$1" | "$SED" -n -E 's/^([0-9a-f]{64})  -$/\1/p'; }
printf '\n## TalkBack on (tb-on.sh sha256 %s, %s)\n\n' "$(sum "$ME")" "$(/usr/bin/date '+%Y-%m-%d %H:%M:%S %Z')" 2>/dev/null >> "$REC"
A() { "$TO" -k 5 "$1" "$ADB" "${@:2}" </dev/null 2>/dev/null; }
P() {   # P <seconds> <phone command>: its output, \r stripped, only if the last line is walk1-end (then dropped)
  local o
  o=$(A "$1" -s "$S" shell "$2" | "$TR" -d '\r')
  [ "$(printf '%s\n' "$o" | "$TAIL" -n 1)" = walk1-end ] || return 1
  printf '%s\n' "$o" | "$SED" '$d'
}
PR() {   # PR <seconds> <phone command>: as P, but nothing is deleted: 3 if the raw answer holds a carriage return (adb
  local o   # shell without a terminal never sends one), 1 unless its last line is walk1-end (then dropped)
  o=$(A "$1" -s "$S" shell "$2")
  case $o in *$'\r'*) return 3 ;; esac
  [ "$(printf '%s\n' "$o" | "$TAIL" -n 1)" = walk1-end ] || return 1
  printf '%s\n' "$o" | "$SED" '$d'
}
PX() {   # PX <seconds> <phone command>: the raw answer, nothing deleted; 1 unless its last line is walk1-end (a carriage
  local o   # return after it allowed); the lines before it are judged one by one by side()
  o=$(A "$1" -s "$S" shell "$2")
  case $(printf '%s\n' "$o" | "$TAIL" -n 1) in walk1-end|walk1-end$'\r') ;; *) return 1 ;; esac
  printf '%s\n' "$o" | "$SED" '$d'
}
VAL='^[A-Za-z0-9._/:$-]{0,1024}$'
VRE='^v:[A-Za-z0-9._/:$-]{0,1024}$'
# restore-walk1.sh's read of the two TalkBack keys, unchanged (the before-files' form)
TCMD='for k in enabled_accessibility_services accessibility_enabled; do if v=$(settings get secure $k); then printf "v:%s\n" "$v"; else echo walk1-fail; fi; done; echo walk1-end'
PK=(autofill_service credential_service credential_service_primary)
TK=(enabled_accessibility_services accessibility_enabled)
# the side keys' read: TCMD's form for the 3 side keys (tb-side-check.sh runs the same line)
XCMD='for k in touch_exploration_enabled accessibility_button_targets accessibility_shortcut_target_service; do if v=$(settings get secure $k); then printf "v:%s\n" "$v"; else echo walk1-fail; fi; done; echo walk1-end'
SK=(touch_exploration_enabled accessibility_button_targets accessibility_shortcut_target_service)
NC='!not-comparable'
# step 5: the SYSTEM package list stays on the phone; one count per known package comes back (Samsung's, then Google's)
PKCMD='if p=$(pm list packages -s --user 0 2>/dev/null); then for n in com.samsung.android.accessibility.talkback com.google.android.marvin.talkback; do printf "c:%s\n" "$(printf "%s\n" "$p" | grep -c -x -F "package:$n")"; done; else echo walk1-fail; fi; echo walk1-end'
SAMP=com.samsung.android.accessibility.talkback GOOP=com.google.android.marvin.talkback
EV=$RUN/evidence
B1=$EV/p0-settings-before.txt B2=$EV/p0-talkback-before.txt TMP=$EV/p0-talkback-before.txt.new
B3=$EV/p0-a11y-side-before.txt TMP3=$EV/p0-a11y-side-before.txt.new
BV=() NV=() SV=() FILE="" TON="" e1="" e2="" want="" want3="" COMP="" PKG="" WHO="" QCMD="" CRE="" WHY=""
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
now() {   # now raw|plain: NV = the two TalkBack keys by TCMD (raw: by PR; plain: by P); 2 if the read did not finish,
  local o l rc   # 3 if the raw answer holds a carriage return, 1 unless exactly 2 allowlisted lines
  NV=()
  if [ "$1" = raw ]; then o=$(PR 30 "$TCMD"); rc=$?; else o=$(P 30 "$TCMD"); rc=$?; fi
  [ "$rc" -eq 3 ] && return 3
  [ "$rc" -eq 0 ] || return 2
  while IFS= read -r l; do [[ $l =~ $VRE ]] || { NV=(); return 1; }; NV+=("${l#v:}"); done < <(printf '%s\n' "$o")
  [ "${#NV[@]}" -eq 2 ] || { NV=(); return 1; }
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
written() {   # written <file>: restore's form, the two values as read, mode 600, and byte for byte as written
  before "$1" "${TK[@]}" || return 1
  { [ "${BV[0]}" = "$e1" ] && [ "${BV[1]}" = "$e2" ]; } || { BV=(); return 1; }
  BV=()
  [ "$("$STAT" -c %a "$1" 2>/dev/null)" = 600 ] && [ "$(sum "$1")" = "$want" ]
}
written3() {   # written3 <file>: the side form, the 3 values as kept, mode 600, and byte for byte as written
  sideform "$1" || return 1
  { [ "${BV[0]}" = "${SV[0]}" ] && [ "${BV[1]}" = "${SV[1]}" ] && [ "${BV[2]}" = "${SV[2]}" ]; } || { BV=(); return 1; }
  BV=()
  [ "$("$STAT" -c %a "$1" 2>/dev/null)" = 600 ] && [ "$(sum "$1")" = "$want3" ]
}
untmp() { if [ -f "$TMP" ] && [ ! -L "$TMP" ]; then /usr/bin/rm -f -- "$TMP" 2>/dev/null; fi; return 0; }
untmp3() { if [ -f "$TMP3" ] && [ ! -L "$TMP3" ]; then /usr/bin/rm -f -- "$TMP3" 2>/dev/null; fi; return 0; }
ended() {   # the run's last line once the before-file is in place: the line tb-aside.sh reads before a retry
  if [ -n "$TON" ]; then say "ended: a write was sent"
  elif [ -n "$FILE" ]; then say "ended: no key was changed (no write was sent)"; fi
  return 0
}
endnote() {   # steps 7 and 8: on every exit once a write was sent, and once the before-file is in place
  if [ -n "$TON" ]; then say "REMINDER: nothing is typed while TalkBack is on; TalkBack goes off by ./restore-walk1.sh $DAY"; fi
  if [ -n "$FILE" ]; then say "the before-file evidence/p0-talkback-before.txt stays: ./restore-walk1.sh $DAY can always run from it (TalkBack's 2 keys first)"; fi
  ended
}
refuse() {
  if [ -n "$FILE" ]; then say "REFUSED: $*: nothing was changed on the phone"; else say "REFUSED: $*: nothing was written or changed"; fi
  endnote
  exit 3
}
stop() {
  if [ -n "$TON" ]; then say "STOP: $*: TalkBack may be on: run ./restore-walk1.sh $DAY now"
  elif [ -n "$FILE" ]; then say "STOP: $*: nothing was changed on the phone"
  else say "STOP: $*: nothing was written or changed (run it again)"; fi
  endnote
  exit 4
}
cls() { case $1 in null) printf 'null' ;; "") printf 'empty' ;; *) printf 'a value' ;; esac; }
cls3() { case $1 in "$NC") printf 'not comparable' ;; null) printf 'null' ;; "") printf 'empty' ;; *) printf 'a value' ;; esac; }
put() {   # put <key> <value>: one settings write on the phone; its exit is printed (the read-back decides)
  local o
  o=$(P 30 "settings put secure $1 '$2' >/dev/null 2>&1; echo rc:\$?; echo walk1-end") || stop "$1: the write did not finish"
  [[ $o =~ ^rc:([0-9]{1,3})$ ]] || stop "$1: the write gave no exit"
  say "$1: put (exit ${BASH_REMATCH[1]})"
}

# 1. the run folder: run.env's serial, evidence/, no before-file yet, restore's provider file, the two temps
S=""
[ -L "$RUN/run.env" ] || S=$("$SED" -n -E 's/^S=([A-Za-z0-9._:-]{1,64})$/\1/p' "$RUN/run.env" 2>/dev/null)
[[ $S =~ ^[A-Za-z0-9._:-]{1,64}$ ]] || S=""
{ [ -d "$EV" ] && [ ! -L "$EV" ]; } || refuse "evidence/ is missing or a symlink"
if [ -e "$B2" ] || [ -L "$B2" ]; then refuse "evidence/p0-talkback-before.txt already exists or is a symlink: a before-file is never overwritten"; fi
if [ -e "$B3" ] || [ -L "$B3" ]; then refuse "evidence/p0-a11y-side-before.txt already exists or is a symlink: a before-file is never overwritten"; fi
before "$B1" "${PK[@]}" || refuse "evidence/p0-settings-before.txt is missing, a symlink or malformed, so restore-walk1.sh could not run"
BV=()
[ -n "$S" ] || refuse "run.env is a symlink or holds no serial"
if [ -L "$TMP" ]; then refuse "evidence/p0-talkback-before.txt.new is a symlink"; fi
if [ -e "$TMP" ]; then
  [ -f "$TMP" ] || refuse "evidence/p0-talkback-before.txt.new is not a plain file"
  /usr/bin/rm -f -- "$TMP" 2>/dev/null
  { [ ! -e "$TMP" ] && [ ! -L "$TMP" ]; } || refuse "a leftover evidence/p0-talkback-before.txt.new could not be removed"
  say "a leftover evidence/p0-talkback-before.txt.new (a run cut before its rename: no key was changed) was removed by its literal path"
fi
if [ -L "$TMP3" ]; then refuse "evidence/p0-a11y-side-before.txt.new is a symlink"; fi
if [ -e "$TMP3" ]; then
  [ -f "$TMP3" ] || refuse "evidence/p0-a11y-side-before.txt.new is not a plain file"
  /usr/bin/rm -f -- "$TMP3" 2>/dev/null
  { [ ! -e "$TMP3" ] && [ ! -L "$TMP3" ]; } || refuse "a leftover evidence/p0-a11y-side-before.txt.new could not be removed"
  say "a leftover evidence/p0-a11y-side-before.txt.new (a run cut before its rename: no key was changed) was removed by its literal path"
fi
[ "$(A 20 -s "$S" get-state | "$TR" -d '\r')" = device ] || refuse "the Fold is not connected"
say "run folder: no TalkBack or side before-file yet; evidence/p0-settings-before.txt in restore-walk1.sh's form; the Fold connected"

# 2. both keys by restore's own read, the raw answer (a carriage return refused), each value on its allowlist; then the
#    3 side keys by the same raw read (a value that cannot be compared kept only as the marker)
now raw; r=$?
[ "$r" -eq 2 ] && stop "the TalkBack keys read did not finish"
[ "$r" -eq 3 ] && refuse "the TalkBack keys read holds a carriage return (adb shell without a terminal sends none)"
[ "$r" -eq 0 ] || refuse "the TalkBack keys read is unparsable or a value is off restore-walk1.sh's allowlist"
e1=${NV[0]} e2=${NV[1]}
NV=()
say "before: the 2 TalkBack keys read, both on the allowlist (enabled_accessibility_services: $(cls "$e1"); accessibility_enabled: $(cls "$e2"))"
side || stop "the side keys read did not finish"
say "side keys: the 3 read before any write (touch_exploration_enabled: $(cls3 "${SV[0]}"); accessibility_button_targets: $(cls3 "${SV[1]}"); accessibility_shortcut_target_service: $(cls3 "${SV[2]}"))"

# 3. the before-file WHOLE: the temp (made only if absent) read back and synced, renamed into place (never over a
#    file), read back, then synced with evidence/
want=$(printf 'enabled_accessibility_services=%s\naccessibility_enabled=%s\n' "$e1" "$e2" | "$SHA" | "$SED" -n -E 's/^([0-9a-f]{64})  -$/\1/p')
[[ $want =~ ^[0-9a-f]{64}$ ]] || refuse "the before-file's sum could not be worked out"
( set -C; printf 'enabled_accessibility_services=%s\naccessibility_enabled=%s\n' "$e1" "$e2" > "$TMP" ) 2>/dev/null \
  || { untmp; refuse "the before-file's temp could not be written"; }
written "$TMP" || { untmp; refuse "the before-file's temp did not read back as written"; }
{ [ ! -e "$B2" ] && [ ! -L "$B2" ]; } || { untmp; refuse "evidence/p0-talkback-before.txt appeared meanwhile: a before-file is never overwritten"; }
"$TO" -k 5 30 "$SYNC" -- "$TMP" </dev/null >/dev/null 2>&1 || { untmp; refuse "the before-file's temp could not be synced to disk"; }
/usr/bin/mv -n -T -- "$TMP" "$B2" 2>/dev/null
{ [ ! -e "$TMP" ] && [ ! -L "$TMP" ]; } || { untmp; refuse "the before-file's temp could not be renamed into place (a before-file is never overwritten)"; }
if ! written "$B2"; then
  say "STOP: evidence/p0-talkback-before.txt is missing or someone else's after the rename (not the file this run wrote): no key was changed; check it yourself before you run restore-walk1.sh"
  exit 4
fi
if ! "$TO" -k 5 30 "$SYNC" -- "$B2" "$EV" </dev/null >/dev/null 2>&1; then
  say "STOP: evidence/p0-talkback-before.txt could not be synced to disk: no key was changed; it stays, so a second run refuses: check it yourself (restore-walk1.sh finds both keys as before)"
  exit 4
fi
FILE=1
say "before-file: evidence/p0-talkback-before.txt written whole (2 keys, mode 600), synced, renamed into place, synced with evidence/, and read back in restore-walk1.sh's form, before any change"
# 3b. the side before-file WHOLE, the same way, in its own file (never in p0-talkback-before.txt)
want3=$(printf '%s=%s\n' "${SK[0]}" "${SV[0]}" "${SK[1]}" "${SV[1]}" "${SK[2]}" "${SV[2]}" | "$SHA" | "$SED" -n -E 's/^([0-9a-f]{64})  -$/\1/p')
[[ $want3 =~ ^[0-9a-f]{64}$ ]] || refuse "the side before-file's sum could not be worked out"
( set -C; printf '%s=%s\n' "${SK[0]}" "${SV[0]}" "${SK[1]}" "${SV[1]}" "${SK[2]}" "${SV[2]}" > "$TMP3" ) 2>/dev/null \
  || { untmp3; refuse "the side before-file's temp could not be written"; }
written3 "$TMP3" || { untmp3; refuse "the side before-file's temp did not read back as written"; }
{ [ ! -e "$B3" ] && [ ! -L "$B3" ]; } || { untmp3; refuse "evidence/p0-a11y-side-before.txt appeared meanwhile: a before-file is never overwritten"; }
"$TO" -k 5 30 "$SYNC" -- "$TMP3" </dev/null >/dev/null 2>&1 || { untmp3; refuse "the side before-file's temp could not be synced to disk"; }
/usr/bin/mv -n -T -- "$TMP3" "$B3" 2>/dev/null
{ [ ! -e "$TMP3" ] && [ ! -L "$TMP3" ]; } || { untmp3; refuse "the side before-file's temp could not be renamed into place (a before-file is never overwritten)"; }
written3 "$B3" || stop "evidence/p0-a11y-side-before.txt is missing or someone else's after the rename (not the file this run wrote)"
"$TO" -k 5 30 "$SYNC" -- "$B3" "$EV" </dev/null >/dev/null 2>&1 || stop "evidence/p0-a11y-side-before.txt could not be synced to disk"
SV=()
say "side before-file: evidence/p0-a11y-side-before.txt written whole (3 keys, mode 600), synced, renamed into place, synced with evidence/, and read back, before any change"

# 4. another accessibility service already on: TalkBack is not added beside the user's own services
case $e1 in null|"") ;; *) refuse "another accessibility service is already on (enabled_accessibility_services was neither null nor empty): TalkBack is not added beside it; check it yourself" ;; esac

# 5. TalkBack by count only: one of the 2 known SYSTEM packages, or both (then Samsung's); then
#    its service by what the phone lists, never a guess
pk=$(P 60 "$PKCMD") || stop "the package read did not finish"
mapfile -t pl < <(printf '%s\n' "$pk")
pk="" ns="" ng=""
[ "${#pl[@]}" -eq 2 ] && [[ ${pl[0]} =~ ^c:([0-9]{1,6})$ ]] && ns=$((10#${BASH_REMATCH[1]})) \
  && [[ ${pl[1]} =~ ^c:([0-9]{1,6})$ ]] && ng=$((10#${BASH_REMATCH[1]}))
pl=()
[ -n "$ng" ] || refuse "the package read failed or is unparsable"
if [ "$ns" -eq 1 ] && [ "$ng" -eq 0 ]; then PKG=$SAMP WHO="Samsung's" WHY="Samsung's chosen: the only one of the 2 there"
elif [ "$ns" -eq 0 ] && [ "$ng" -eq 1 ]; then PKG=$GOOP WHO="Google's" WHY="Google's chosen: the only one of the 2 there"
elif [ "$ns" -eq 1 ] && [ "$ng" -eq 1 ]; then PKG=$SAMP WHO="Samsung's" WHY="Samsung's chosen: both are system packages: Samsung's, the phone's own"
else WHY="none chosen"; fi
say "TalkBack packages: Samsung's $ns, Google's $ng; $WHY"
[ -n "$PKG" ] || refuse "TalkBack's package is not there exactly once ($((ns + ng)) of the 2 known): check it yourself"
# the services Android resolves for the accessibility-service action stay on the phone: back come n:<its non-empty
# lines>, then only the lines that begin with the fixed prefix <the chosen package>/ (one of the 2 names above, never
# from input; its dots escaped, so literal), then walk1-end
PRE="${PKG//./\\.}"
QCMD='if q=$(cmd package query-services --user 0 --components -a android.accessibilityservice.AccessibilityService 2>/dev/null); then printf "n:%s\n" "$(printf "%s\n" "$q" | grep -c .)"; printf "%s\n" "$q" | grep -E "^'"$PRE"'/"; else echo walk1-fail; fi; echo walk1-end'
CRE='^'"$PRE"'/[A-Za-z0-9_.$]+$'
qc=$(PR 60 "$QCMD"); r=$?
[ "$r" -eq 3 ] && { qc=""; refuse "the service read holds a carriage return (adb shell without a terminal sends none): check it yourself"; }
[ "$r" -eq 0 ] || stop "the service read did not finish"
mapfile -t ql < <(printf '%s\n' "$qc")
qc="" nq="" nk=$((${#ql[@]} - 1)) ok=1
[[ ${ql[0]} =~ ^n:([0-9]{1,6})$ ]] && nq=$((10#${BASH_REMATCH[1]}))
[ -n "$nq" ] || { ql=(); refuse "the service read failed or is unparsable"; }
for l in "${ql[@]:1}"; do { [[ $l =~ $CRE ]] && [[ $l =~ $VAL ]]; } || ok=""; done
l=""
[ -n "$ok" ] || { ql=(); refuse "a line listed in TalkBack's package is off the component allowlist ($nk of the phone's $nq accessibility services in its package): check it yourself"; }
[ "$nk" -eq 1 ] || { ql=(); refuse "TalkBack's service is not listed exactly once ($nk of the phone's $nq accessibility services in its package): check it yourself"; }
COMP=${ql[1]}
ql=()
say "TalkBack service: the phone lists exactly one in $WHO package: $COMP (of $nq accessibility services)"

# 6. just before the first write: both keys again by the same raw read, both still the first read; then TalkBack on
#    (the component, then accessibility_enabled 1), both read back
now raw; r=$?
[ "$r" -eq 2 ] && stop "the second TalkBack keys read did not finish"
[ "$r" -eq 3 ] && stop "the second TalkBack keys read holds a carriage return"
[ "$r" -eq 0 ] || stop "the second TalkBack keys read is unparsable or a value is off the allowlist"
{ [ "${NV[0]}" = "$e1" ] && [ "${NV[1]}" = "$e2" ]; } \
  || { NV=(); stop "a TalkBack key changed since the first read (the before-file holds the first read, which restore-walk1.sh would put back): check it yourself"; }
NV=()
say "again: both TalkBack keys still as in the before-file, just before the first write"
TON=1
put enabled_accessibility_services "$COMP"
put accessibility_enabled 1
now plain; r=$?
[ "$r" -eq 2 ] && stop "the read after the writes did not finish"
[ "$r" -eq 0 ] || stop "the read after the writes is unparsable"
y1=no y2=no
[ "${NV[0]}" = "$COMP" ] && y1=yes
[ "${NV[1]}" = 1 ] && y2=yes
NV=()
say "after: enabled_accessibility_services same as asked: $y1"
say "after: accessibility_enabled same as asked: $y2"

# 7-8. the reminder, the before-file's line and the ended line (endnote) close every exit from here
if [ "$y1" = yes ] && [ "$y2" = yes ]; then say "TalkBack is on: both keys same as asked"; endnote; exit 0; fi
say "a key is not as asked: run ./restore-walk1.sh $DAY now (nothing more is changed here)"
endnote
exit 1
