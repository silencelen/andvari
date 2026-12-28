#!/bin/bash
# run-tb-tests.sh: the offline tests of tb-on.sh, tb-side-check.sh and tb-aside.sh. Nothing live: each script runs as
# a copy in tests/work/tb/bin with fake-adb-tb.sh (tb-on.sh also with fake-sync-tb.sh), on a fake run folder
# (work/tb/base/run-2026-12-19; run-2026-12-23 for one refusal) and a fake phone (work/tb/phone).
# phone/order.log records every phone call and every sync in order, each phone call with both before-files' states at
# that moment. One run uses the real /usr/bin/sync. work/tb is cleared and removed file by file (the literal names in
# FILES) and folder by folder (rmdir, the names in DIRS); an unknown file left fails the last test. The only
# "components" are TalkBack names (full and short forms, as the phone's list would give them) and made-up com.example
# names.
# Prints FAIL lines and the count. Run: bash tests/run-tb-tests.sh
set -u
TT=$(cd "$(/usr/bin/dirname "$0")" && pwd -P)
case $TT in */talkback/tests) ;; *) echo "error: not in talkback/tests"; exit 2 ;; esac
SRC=${TT%/tests}
WK=$TT/work/tb
BIN=$WK/bin PH=$WK/phone RUNF=$WK/base/run-2026-12-19 EV=$WK/base/run-2026-12-19/evidence
DAY=2026-12-19 CR=$'\r'
HEAD1='# Fold walk: run record'
OWNV='com.example.owner/.fill.OwnerFill$Service'
OTHER='com.example.owner/com.example.owner.reader.OwnerReader$Svc'
SAMP=com.samsung.android.accessibility.talkback GOOP=com.google.android.marvin.talkback
SAMC=com.samsung.android.accessibility.talkback/com.samsung.android.marvin.talkback.TalkBackService
GOOC=com.google.android.marvin.talkback/com.google.android.marvin.talkback.TalkBackService
GOOS=com.google.android.marvin.talkback/.TalkBackService
SAML=com.samsung.android.accessibility.talkback/com.google.android.marvin.talkback.TalkBackService
SAMS=com.samsung.android.accessibility.talkback/.TalkBackService
RB='\] TalkBack service: the phone lists exactly one in (Samsung|Google).s package: '
USW=com.samsung.accessibility/.universalswitch.UniversalSwitchService
NC='!not-comparable' NCL="NC='!not-comparable'"
AS=20261219-120000 AS2=20261219-120001 AS3=20261219-120009 AS4=20261219-120010 AS5=20261219-120011
FILES=(all-output.txt adb.log outside-target nowhere-target kept-file
  bin/tb-on.sh bin/tb-side-check.sh bin/tb-aside.sh elsewhere/bin/tb-on.sh elsewhere/bin/tb-side-check.sh elsewhere/bin/tb-aside.sh
  base/run-2026-12-19/RESULT.md base/run-2026-12-19/run.env base/run-2026-12-19/evidence/p0-settings-before.txt
  base/run-2026-12-19/evidence/p0-talkback-before.txt base/run-2026-12-19/evidence/p0-talkback-before.txt.new
  base/run-2026-12-19/evidence/p0-a11y-side-before.txt base/run-2026-12-19/evidence/p0-a11y-side-before.txt.new
  base/run-2026-12-19/evidence-real/p0-settings-before.txt base/run-2026-12-20/RESULT.md base/run-2026-12-21
  base/run-2026-12-23/RESULT.md base/run-2026-12-23/run.env base/run-2026-12-23/evidence/p0-talkback-before.txt
  phone/system phone/pkgs phone/services phone/order.log phone/count-shell phone/s-enabled_accessibility_services
  phone/s-accessibility_enabled phone/s-touch_exploration_enabled phone/s-accessibility_button_targets
  phone/s-accessibility_shortcut_target_service)
for s in "$AS" "$AS2" "$AS3" "$AS4" "$AS5"; do
  FILES+=("base/run-2026-12-19/evidence/p0-talkback-before.txt.aside-$s" "base/run-2026-12-19/evidence/p0-a11y-side-before.txt.aside-$s")
done
DIRS=(base/run-2026-12-19/evidence/p0-talkback-before.txt.new base/run-2026-12-19/evidence/p0-a11y-side-before.txt.new
  base/run-2026-12-19/evidence base/run-2026-12-19/evidence-real base/run-2026-12-19 base/run-2026-12-20
  base/run-2026-12-23/evidence base/run-2026-12-23 base phone bin elsewhere/bin elsewhere)
cleantree() {   # cleantree <work dir> <files array> <dirs array>: the known names only (files or planted symlinks by
  local w=$1 f p   # rm -f, folders by rmdir); anything unknown stays
  local -n fl=$2 dl=$3
  case $w in */talkback/tests/work/tb) ;; *) return 1 ;; esac
  for f in "${fl[@]}"; do p=$w/$f; if [ -L "$p" ] || [ -f "$p" ]; then /usr/bin/rm -f -- "$p"; fi; done
  for f in "${dl[@]}"; do p=$w/$f; if [ -L "$p" ]; then /usr/bin/rm -f -- "$p"; elif [ -d "$p" ]; then /usr/bin/rmdir -- "$p" 2>/dev/null; fi; done
  if [ -d "$w" ] && [ ! -L "$w" ]; then /usr/bin/rmdir -- "$w" 2>/dev/null; fi
  /usr/bin/rmdir -- "$TT/work" 2>/dev/null
  return 0
}
pass=0 fail=0 OUT="" RC="" XE=() OPS="" K1="" K2=""
ok() { pass=$((pass + 1)); }
no() { fail=$((fail + 1)); printf 'FAIL %s (exit %s)\n' "$1" "$RC"; }
t() { local name=$1; shift; if "$@"; then ok; else no "$name"; fi; }
has() { printf '%s\n' "$OUT" | /usr/bin/grep -q -E -- "$1"; }
nofix() { ! /usr/bin/grep -q -F -e "$1" -- "${@:2}" 2>/dev/null; }
nore() { ! /usr/bin/grep -q -E -e "$1" -- "${@:2}" 2>/dev/null; }
runx() {   # runx <script> [args]: its test copy with both fakes and the env in XE; OUT and RC; every output kept
  local s=$1; shift
  OUT=$(cd / && /usr/bin/env "${XE[@]}" WALK1_TB_TEST_ADB="$TT/fake-adb-tb.sh" WALK1_TB_TEST_SYNC="$TT/fake-sync-tb.sh" "$BIN/$s" "$@" 2>&1); RC=$?
  XE=()
  printf '%s\n' "$OUT" >> "$WK/all-output.txt"
}
run() { runx tb-on.sh "$@"; }
aside() { local s=$1; shift; XE+=("WALK1_TB_TEST_STAMP=$s"); runx tb-aside.sh "$@"; }
runreal() {   # runreal [args]: tb-on.sh with the real /usr/bin/sync (no fake sync)
  OUT=$(cd / && /usr/bin/env WALK1_TB_TEST_ADB="$TT/fake-adb-tb.sh" "$BIN/tb-on.sh" "$@" 2>&1); RC=$?
  printf '%s\n' "$OUT" >> "$WK/all-output.txt"
}
allow() {   # allow <ERE>: every line of OUT matches it
  local l
  while IFS= read -r l; do [ -n "$l" ] || continue; [[ $l =~ $1 ]] || { printf 'not on the allowlist: %s\n' "$l"; return 1; }; done < <(printf '%s\n' "$OUT")
}
lastline() { printf '%s\n' "$OUT" | /usr/bin/tail -n 1 | /usr/bin/sed -E 's/^\[[a-z-]+ [0-9:]{8}\] //'; }
setkey() { printf 'set\n%s\n' "$2" > "$PH/s-$1"; }
key() { if [ "$2" = UNSET ]; then printf 'unset\n' > "$PH/s-$1"; else setkey "$1" "$2"; fi; }
sides() { key touch_exploration_enabled "$1"; key accessibility_button_targets "$2"; key accessibility_shortcut_target_service "$3"; }
getkey() { if [ -f "$PH/s-$1" ] && [ "$(/usr/bin/sed -n 1p "$PH/s-$1")" = set ]; then /usr/bin/sed -n 2p "$PH/s-$1"; else echo null; fi; }
order() { if [ -f "$PH/order.log" ]; then /usr/bin/tr '\n' '|' < "$PH/order.log"; fi; }
puts() { if [ -f "$PH/order.log" ]; then /usr/bin/grep -c '^put ' "$PH/order.log"; else echo 0; fi; }
calls() { if [ -f "$PH/order.log" ]; then /usr/bin/grep -c '' "$PH/order.log"; else echo 0; fi; }
calls0() { : > "$PH/order.log"; if [ -f "$PH/count-shell" ]; then /usr/bin/rm -f -- "$PH/count-shell"; fi; }
adbn() { if [ -f "$WK/adb.log" ]; then /usr/bin/grep -c '' "$WK/adb.log"; else echo 0; fi; }
shaof() { printf 'enabled_accessibility_services=%s\naccessibility_enabled=%s\n' "$1" "$2" | /usr/bin/sha256sum | /usr/bin/cut -c1-64; }
sha3() { printf 'touch_exploration_enabled=%s\naccessibility_button_targets=%s\naccessibility_shortcut_target_service=%s\n' "$1" "$2" "$3" | /usr/bin/sha256sum | /usr/bin/cut -c1-64; }
fsum() { /usr/bin/sha256sum < "$1" | /usr/bin/cut -c1-64; }
asd() { printf '%s/p0-%s-before.txt.aside-%s' "$EV" "$1" "$2"; }   # asd talkback|a11y-side <stamp>: a stamped name
nofile() { local f; for f in p0-talkback-before.txt p0-talkback-before.txt.new p0-a11y-side-before.txt p0-a11y-side-before.txt.new; do if [ -e "$EV/$f" ] || [ -L "$EV/$f" ]; then return 1; fi; done; }
untouched() { nofile && [ "$(puts)" -eq 0 ]; }   # no before-file, no temp, no write
st() { printf 'file=%s tmp=no side=%s stmp=no' "$1" "$2"; }
rd2() { local a; a=$(st "$1" "$2"); printf 'get enabled_accessibility_services %s|get accessibility_enabled %s|' "$a" "$a"; }
rd3() { local a; a=$(st "$1" "$2"); printf 'get touch_exploration_enabled %s|get accessibility_button_targets %s|get accessibility_shortcut_target_service %s|' "$a" "$a" "$a"; }
syncs() { printf 'sync evidence/p0-talkback-before.txt.new|sync evidence/p0-talkback-before.txt evidence|'; }
syncs3() { printf 'sync evidence/p0-a11y-side-before.txt.new|sync evidence/p0-a11y-side-before.txt evidence|'; }
pre() { printf '%s%s%s%s' "$(rd2 none none)" "$(rd3 none none)" "$(syncs)" "$(syncs3)"; }   # both reads, both files
okorder() {   # okorder <sum> <side sum>: a run that writes: both reads, both files written and synced, the package and
  local a   # service reads, the second read, the two writes, the read-back; both files whole and no temp from the syncs on
  a=$(st "$1" "$2")
  printf '%spm-list-system %s|query-services %s|%sput enabled_accessibility_services %s|put accessibility_enabled %s|%s' \
    "$(pre)" "$a" "$a" "$(rd2 "$1" "$2")" "$a" "$a" "$(rd2 "$1" "$2")"
}
goodbefore() { printf 'autofill_service=%s\ncredential_service=null\ncredential_service_primary=\n' "$OWNV" > "$EV/p0-settings-before.txt"; }
phone() {   # phone <services: a value or UNSET> <enabled: a value or UNSET> <system packages> <service lines>
  local f   # [<sideloaded packages>]: a fresh phone (side keys 0, unset, unset), no before-file, no temp, an empty log
  key enabled_accessibility_services "$1"; key accessibility_enabled "$2"; sides 0 UNSET UNSET
  : > "$PH/system"; : > "$PH/pkgs"
  for f in $3; do printf '%s\n' "$f" >> "$PH/system"; printf '%s\n' "$f" >> "$PH/pkgs"; done
  for f in ${5:-}; do printf '%s\n' "$f" >> "$PH/pkgs"; done
  : > "$PH/services"; for f in $4; do printf '%s\n' "$f" >> "$PH/services"; done
  calls0
  for f in p0-talkback-before.txt p0-talkback-before.txt.new p0-a11y-side-before.txt p0-a11y-side-before.txt.new; do
    if [ -L "$EV/$f" ] || [ -f "$EV/$f" ]; then /usr/bin/rm -f -- "$EV/$f"; fi
  done
}
setup() {
  local s
  /usr/bin/mkdir -p "$BIN" "$EV" "$WK/base/run-2026-12-20" "$PH" "$WK/elsewhere/bin" || exit 1
  for s in tb-on.sh tb-side-check.sh tb-aside.sh; do /usr/bin/install -m 0700 "$SRC/$s" "$BIN/$s" || exit 1; done
  printf '%s\n- started (test)\n' "$HEAD1" > "$RUNF/RESULT.md"
  printf 'S=192.0.2.10:5555\nDISP=1\n' > "$RUNF/run.env"
  printf '# not a start record\n' > "$WK/base/run-2026-12-20/RESULT.md"
  goodbefore
  printf 'outside\n' > "$WK/outside-target"
}
TA='^(\[tb-on [0-9]{2}:[0-9]{2}:[0-9]{2}\] (run folder: no TalkBack or side before-file yet; evidence/p0-settings-before\.txt in restore-walk1\.sh.s form; the Fold connected|a leftover evidence/p0-(talkback|a11y-side)-before\.txt\.new \(a run cut before its rename: no key was changed\) was removed by its literal path|before: the 2 TalkBack keys read, both on the allowlist \(enabled_accessibility_services: (null|empty|a value); accessibility_enabled: (null|empty|a value)\)|side keys: the 3 read before any write \(touch_exploration_enabled: (null|empty|a value|not comparable); accessibility_button_targets: (null|empty|a value|not comparable); accessibility_shortcut_target_service: (null|empty|a value|not comparable)\)|before-file: evidence/p0-talkback-before\.txt written whole \(2 keys, mode 600\), synced, renamed into place, synced with evidence/, and read back in restore-walk1\.sh.s form, before any change|side before-file: evidence/p0-a11y-side-before\.txt written whole \(3 keys, mode 600\), synced, renamed into place, synced with evidence/, and read back, before any change|TalkBack packages: Samsung.s [0-9]{1,6}, Google.s [0-9]{1,6}; (Samsung.s chosen: the only one of the 2 there|Google.s chosen: the only one of the 2 there|Samsung.s chosen: both are system packages: Samsung.s, the phone.s own|none chosen)|TalkBack service: the phone lists exactly one in (Samsung|Google).s package: [A-Za-z0-9_.$/]+ \(of [0-9]{1,6} accessibility services\)|again: both TalkBack keys still as in the before-file, just before the first write|(enabled_accessibility_services|accessibility_enabled): put \(exit [0-9]{1,3}\)|after: (enabled_accessibility_services|accessibility_enabled) same as asked: (yes|no)|TalkBack is on: both keys same as asked|a key is not as asked: run \./restore-walk1\.sh 20[0-9]{2}-[0-9]{2}-[0-9]{2} now \(nothing more is changed here\)|REMINDER: nothing is typed while TalkBack is on; TalkBack goes off by \./restore-walk1\.sh 20[0-9]{2}-[0-9]{2}-[0-9]{2}|the before-file evidence/p0-talkback-before\.txt stays: \./restore-walk1\.sh 20[0-9]{2}-[0-9]{2}-[0-9]{2} can always run from it \(TalkBack.s 2 keys first\)|ended: (no key was changed \(no write was sent\)|a write was sent)|(REFUSED|STOP): [A-Za-z0-9 ,:;./_()'\''-]+)|error: [a-z ,()./-]+|usage: tb-on\.sh \[YYYY-MM-DD\] \(the run folder.s day, from RESULT\.md; default today\))$'
CA='^(\[side-check [0-9]{2}:[0-9]{2}:[0-9]{2}\] (side before-file: evidence/p0-a11y-side-before\.txt read \(3 keys\); the Fold connected|(touch_exploration_enabled|accessibility_button_targets|accessibility_shortcut_target_service): (same|differs|not comparable)|side check: [0-3] same, [0-3] differ, [0-3] not comparable \(of 3\)|NOTE: a side key differs from before TalkBack: check it yourself; nothing is put back here|NOTE: a side key is not comparable: check it yourself; nothing is put back here|(REFUSED|STOP): [A-Za-z0-9 ,:;./_()'\''-]+)|error: [a-z ,()./-]+|usage: tb-side-check\.sh .+)$'
AA='^(\[aside [0-9]{2}:[0-9]{2}:[0-9]{2}\] (the proof: the last TalkBack on run past its first step wrote the before-file and ended with its line .ended: no key was changed \(no write was sent\).; it holds no write line and no stop for a key that changed between reads|fresh read: both TalkBack keys equal the before-file exactly|moved aside: evidence/p0-(a11y-side|talkback)-before\.txt to evidence/p0-(a11y-side|talkback)-before\.txt\.aside-[0-9]{8}-[0-9]{6}|a retry of \./tb-on\.sh 20[0-9]{2}-[0-9]{2}-[0-9]{2} may run|(REFUSED|STOP): [A-Za-z0-9 ,:;./_()'\''-]+)|error: [a-z ,()./-]+|usage: tb-aside\.sh .+)$'

cleantree "$WK" FILES DIRS
[ ! -e "$WK" ] || { echo "error: work/tb holds a file this runner does not know: look by hand"; exit 2; }
setup
ALLTB=("$SRC/tb-on.sh" "$SRC/tb-side-check.sh" "$SRC/tb-aside.sh" "$TT/fake-adb-tb.sh" "$TT/fake-sync-tb.sh" "$TT/run-tb-tests.sh")

# --- static: syntax, modes, shebangs, banned words
for f in tb-on.sh tb-side-check.sh tb-aside.sh; do t "$f: bash -n" /bin/bash -n "$SRC/$f"; done
for f in tb-on.sh tb-side-check.sh tb-aside.sh tests/fake-adb-tb.sh tests/fake-sync-tb.sh tests/run-tb-tests.sh; do t "$f: mode 700" [ "$(/usr/bin/stat -c %a "$SRC/$f")" = 700 ]; done
for f in tb-on.sh tb-side-check.sh tb-aside.sh; do
  t "$f: -p shebang and set -u" eval '[ "$(/usr/bin/sed -n 1p "$SRC/$f")" = "#!/bin/bash -p" ] && /usr/bin/grep -q -x "set -u" "$SRC/$f"'
done
t "the fakes and the runner: set -u" eval '/usr/bin/grep -q -x "set -u" "$TT/fake-adb-tb.sh" && /usr/bin/grep -q -x "set -u" "$TT/fake-sync-tb.sh" && /usr/bin/grep -q -x "set -u" "$TT/run-tb-tests.sh"'
t "no a""wk in any tb file" nore '(^|[^a-z])a''wk([^a-z]|$)' "${ALLTB[@]}"
t "no inline interpreter in the scripts or the fakes" nore '(^|[^a-z])(pyth''on|pe''rl|ru''by|no''de|ph''p|lu''a)[0-9.]*([^a-z]|$)' "$SRC/tb-on.sh" "$SRC/tb-side-check.sh" "$SRC/tb-aside.sh" "$TT/fake-adb-tb.sh" "$TT/fake-sync-tb.sh"
XC=$(/usr/bin/grep -m 1 '^XCMD=' "$SRC/tb-on.sh")
t "tb-side-check.sh reads the side keys with tb-on.sh's XCMD, byte for byte" eval '[ -n "$XC" ] && /usr/bin/grep -q -x -F -e "$XC" "$SRC/tb-side-check.sh"'
t "the marker is the same literal in tb-on.sh and tb-side-check.sh" eval '/usr/bin/grep -q -x -F -e "$NCL" "$SRC/tb-on.sh" && /usr/bin/grep -q -x -F -e "$NCL" "$SRC/tb-side-check.sh"'
t "tb-on.sh never deletes a setting" nofix 'settings delete' "$SRC/tb-on.sh"
t "tb-side-check.sh and tb-aside.sh never write a setting" nore 'settings +(put|delete)' "$SRC/tb-side-check.sh" "$SRC/tb-aside.sh"
t "tb-side-check.sh and tb-aside.sh delete nothing (no rm)" nore '(^|[^a-z])rm ' "$SRC/tb-side-check.sh" "$SRC/tb-aside.sh"
t "tb-side-check.sh moves nothing; tb-aside.sh moves only by mv -n -T" eval '! /usr/bin/grep -q "/usr/bin/mv" "$SRC/tb-side-check.sh" && [ "$(/usr/bin/grep -c "/usr/bin/mv " "$SRC/tb-aside.sh")" -eq 2 ] && [ "$(/usr/bin/grep -c "/usr/bin/mv -n -T -- " "$SRC/tb-aside.sh")" -eq 2 ]'
t "tb-on.sh: every rm names one of the two temps" eval '[ "$(/usr/bin/grep -c "/usr/bin/rm " "$SRC/tb-on.sh")" -eq $(( $(/usr/bin/grep -c "/usr/bin/rm -f -- \"\$TMP\"" "$SRC/tb-on.sh") + $(/usr/bin/grep -c "/usr/bin/rm -f -- \"\$TMP3\"" "$SRC/tb-on.sh") )) ]'
t "tb-on.sh: the only writes are the two keys" eval '[ "$(/usr/bin/grep -c "^put " "$SRC/tb-on.sh")" -eq 2 ] && /usr/bin/grep -q -x -F "put enabled_accessibility_services \"\$COMP\"" "$SRC/tb-on.sh" && /usr/bin/grep -q -x -F "put accessibility_enabled 1" "$SRC/tb-on.sh"'
t "tb-on.sh: no guessed component (SAMC, GOOC, QS, QG gone); the 2 package names literal" eval '! /usr/bin/grep -q -E "^(SAMC|GOOC|QS|QG)=" "$SRC/tb-on.sh" && /usr/bin/grep -q -x -F "SAMP=$SAMP GOOP=$GOOP" "$SRC/tb-on.sh"'
pkgset() {   # tb-on.sh's PKG is only ever empty or one of the 2 literal names (never from input); one service command
  [ "$(/usr/bin/grep -o -E 'PKG=[^ ;]*' "$SRC/tb-on.sh" | LC_ALL=C /usr/bin/sort -u | /usr/bin/tr '\n' ' ')" = 'PKG="" PKG=$GOOP PKG=$SAMP ' ] \
    && [ "$(/usr/bin/grep -c '^[^#]*cmd package query-services' "$SRC/tb-on.sh")" -eq 1 ]
}
t "tb-on.sh: PKG only empty or one of the 2 names; one service command" pkgset
t "tb-on.sh: adb and sync by their absolute paths" /usr/bin/grep -q -x -F "ADB=/usr/bin/adb SYNC=/usr/bin/sync BASE=\${ANDVARI_FOLD_BASE:-}" "$SRC/tb-on.sh"
t "tb-on.sh: all four syncs bounded by timeout" eval '[ "$(/usr/bin/grep -c "\"\$SYNC\"" "$SRC/tb-on.sh")" -eq 4 ] && [ "$(/usr/bin/grep -c "\"\$TO\" -k 5 30 \"\$SYNC\" -- " "$SRC/tb-on.sh")" -eq 4 ]'
t "tb-on.sh: TalkBack counted among system packages only (-s)" eval '/usr/bin/grep -q -F "if p=\$(pm list packages -s --user 0 2>/dev/null)" "$SRC/tb-on.sh" && ! /usr/bin/grep -q -F "pm list packages --user" "$SRC/tb-on.sh"'
t "tb-on.sh: two raw reads (step 2, just before the first write), one plain read-back" eval '[ "$(/usr/bin/grep -c -x -F "now raw; r=\$?" "$SRC/tb-on.sh")" -eq 2 ] && [ "$(/usr/bin/grep -c -x -F "now plain; r=\$?" "$SRC/tb-on.sh")" -eq 1 ]'

# --- guards: run directly, the test tree only, usage, the run folder (exit 2, no phone call)
for s in tb-on.sh tb-side-check.sh tb-aside.sh; do
  OUT=$(cd / && /bin/bash "$BIN/$s" "$DAY" 2>&1); RC=$?
  t "$s: refuses unless run directly" eval '[ "$RC" -eq 2 ] && has "run it directly"'
  /usr/bin/install -m 0700 "$SRC/$s" "$WK/elsewhere/bin/$s"
  OUT=$(cd / && /usr/bin/env WALK1_TB_TEST_ADB="$TT/fake-adb-tb.sh" "$WK/elsewhere/bin/$s" "$DAY" 2>&1); RC=$?
  t "$s: a test setting outside the test tree is refused" eval '[ "$RC" -eq 2 ] && has "outside the test tree"'
done
OUT=$(cd / && /usr/bin/env WALK1_TB_TEST_ADB="$TT/fake-adb-2c.sh" "$BIN/tb-on.sh" "$DAY" 2>&1); RC=$?
t "another fake adb is refused" eval '[ "$RC" -eq 2 ] && has "outside the test tree"'
OUT=$(cd / && /usr/bin/env WALK1_TB_TEST_ADB="$TT/fake-adb-tb.sh" WALK1_TB_TEST_SYNC="$TT/fake-adb-tb.sh" "$BIN/tb-on.sh" "$DAY" 2>&1); RC=$?
t "another fake sync is refused" eval '[ "$RC" -eq 2 ] && has "outside the test tree"'
OUT=$(cd / && /usr/bin/env WALK1_TB_TEST_SYNC="$TT/fake-sync-tb.sh" "$BIN/tb-on.sh" "$DAY" 2>&1); RC=$?
t "the fake sync without the fake adb is refused" eval '[ "$RC" -eq 2 ] && has "outside the test tree"'
OUT=$(cd / && /usr/bin/env WALK1_TB_TEST_ADB="$TT/fake-adb-tb.sh" WALK1_TB_TEST_STAMP=bad "$BIN/tb-aside.sh" "$DAY" 2>&1); RC=$?
t "tb-aside.sh: a malformed test stamp is refused" eval '[ "$RC" -eq 2 ] && has "outside the test tree"'
OUT=$(cd / && /usr/bin/env WALK1_TB_TEST_STAMP="$AS" "$BIN/tb-aside.sh" "$DAY" 2>&1); RC=$?
t "tb-aside.sh: the test stamp without the fake adb is refused" eval '[ "$RC" -eq 2 ] && has "outside the test tree"'
run 2026-13-01; t "a bad date is usage" eval '[ "$RC" -eq 2 ] && has "^usage: "'
run "$DAY" extra; t "two arguments are usage" eval '[ "$RC" -eq 2 ] && has "^usage: "'
run 2026-12-22; t "no run folder for that day" eval '[ "$RC" -eq 2 ] && has "no run folder for that day"'
run 2026-12-20; t "a folder without a run record is refused" eval '[ "$RC" -eq 2 ] && has "has no run record"'
/usr/bin/ln -s "$RUNF" "$WK/base/run-2026-12-21"
run 2026-12-21; t "LINK: a symlinked run folder is refused" eval '[ "$RC" -eq 2 ] && has "no run folder for that day"'
/usr/bin/rm -f -- "$WK/base/run-2026-12-21"
/usr/bin/mv "$RUNF/RESULT.md" "$WK/kept-file"; /usr/bin/ln -s "$WK/kept-file" "$RUNF/RESULT.md"
run "$DAY"; t "LINK: a symlinked RESULT.md is refused" eval '[ "$RC" -eq 2 ] && has "has no run record"'
/usr/bin/rm -f -- "$RUNF/RESULT.md"; /usr/bin/mv "$WK/kept-file" "$RUNF/RESULT.md"
t "guards: no adb call at all" [ "$(adbn)" -eq 0 ]

# --- refusals before the before-file: nothing written, nothing changed, no write
phone UNSET 0 "$SAMP" "$SAMC"
printf 'enabled_accessibility_services=null\naccessibility_enabled=0\n' > "$EV/p0-talkback-before.txt"; F0=$(fsum "$EV/p0-talkback-before.txt")
run "$DAY"
t "a before-file already there is refused" eval '[ "$RC" -eq 3 ] && has "REFUSED: evidence/p0-talkback-before\.txt already exists or is a symlink: a before-file is never overwritten: nothing was written or changed$"'
t "  ... never overwritten, no phone call" eval '[ "$(fsum "$EV/p0-talkback-before.txt")" = "$F0" ] && [ "$(calls)" -eq 0 ] && [ "$(adbn)" -eq 0 ]'
phone UNSET 0 "$SAMP" "$SAMC"
/usr/bin/ln -s "$WK/nowhere-target" "$EV/p0-talkback-before.txt"
run "$DAY"; t "LINK: a dangling symlinked before-file is refused, nothing made at its target" eval '[ "$RC" -eq 3 ] && has "already exists or is a symlink" && [ ! -e "$WK/nowhere-target" ] && [ "$(calls)" -eq 0 ]'
phone UNSET 0 "$SAMP" "$SAMC"
/usr/bin/ln -s "$WK/outside-target" "$EV/p0-talkback-before.txt"
run "$DAY"; t "LINK: a before-file symlinked to a file is refused, the target kept" eval '[ "$RC" -eq 3 ] && [ "$(/usr/bin/cat "$WK/outside-target")" = outside ] && [ "$(calls)" -eq 0 ]'
phone UNSET 0 "$SAMP" "$SAMC"
printf 'touch_exploration_enabled=0\n' > "$EV/p0-a11y-side-before.txt"; F0=$(fsum "$EV/p0-a11y-side-before.txt")
run "$DAY"; t "SIDE FILE: already there: refused, never overwritten, no phone call" eval '[ "$RC" -eq 3 ] && has "REFUSED: evidence/p0-a11y-side-before\.txt already exists or is a symlink: a before-file is never overwritten: nothing was written or changed$" && [ "$(fsum "$EV/p0-a11y-side-before.txt")" = "$F0" ] && [ "$(calls)" -eq 0 ]'
phone UNSET 0 "$SAMP" "$SAMC"
/usr/bin/ln -s "$WK/outside-target" "$EV/p0-a11y-side-before.txt"
run "$DAY"; t "LINK: a symlinked side before-file is refused, the target kept" eval '[ "$RC" -eq 3 ] && has "p0-a11y-side-before\.txt already exists or is a symlink" && [ "$(/usr/bin/cat "$WK/outside-target")" = outside ]'
phone UNSET 0 "$SAMP" "$SAMC"
/usr/bin/mv "$EV" "$RUNF/evidence-real"; /usr/bin/ln -s "$RUNF/evidence-real" "$EV"
run "$DAY"; t "LINK: a symlinked evidence/ is refused" eval '[ "$RC" -eq 3 ] && has "REFUSED: evidence/ is missing or a symlink: nothing was written or changed$" && [ "$(calls)" -eq 0 ]'
/usr/bin/rm -f -- "$EV"; /usr/bin/mv "$RUNF/evidence-real" "$EV"
t "  ... nothing written in it" untouched
/usr/bin/mv "$RUNF/run.env" "$WK/kept-file"; /usr/bin/ln -s "$WK/kept-file" "$RUNF/run.env"
run "$DAY"; t "LINK: a symlinked run.env is refused" eval '[ "$RC" -eq 3 ] && has "REFUSED: run.env is a symlink or holds no serial" && [ "$(calls)" -eq 0 ]'
/usr/bin/rm -f -- "$RUNF/run.env"; /usr/bin/mv "$WK/kept-file" "$RUNF/run.env"
printf 'DISP=1\n' > "$RUNF/run.env"
run "$DAY"; t "a run.env with no serial is refused" eval '[ "$RC" -eq 3 ] && has "REFUSED: run.env is a symlink or holds no serial"'
printf 'S=192.0.2.10:5555\nDISP=1\n' > "$RUNF/run.env"
/usr/bin/rm -f -- "$EV/p0-settings-before.txt"
run "$DAY"; t "a missing p0-settings-before.txt is refused (restore could not run)" eval '[ "$RC" -eq 3 ] && has "p0-settings-before\.txt is missing, a symlink or malformed, so restore-walk1\.sh could not run"'
/usr/bin/ln -s "$WK/outside-target" "$EV/p0-settings-before.txt"
run "$DAY"; t "LINK: a symlinked p0-settings-before.txt is refused" eval '[ "$RC" -eq 3 ] && has "so restore-walk1\.sh could not run"'
/usr/bin/rm -f -- "$EV/p0-settings-before.txt"
printf 'credential_service=null\nautofill_service=%s\ncredential_service_primary=\n' "$OWNV" > "$EV/p0-settings-before.txt"
run "$DAY"; t "a p0-settings-before.txt out of order is refused" eval '[ "$RC" -eq 3 ] && has "so restore-walk1\.sh could not run"'
goodbefore
for n in p0-talkback-before.txt.new p0-a11y-side-before.txt.new; do
  nr=${n//./[.]}
  /usr/bin/ln -s "$WK/outside-target" "$EV/$n"
  run "$DAY"; t "LINK: a symlinked $n is refused, its target kept" eval '[ "$RC" -eq 3 ] && has "REFUSED: evidence/$nr is a symlink" && [ "$(/usr/bin/cat "$WK/outside-target")" = outside ]'
  /usr/bin/rm -f -- "$EV/$n"
  /usr/bin/mkdir "$EV/$n"
  run "$DAY"; t "a folder at $n is refused" eval '[ "$RC" -eq 3 ] && has "is not a plain file" && [ -d "$EV/$n" ]'
  /usr/bin/rmdir -- "$EV/$n"
done
t "the file refusals: no phone call, no before-file, no write" eval '[ "$(calls)" -eq 0 ] && [ "$(adbn)" -eq 0 ] && untouched'
XE=(FAKE_ADB_STATE=offline); run "$DAY"
t "a Fold not connected is refused" eval '[ "$RC" -eq 3 ] && has "REFUSED: the Fold is not connected: nothing was written or changed$" && untouched'
XE=(FAKE_SETTINGS_FAIL=1); run "$DAY"
t "a failed keys read is refused" eval '[ "$RC" -eq 3 ] && has "REFUSED: the TalkBack keys read is unparsable or a value is off restore-walk1\.sh.s allowlist: nothing was written or changed$" && untouched'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_CUT=1); run "$DAY"
t "a keys read that does not finish stops" eval '[ "$RC" -eq 4 ] && has "STOP: the TalkBack keys read did not finish: nothing was written or changed \(run it again\)$" && untouched'
phone 'com.example.owner/bad value' 0 "$SAMP" "$SAMC"; run "$DAY"
t "ALLOWLIST: a services value with a space: refused, no file, no write" eval '[ "$RC" -eq 3 ] && has "off restore-walk1\.sh.s allowlist" && untouched && [ "$(getkey enabled_accessibility_services)" = "com.example.owner/bad value" ]'
t "  ... output on the allowlist" allow "$TA"
phone UNSET "1'x" "$SAMP" "$SAMC"; run "$DAY"
t "ALLOWLIST: an accessibility_enabled value with a quote: refused, no file, no write" eval '[ "$RC" -eq 3 ] && untouched && [ "$(getkey accessibility_enabled)" = "1'\''x" ]'
printf -v LONG '%1025s' ''; LONG=${LONG// /a}
phone "$LONG" 0 "$SAMP" "$SAMC"; run "$DAY"
t "ALLOWLIST: a 1025-character value: refused, no file, no write" eval '[ "$RC" -eq 3 ] && untouched'
t "the read refusals: only the one read reached the phone (no side read)" eval '[ "$(order)" = "$(rd2 none none)" ]'

# --- a carriage return anywhere in the first read's raw answer is refused, never deleted (no file, no write)
phone "com.example.owner/.A${CR}B" 0 "$SAMP" "$SAMC"; run "$DAY"
t "CR: inside the services value: refused, no file, no write" eval '[ "$RC" -eq 3 ] && has "REFUSED: the TalkBack keys read holds a carriage return \(adb shell without a terminal sends none\): nothing was written or changed$" && untouched'
phone "null${CR}" 0 "$SAMP" "$SAMC"; run "$DAY"
t "CR: null plus a carriage return (deleting it would have recorded null): refused" eval '[ "$RC" -eq 3 ] && has "holds a carriage return" && untouched'
phone UNSET "0${CR}" "$SAMP" "$SAMC"; run "$DAY"
t "CR: after accessibility_enabled's value: refused" eval '[ "$RC" -eq 3 ] && has "holds a carriage return" && untouched'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_CRLF=1); run "$DAY"
t "CR: every line ending in a carriage return (a terminal's answer): refused" eval '[ "$RC" -eq 3 ] && has "holds a carriage return" && untouched'
t "CR: only the one read reached the phone, the phone unchanged" eval '[ "$(order)" = "$(rd2 none none)" ] && [ "$(getkey enabled_accessibility_services)" = null ] && [ "$(getkey accessibility_enabled)" = 0 ]'
t "  ... output on the allowlist" allow "$TA"

# --- another hand's before-file between the read and the rename (both checks), a failed create, the two syncs
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_PLANT_AT=1 FAKE_PLANT=before); run "$DAY"
t "PLANT at the read: refused at the check before the rename; that file kept, no temp, no write" eval '[ "$RC" -eq 3 ] && has "REFUSED: evidence/p0-talkback-before\.txt appeared meanwhile: a before-file is never overwritten: nothing was written or changed$" && [ "$(/usr/bin/cat "$EV/p0-talkback-before.txt")" = "another hand" ] && [ ! -e "$EV/p0-talkback-before.txt.new" ] && [ "$(puts)" -eq 0 ]'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_SYNC_PLANT=1); run "$DAY"
t "PLANT after that check (at the temp's sync): mv -n renames nothing; that file kept, no temp, no write" eval '[ "$RC" -eq 3 ] && has "REFUSED: the before-file.s temp could not be renamed into place \(a before-file is never overwritten\): nothing was written or changed$" && [ "$(/usr/bin/cat "$EV/p0-talkback-before.txt")" = "another hand" ] && [ ! -e "$EV/p0-talkback-before.txt.new" ] && [ "$(puts)" -eq 0 ]'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_PLANT_AT=1 FAKE_PLANT=tmplink); run "$DAY"
t "CREATE: a dangling link planted at the temp: the create fails, refused; the link kept, its target never made" eval '[ "$RC" -eq 3 ] && has "REFUSED: the before-file.s temp could not be written: nothing was written or changed$" && [ -L "$EV/p0-talkback-before.txt.new" ] && [ ! -e "$WK/nowhere-target" ] && [ ! -e "$EV/p0-talkback-before.txt" ] && [ "$(puts)" -eq 0 ]'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_SYNC_FAIL=tmp); run "$DAY"
t "SYNC: the temp's sync fails: refused, no temp, no file, no write" eval '[ "$RC" -eq 3 ] && has "REFUSED: the before-file.s temp could not be synced to disk: nothing was written or changed$" && untouched'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_SYNC_FAIL=final); run "$DAY"
t "SYNC: the before-file's sync fails: STOP, no key changed, the file stays whole" eval '[ "$RC" -eq 4 ] && has "STOP: evidence/p0-talkback-before\.txt could not be synced to disk: no key was changed; it stays, so a second run refuses: check it yourself \(restore-walk1\.sh finds both keys as before\)$" && [ "$(fsum "$EV/p0-talkback-before.txt")" = "$(shaof null 0)" ]'
t "ORDER sync fails: both reads and the two syncs, then nothing (no side file, no package read, no write)" eval '[ "$(order)" = "$(rd2 none none)$(rd3 none none)$(syncs)" ] && [ ! -e "$EV/p0-a11y-side-before.txt" ]'
t "  ... output on the allowlist" allow "$TA"

# --- the null case (Samsung's TalkBack): both files whole and synced first, the second read, then the writes
phone UNSET 0 "com.andvaripass.app $SAMP com.android.settings ${SAMP}2" "$USW $SAMC"
run "$DAY"; X=$(shaof null 0) Y=$(sha3 0 null null)
t "null: exit 0, the last line 'ended: a write was sent'" eval '[ "$RC" -eq 0 ] && [ "$(lastline)" = "ended: a write was sent" ]'
t "null: the before-file whole in restore's form, mode 600, no temp left" eval '[ ! -L "$EV/p0-talkback-before.txt" ] && [ "$(fsum "$EV/p0-talkback-before.txt")" = "$X" ] && [ "$(/usr/bin/stat -c %a "$EV/p0-talkback-before.txt")" = 600 ] && [ ! -e "$EV/p0-talkback-before.txt.new" ]'
t "SIDE null: the side before-file whole, its own file, mode 600, no side temp left" eval '[ ! -L "$EV/p0-a11y-side-before.txt" ] && [ "$(fsum "$EV/p0-a11y-side-before.txt")" = "$Y" ] && [ "$(/usr/bin/stat -c %a "$EV/p0-a11y-side-before.txt")" = 600 ] && [ ! -e "$EV/p0-a11y-side-before.txt.new" ]'
t "ORDER null: both reads, both files written and synced, the reads, the second read, then the writes" [ "$(order)" = "$(okorder "$X" "$Y")" ]
t "null: the phone holds Samsung's TalkBack and 1" eval '[ "$(getkey enabled_accessibility_services)" = "$SAMC" ] && [ "$(getkey accessibility_enabled)" = 1 ]'
t "null: the lines" eval 'has "before: the 2 TalkBack keys read, both on the allowlist \(enabled_accessibility_services: null; accessibility_enabled: a value\)$" && has "side keys: the 3 read before any write \(touch_exploration_enabled: a value; accessibility_button_targets: null; accessibility_shortcut_target_service: null\)$" && has "TalkBack packages: Samsung.s 1, Google.s 0; Samsung.s chosen: the only one of the 2 there$" && has "TalkBack service: the phone lists exactly one in Samsung.s package: $SAMC \(of 2 accessibility services\)$" && has "again: both TalkBack keys still as in the before-file, just before the first write$" && has "after: enabled_accessibility_services same as asked: yes$" && has "after: accessibility_enabled same as asked: yes$" && has "TalkBack is on: both keys same as asked$"'
t "null: the reminder and the before-file line" eval 'has "REMINDER: nothing is typed while TalkBack is on; TalkBack goes off by \./restore-walk1\.sh 2026-12-19$" && has "the before-file evidence/p0-talkback-before\.txt stays: \./restore-walk1\.sh 2026-12-19 can always run from it"'
t "null: output on the allowlist" allow "$TA"
N0=$(calls) A0=$(adbn) F0=$(fsum "$EV/p0-talkback-before.txt")
run "$DAY"
t "twice: refused, the before-file unchanged, no phone call" eval '[ "$RC" -eq 3 ] && has "already exists or is a symlink" && [ "$(fsum "$EV/p0-talkback-before.txt")" = "$F0" ] && [ "$(calls)" -eq "$N0" ] && [ "$(adbn)" -eq "$A0" ]'

# --- the empty case (Google's TalkBack, listed in its short form); both keys null; a leftover temp; the real sync
phone "" 0 "com.andvaripass.app $GOOP" "$GOOS $USW"
run "$DAY"; X=$(shaof "" 0)
t "empty: exit 0 with Google's TalkBack as listed (its short form, never expanded) and 1" eval '[ "$RC" -eq 0 ] && [ "$(getkey enabled_accessibility_services)" = "$GOOS" ] && [ "$(getkey accessibility_enabled)" = 1 ] && has "TalkBack service: the phone lists exactly one in Google.s package: $GOOS \(of 2 accessibility services\)$"'
t "empty: the before-file whole, the empty value kept empty" eval '[ "$(fsum "$EV/p0-talkback-before.txt")" = "$X" ] && [ "$(/usr/bin/sed -n 1p "$EV/p0-talkback-before.txt")" = "enabled_accessibility_services=" ]'
t "ORDER empty: both files whole and synced before the first write" [ "$(order)" = "$(okorder "$X" "$Y")" ]
t "empty: the lines" eval 'has "\(enabled_accessibility_services: empty; accessibility_enabled: a value\)$" && has "TalkBack packages: Samsung.s 0, Google.s 1; Google.s chosen: the only one of the 2 there$" && has "TalkBack is on: both keys same as asked$"'
t "empty: output on the allowlist" allow "$TA"
phone UNSET UNSET "$SAMP" "$SAMC"; run "$DAY"
t "both keys null: exit 0, the file holds null twice" eval '[ "$RC" -eq 0 ] && [ "$(fsum "$EV/p0-talkback-before.txt")" = "$(shaof null null)" ] && has "accessibility_enabled: null\)$"'
for n in p0-talkback-before.txt.new p0-a11y-side-before.txt.new; do
  phone UNSET 0 "$SAMP" "$SAMC"
  printf 'leftover\n' > "$EV/$n"
  run "$DAY"; nr=${n//./[.]}
  t "a leftover plain $n is removed by its path, then the run goes on" eval '[ "$RC" -eq 0 ] && has "a leftover evidence/$nr \(a run cut before its rename: no key was changed\) was removed by its literal path$" && [ "$(fsum "$EV/p0-talkback-before.txt")" = "$(shaof null 0)" ] && [ "$(fsum "$EV/p0-a11y-side-before.txt")" = "$Y" ] && [ ! -e "$EV/$n" ]'
done
phone UNSET 0 "$SAMP" "$SAMC"; runreal "$DAY"
t "the real /usr/bin/sync takes both temps, both files and evidence/: exit 0" eval '[ "$RC" -eq 0 ] && [ "$(fsum "$EV/p0-talkback-before.txt")" = "$(shaof null 0)" ] && [ "$(fsum "$EV/p0-a11y-side-before.txt")" = "$Y" ] && nofix "sync " "$PH/order.log"'

# --- the side keys: a value that cannot be compared becomes the marker and never blocks the walk
phone UNSET 0 "$SAMP" "$SAMC"; sides 0 'com.example.owner/bad side' UNSET; run "$DAY"
t "SIDE: a value off the allowlist: the marker in the side file, the walk goes on (exit 0)" eval '[ "$RC" -eq 0 ] && [ "$(fsum "$EV/p0-a11y-side-before.txt")" = "$(sha3 0 "$NC" null)" ] && has "accessibility_button_targets: not comparable;"'
t "SIDE: that value kept nowhere: not in the side file, any output or RESULT.md" eval 'nofix "bad side" "$EV/p0-a11y-side-before.txt" && nofix "bad side" "$WK/all-output.txt" && nofix "bad side" "$RUNF/RESULT.md"'
phone UNSET 0 "$SAMP" "$SAMC"; sides "1${CR}" UNSET UNSET; run "$DAY"
t "SIDE: a carriage return in a side value: the marker, exit 0" eval '[ "$RC" -eq 0 ] && [ "$(fsum "$EV/p0-a11y-side-before.txt")" = "$(sha3 "$NC" null null)" ]'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_GET_FAIL_KEY=accessibility_shortcut_target_service); run "$DAY"
t "SIDE: a failed side get: the marker, exit 0" eval '[ "$RC" -eq 0 ] && [ "$(fsum "$EV/p0-a11y-side-before.txt")" = "$(sha3 0 null "$NC")" ]'
phone UNSET 0 "$SAMP" "$SAMC"; sides 0 "$(printf 'twoline-A\ntwoline-B')" UNSET; run "$DAY"
t "SIDE: a value with a newline (4 lines back): all 3 the marker, exit 0" eval '[ "$RC" -eq 0 ] && [ "$(fsum "$EV/p0-a11y-side-before.txt")" = "$(sha3 "$NC" "$NC" "$NC")" ] && nofix twoline "$EV/p0-a11y-side-before.txt"'
t "  ... output on the allowlist" allow "$TA"
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_CUT=2); run "$DAY"
t "SIDE: the side read cut: STOP, nothing written (run it again)" eval '[ "$RC" -eq 4 ] && has "STOP: the side keys read did not finish: nothing was written or changed \(run it again\)$" && untouched'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_SYNC_FAIL=side-tmp); run "$DAY"
t "SIDE: the side temp's sync fails: refused, the before-file stays, no side file, no write" eval '[ "$RC" -eq 3 ] && has "REFUSED: the side before-file.s temp could not be synced to disk: nothing was changed on the phone$" && [ -f "$EV/p0-talkback-before.txt" ] && [ ! -e "$EV/p0-a11y-side-before.txt" ] && [ ! -e "$EV/p0-a11y-side-before.txt.new" ] && [ "$(puts)" -eq 0 ] && [ "$(lastline)" = "ended: no key was changed (no write was sent)" ]'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_SYNC_FAIL=side-final); run "$DAY"
t "SIDE: the side before-file's sync fails: STOP, both files stay, no write" eval '[ "$RC" -eq 4 ] && has "STOP: evidence/p0-a11y-side-before\.txt could not be synced to disk: nothing was changed on the phone$" && [ "$(fsum "$EV/p0-a11y-side-before.txt")" = "$Y" ] && [ "$(puts)" -eq 0 ]'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_SYNC_PLANT=side); run "$DAY"
t "SIDE: another hand's side file at the side temp's sync: mv -n renames nothing; that file kept, no write" eval '[ "$RC" -eq 3 ] && has "REFUSED: the side before-file.s temp could not be renamed into place \(a before-file is never overwritten\): nothing was changed on the phone$" && [ "$(/usr/bin/cat "$EV/p0-a11y-side-before.txt")" = "another hand" ] && [ ! -e "$EV/p0-a11y-side-before.txt.new" ] && [ "$(puts)" -eq 0 ]'
t "  ... output on the allowlist" allow "$TA"

# --- another service already on: refused AFTER both files are written whole; no package read, no write
phone "$OTHER" 1 "$SAMP" "$SAMC"; run "$DAY"; X=$(shaof "$OTHER" 1)
t "another service: refused after the files, check it yourself" eval '[ "$RC" -eq 3 ] && has "REFUSED: another accessibility service is already on \(enabled_accessibility_services was neither null nor empty\): TalkBack is not added beside it; check it yourself: nothing was changed on the phone$"'
t "  ... the file whole, holding that value exactly" [ "$(fsum "$EV/p0-talkback-before.txt")" = "$X" ]
t "ORDER another service: both reads, both files written and synced, then nothing" [ "$(order)" = "$(pre)" ]
t "  ... the phone unchanged" eval '[ "$(getkey enabled_accessibility_services)" = "$OTHER" ] && [ "$(getkey accessibility_enabled)" = 1 ]'
t "  ... the before-file line, no reminder, the last line 'ended: no key was changed (no write was sent)'" eval 'has "the before-file evidence/p0-talkback-before\.txt stays" && ! has REMINDER && [ "$(lastline)" = "ended: no key was changed (no write was sent)" ]'
t "  ... output on the allowlist" allow "$TA"
phone 'com.example.a/.A:com.example.b/com.example.b.B$C' 1 "$SAMP" "$SAMC"; run "$DAY"
t "two services (a colon list): refused the same way, no write" eval '[ "$RC" -eq 3 ] && has "another accessibility service is already on" && [ "$(puts)" -eq 0 ] && [ -f "$EV/p0-talkback-before.txt" ]'

# --- TalkBack's package (system packages only) and service, by count only: refused after the files, no write
phone UNSET 0 "com.andvaripass.app com.android.settings" "$SAMC"; run "$DAY"
t "no TalkBack package: refused, the file kept, no write" eval '[ "$RC" -eq 3 ] && has "TalkBack packages: Samsung.s 0, Google.s 0" && has "REFUSED: TalkBack.s package is not there exactly once \(0 of the 2 known\): check it yourself: nothing was changed on the phone$" && [ "$(puts)" -eq 0 ] && [ -f "$EV/p0-talkback-before.txt" ] && has "stays"'
t "  ... (0 and 0): the line says none chosen; no service read; the keys as before" eval 'has "TalkBack packages: Samsung.s 0, Google.s 0; none chosen$" && nofix query-services "$PH/order.log" && [ "$(getkey enabled_accessibility_services)" = null ] && [ "$(getkey accessibility_enabled)" = 0 ]'
phone UNSET 0 "com.andvaripass.app com.android.settings" "$SAMC" "$SAMP"; run "$DAY"
t "Samsung's TalkBack sideloaded only (not a system package): refused, no write" eval '[ "$RC" -eq 3 ] && has "TalkBack packages: Samsung.s 0, Google.s 0" && [ "$(puts)" -eq 0 ] && /usr/bin/grep -q "^pm-list-system " "$PH/order.log" && nofix pm-list-all "$PH/order.log"'
phone UNSET 0 "$SAMP" "$SAMC $GOOS" "$GOOP"; run "$DAY"
t "a sideloaded Google TalkBack beside the system Samsung one is not counted: Samsung's used" eval '[ "$RC" -eq 0 ] && has "Samsung.s 1, Google.s 0" && [ "$(getkey enabled_accessibility_services)" = "$SAMC" ]'
# both known packages system, as on the Fold (Android 17): Samsung's, the phone's own
phone UNSET 0 "$SAMP $GOOP" "$SAMC $GOOS"; run "$DAY"; X=$(shaof null 0) Y=$(sha3 0 null null)
t "BOTH system: Samsung's component written and read back, exit 0, 'ended: a write was sent' last" eval '[ "$RC" -eq 0 ] && [ "$(getkey enabled_accessibility_services)" = "$SAMC" ] && [ "$(getkey accessibility_enabled)" = 1 ] && has "after: enabled_accessibility_services same as asked: yes$" && has "after: accessibility_enabled same as asked: yes$" && has "TalkBack is on: both keys same as asked$" && [ "$(lastline)" = "ended: a write was sent" ]'
t "BOTH: the package line says Samsung's was chosen and why" has "TalkBack packages: Samsung.s 1, Google.s 1; Samsung.s chosen: both are system packages: Samsung.s, the phone.s own$"
t "ORDER BOTH: both files whole and synced, then the package and service reads, the second read, the writes" [ "$(order)" = "$(okorder "$X" "$Y")" ]
t "  ... output on the allowlist" allow "$TA"
phone UNSET 0 "$SAMP $GOOP" "$GOOS"; run "$DAY"
t "BOTH, only Google's service listed: refused (only Samsung's package, the chosen one, comes back: 0 lines), no write" eval '[ "$RC" -eq 3 ] && has "Samsung.s 1, Google.s 1; Samsung.s chosen: both are system packages" && has "REFUSED: TalkBack.s service is not listed exactly once \(0 of the phone.s 1 accessibility services in its package\): check it yourself: nothing was changed on the phone$" && [ "$(puts)" -eq 0 ] && [ "$(getkey enabled_accessibility_services)" = null ] && [ "$(getkey accessibility_enabled)" = 0 ]'
for cn in 2:0 0:2 2:1 1:2; do   # a count of 2: refused whatever the other count, before the service read
  sa=${cn%:*} gb=${cn#*:} pl=""
  for ((ki = 0; ki < sa; ki++)); do pl="$pl $SAMP"; done
  for ((ki = 0; ki < gb; ki++)); do pl="$pl $GOOP"; done
  phone UNSET 0 "$pl" "$SAMC $GOOS"; run "$DAY"
  t "a count of 2 (Samsung's $sa, Google's $gb): refused, no service read, no write, the keys as before" eval '[ "$RC" -eq 3 ] && has "TalkBack packages: Samsung.s $sa, Google.s $gb; none chosen$" && has "REFUSED: TalkBack.s package is not there exactly once \($((sa + gb)) of the 2 known\): check it yourself: nothing was changed on the phone$" && [ "$(puts)" -eq 0 ] && nofix query-services "$PH/order.log" && [ "$(getkey enabled_accessibility_services)" = null ] && [ "$(getkey accessibility_enabled)" = 0 ] && allow "$TA"'
done
phone UNSET 0 "${SAMP}2 ${GOOP}.extra" "$SAMC"; run "$DAY"
t "near names are not counted (exact lines)" eval '[ "$RC" -eq 3 ] && has "Samsung.s 0, Google.s 0" && [ "$(puts)" -eq 0 ]'
phone UNSET 0 "$SAMP" "$USW"; run "$DAY"
t "the service not listed in the package: refused, no write" eval '[ "$RC" -eq 3 ] && has "REFUSED: TalkBack.s service is not listed exactly once \(0 of the phone.s 1 accessibility services in its package\): check it yourself: nothing was changed on the phone$" && [ "$(puts)" -eq 0 ]'
phone UNSET 0 "$SAMP" ""; run "$DAY"
t "no services (the phone's one line No services found): refused, no write" eval '[ "$RC" -eq 3 ] && has "\(0 of the phone.s 1 accessibility services in its package\)" && [ "$(puts)" -eq 0 ]'
phone UNSET 0 "$GOOP" "$SAMC"; run "$DAY"
t "Google's package with only Samsung's service: refused" eval '[ "$RC" -eq 3 ] && has "\(0 of the phone.s 1 accessibility services in its package\)" && [ "$(puts)" -eq 0 ]'
phone UNSET 0 "$GOOP" "$GOOC $GOOS"; run "$DAY"
t "the service listed twice (full and short form): refused" eval '[ "$RC" -eq 3 ] && has "\(2 of the phone.s 2 accessibility services in its package\)" && [ "$(puts)" -eq 0 ]'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_PM=fail); run "$DAY"
t "a failed package read: refused, no write" eval '[ "$RC" -eq 3 ] && has "REFUSED: the package read failed or is unparsable: nothing was changed on the phone$" && [ "$(puts)" -eq 0 ]'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_CMD=fail); run "$DAY"
t "a failed service read: refused, no write" eval '[ "$RC" -eq 3 ] && has "REFUSED: the service read failed or is unparsable" && [ "$(puts)" -eq 0 ]'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_CUT=3); run "$DAY"
t "a package read that does not finish: STOP, the file kept, no write" eval '[ "$RC" -eq 4 ] && has "STOP: the package read did not finish: nothing was changed on the phone$" && [ -f "$EV/p0-talkback-before.txt" ] && [ "$(puts)" -eq 0 ] && has "stays" && ! has REMINDER'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_CUT=4); run "$DAY"
t "a service read that does not finish: STOP, no write" eval '[ "$RC" -eq 4 ] && has "STOP: the service read did not finish" && [ "$(puts)" -eq 0 ]'
t "  ... output on the allowlist" allow "$TA"

# --- the listed component: the one line the phone lists in the chosen package, exactly as
#     listed, never a guess; n and that package's lines come back, nothing else of the list
lastput() {   # lastput <component>: the last write of enabled_accessibility_services in adb's argv sent exactly it
  [ "$(/usr/bin/grep -F -e 'settings put secure enabled_accessibility_services ' "$WK/adb.log" | /usr/bin/tail -n 1)" = "-s 192.0.2.10:5555 shell settings put secure enabled_accessibility_services '$1' >/dev/null 2>&1; echo rc:\$?; echo walk1-end" ]
}
phone UNSET 0 "$SAMP" "$USW $SAML $GOOS"; run "$DAY"
t "LISTED full form: Samsung's one listed line put exactly as listed, read back, exit 0" eval '[ "$RC" -eq 0 ] && [ "$(getkey enabled_accessibility_services)" = "$SAML" ] && [ "$(getkey accessibility_enabled)" = 1 ] && has "TalkBack service: the phone lists exactly one in Samsung.s package: $SAML \(of 3 accessibility services\)$" && has "after: enabled_accessibility_services same as asked: yes$" && lastput "$SAML"'
t "  ... output on the allowlist" allow "$TA"
phone UNSET 0 "$SAMP" "$SAMS $USW"; run "$DAY"
t "LISTED short form: Samsung's pkg/.TalkBackService put as that short string, never expanded, exit 0" eval '[ "$RC" -eq 0 ] && [ "$(getkey enabled_accessibility_services)" = "$SAMS" ] && has "TalkBack service: the phone lists exactly one in Samsung.s package: $SAMS \(of 2 accessibility services\)$" && lastput "$SAMS"'
phone UNSET 0 "$SAMP" ""; printf '%s\n\n%s\n\n' "$USW" "$GOOS" > "$PH/services"; run "$DAY"
t "LISTED: no line in Samsung's package (n 2, blank lines not counted): refused, counts only, no write, the keys as before" eval '[ "$RC" -eq 3 ] && has "REFUSED: TalkBack.s service is not listed exactly once \(0 of the phone.s 2 accessibility services in its package\): check it yourself: nothing was changed on the phone$" && [ "$(puts)" -eq 0 ] && [ "$(getkey enabled_accessibility_services)" = null ] && [ "$(getkey accessibility_enabled)" = 0 ] && [ "$(lastline)" = "ended: no key was changed (no write was sent)" ]'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_CMD=empty); run "$DAY"
t "LISTED: an empty list (n:0): refused, no write" eval '[ "$RC" -eq 3 ] && has "REFUSED: TalkBack.s service is not listed exactly once \(0 of the phone.s 0 accessibility services in its package\): check it yourself: nothing was changed on the phone$" && [ "$(puts)" -eq 0 ]'
phone UNSET 0 "$SAMP" "$SAMC $USW $SAMS"; run "$DAY"
t "LISTED: 2 lines in Samsung's package: refused, no write" eval '[ "$RC" -eq 3 ] && has "REFUSED: TalkBack.s service is not listed exactly once \(2 of the phone.s 3 accessibility services in its package\): check it yourself: nothing was changed on the phone$" && [ "$(puts)" -eq 0 ] && [ "$(getkey enabled_accessibility_services)" = null ]'
for bl in "$SAMP/.Talk Back" "$SAMP/.TalkBack'x" "$SAMP/.TalkBack:x" "$SAMP/.TalkBack-x" "$SAMP/.TalkBack;x" "$SAMP/" "$SAMP/.$LONG"; do
  phone UNSET 0 "$SAMP" "$USW"; printf '%s\n' "$bl" >> "$PH/services"; run "$DAY"
  t "LISTED: a Samsung line off the allowlist (${#bl} chars): refused, counts only, the line never printed, no write" eval '[ "$RC" -eq 3 ] && has "REFUSED: a line listed in TalkBack.s package is off the component allowlist \(1 of the phone.s 2 accessibility services in its package\): check it yourself: nothing was changed on the phone$" && [ "$(puts)" -eq 0 ] && [ "$(getkey enabled_accessibility_services)" = null ] && ! has "TalkBack service: the phone lists" && ! has "accessibility\.talkback|Talk Back" && allow "$TA"'
done
phone UNSET 0 "$SAMP" "$USW"; printf '%s\r\n' "$SAMS" >> "$PH/services"; run "$DAY"
t "LISTED CR: a Samsung line holding a carriage return: refused (never deleted), nothing written, the keys as before" eval '[ "$RC" -eq 3 ] && has "REFUSED: the service read holds a carriage return \(adb shell without a terminal sends none\): check it yourself: nothing was changed on the phone$" && [ "$(puts)" -eq 0 ] && [ "$(getkey enabled_accessibility_services)" = null ] && [ "$(getkey accessibility_enabled)" = 0 ] && ! has "TalkBack service: the phone lists" && [ "$(lastline)" = "ended: no key was changed (no write was sent)" ] && allow "$TA"'
phone UNSET 0 "com.andvaripass.app $GOOP" "$USW $GOOC"; run "$DAY"
t "LISTED: only Google's package: Google's one listed line (full form) put exactly, exit 0" eval '[ "$RC" -eq 0 ] && [ "$(getkey enabled_accessibility_services)" = "$GOOC" ] && has "TalkBack packages: Samsung.s 0, Google.s 1; Google.s chosen" && has "TalkBack service: the phone lists exactly one in Google.s package: $GOOC \(of 2 accessibility services\)$" && lastput "$GOOC"'
phone UNSET 0 "$SAMP $GOOP" "$GOOS $USW $SAMC $GOOC"; run "$DAY"
t "LISTED BOTH: Samsung's one line used; Google's 2 lines never come back (one would fail Samsung's form and refuse)" eval '[ "$RC" -eq 0 ] && [ "$(getkey enabled_accessibility_services)" = "$SAMC" ] && has "TalkBack service: the phone lists exactly one in Samsung.s package: $SAMC \(of 4 accessibility services\)$" && ! has "com\.google" && lastput "$SAMC"'
phone UNSET 0 "$SAMP" "comXsamsung.android.accessibility.talkback/.TalkBackService com.samsung.android.accessibilityXtalkback/.X ${SAMP}2/.X x$SAMS $SAMS"; run "$DAY"
t "LISTED: the prefix fixed at the line start, dots literal: 4 look-alikes not counted, the one real line used" eval '[ "$RC" -eq 0 ] && [ "$(getkey enabled_accessibility_services)" = "$SAMS" ] && has "package: $SAMS \(of 5 accessibility services\)$" && lastput "$SAMS"'
t "  ... output on the allowlist" allow "$TA"

# --- the second read just before the first write: a key that changed, a carriage return, a cut
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_SET_AT=5 FAKE_SET_KEY=enabled_accessibility_services "FAKE_SET_VAL=$OTHER"); run "$DAY"
t "second read: another service turned on before the first write: STOP, no write, the file holds the first read" eval '[ "$RC" -eq 4 ] && has "STOP: a TalkBack key changed since the first read \(the before-file holds the first read, which restore-walk1\.sh would put back\): check it yourself: nothing was changed on the phone$" && [ "$(puts)" -eq 0 ] && [ "$(fsum "$EV/p0-talkback-before.txt")" = "$(shaof null 0)" ] && [ "$(getkey enabled_accessibility_services)" = "$OTHER" ] && has stays && ! has REMINDER'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_SET_AT=5 FAKE_SET_KEY=accessibility_enabled FAKE_SET_VAL=1); run "$DAY"
t "second read: accessibility_enabled changed before the first write: STOP, no write" eval '[ "$RC" -eq 4 ] && has "a TalkBack key changed since the first read" && [ "$(puts)" -eq 0 ]'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_SET_AT=5 FAKE_SET_KEY=accessibility_enabled "FAKE_SET_VAL=0$CR"); run "$DAY"
t "second read and CR: a carriage return in the second read: STOP, no write" eval '[ "$RC" -eq 4 ] && has "STOP: the second TalkBack keys read holds a carriage return: nothing was changed on the phone$" && [ "$(puts)" -eq 0 ]'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_CUT=5); run "$DAY"
t "second read: the second read cut: STOP, no write" eval '[ "$RC" -eq 4 ] && has "STOP: the second TalkBack keys read did not finish: nothing was changed on the phone$" && [ "$(puts)" -eq 0 ]'
t "  ... output on the allowlist" allow "$TA"

# --- the writes: one that does not read back, cut connections; the before-file always kept
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_SETTINGS_STUCK=enabled_accessibility_services); run "$DAY"
t "READ-BACK: a write that does not read back: exit 1, no for that key" eval '[ "$RC" -eq 1 ] && has "after: enabled_accessibility_services same as asked: no$" && has "after: accessibility_enabled same as asked: yes$" && has "a key is not as asked: run \./restore-walk1\.sh 2026-12-19 now \(nothing more is changed here\)$"'
t "  ... the file kept whole, the reminder, the before-file line, 'ended: a write was sent'" eval '[ "$(fsum "$EV/p0-talkback-before.txt")" = "$(shaof null 0)" ] && has REMINDER && has "stays: \./restore-walk1\.sh" && [ "$(lastline)" = "ended: a write was sent" ]'
t "  ... output on the allowlist" allow "$TA"
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_SETTINGS_STUCK=accessibility_enabled); run "$DAY"
t "READ-BACK: accessibility_enabled not read back: exit 1" eval '[ "$RC" -eq 1 ] && has "after: accessibility_enabled same as asked: no$" && has "after: enabled_accessibility_services same as asked: yes$" && [ -f "$EV/p0-talkback-before.txt" ]'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_CUT=6); run "$DAY"
t "the first write cut: STOP, TalkBack may be on, the file kept" eval '[ "$RC" -eq 4 ] && has "STOP: enabled_accessibility_services: the write did not finish: TalkBack may be on: run \./restore-walk1\.sh 2026-12-19 now$" && has REMINDER && has stays && [ "$(fsum "$EV/p0-talkback-before.txt")" = "$(shaof null 0)" ] && [ "$(lastline)" = "ended: a write was sent" ]'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_CUT=7); run "$DAY"
t "the second write cut: STOP, the file kept" eval '[ "$RC" -eq 4 ] && has "STOP: accessibility_enabled: the write did not finish: TalkBack may be on" && [ -f "$EV/p0-talkback-before.txt" ]'
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_CUT=8); run "$DAY"
t "the read-back cut: STOP, the file kept" eval '[ "$RC" -eq 4 ] && has "STOP: the read after the writes did not finish: TalkBack may be on" && has stays && [ -f "$EV/p0-talkback-before.txt" ]'
t "  ... output on the allowlist" allow "$TA"

# --- tb-side-check.sh: same, differs, not comparable; never a write
phone UNSET 0 "$SAMP" "$SAMC"; runx tb-side-check.sh "$DAY"
t "SIDE-CHECK: no side before-file: refused, nothing compared, no phone call" eval '[ "$RC" -eq 3 ] && has "REFUSED: evidence/p0-a11y-side-before\.txt is missing, a symlink or malformed: nothing was compared$" && [ "$(calls)" -eq 0 ]'
run "$DAY"; X=$(shaof null 0)
t "SIDE-CHECK setup: tb-on.sh exit 0" [ "$RC" -eq 0 ]
calls0; runx tb-side-check.sh "$DAY"
t "SIDE-CHECK: all 3 same: exit 0, the count, no NOTE" eval '[ "$RC" -eq 0 ] && has "\] touch_exploration_enabled: same$" && has "\] accessibility_button_targets: same$" && has "\] accessibility_shortcut_target_service: same$" && has "side check: 3 same, 0 differ, 0 not comparable \(of 3\)$" && ! has NOTE'
t "SIDE-CHECK: only its one read, no write" [ "$(order)" = "$(rd3 "$X" "$Y")" ]
t "  ... output on the allowlist" allow "$CA"
setkey touch_exploration_enabled 1; calls0; runx tb-side-check.sh "$DAY"
t "SIDE-CHECK: differs: exit 1, the NOTE check it yourself; no write, the key left as it is" eval '[ "$RC" -eq 1 ] && has "\] touch_exploration_enabled: differs$" && has "side check: 2 same, 1 differ, 0 not comparable \(of 3\)$" && has "NOTE: a side key differs from before TalkBack: check it yourself; nothing is put back here$" && [ "$(puts)" -eq 0 ] && [ "$(getkey touch_exploration_enabled)" = 1 ]'
t "  ... output on the allowlist" allow "$CA"
setkey touch_exploration_enabled "0${CR}"; calls0; runx tb-side-check.sh "$DAY"
t "SIDE-CHECK: a carriage return now: not comparable, exit 1, no write" eval '[ "$RC" -eq 1 ] && has "\] touch_exploration_enabled: not comparable$" && has "NOTE: a side key is not comparable: check it yourself; nothing is put back here$" && [ "$(puts)" -eq 0 ]'
setkey touch_exploration_enabled 'bad side'; calls0; runx tb-side-check.sh "$DAY"
t "SIDE-CHECK: a value off the allowlist now: not comparable" eval '[ "$RC" -eq 1 ] && has "\] touch_exploration_enabled: not comparable$" && [ "$(puts)" -eq 0 ]'
setkey touch_exploration_enabled 0; calls0; XE=(FAKE_GET_FAIL_KEY=accessibility_button_targets); runx tb-side-check.sh "$DAY"
t "SIDE-CHECK: a failed get now: not comparable; the others same" eval '[ "$RC" -eq 1 ] && has "\] accessibility_button_targets: not comparable$" && has "\] touch_exploration_enabled: same$" && has "side check: 2 same, 0 differ, 1 not comparable"'
calls0; XE=(FAKE_CUT=1); runx tb-side-check.sh "$DAY"
t "SIDE-CHECK: the read cut: STOP, nothing compared" eval '[ "$RC" -eq 4 ] && has "STOP: the side keys read did not finish: nothing was compared \(run it again\)$"'
F0=$(fsum "$EV/p0-a11y-side-before.txt")
printf 'touch_exploration_enabled=%s\naccessibility_button_targets=null\naccessibility_shortcut_target_service=null\n' "$NC" > "$EV/p0-a11y-side-before.txt"
calls0; runx tb-side-check.sh "$DAY"
t "SIDE-CHECK: the marker in the side before-file: not comparable, whatever is read now" eval '[ "$RC" -eq 1 ] && has "\] touch_exploration_enabled: not comparable$" && has "side check: 2 same, 0 differ, 1 not comparable"'
printf 'touch_exploration_enabled=0\naccessibility_button_targets=null\n' > "$EV/p0-a11y-side-before.txt"
calls0; runx tb-side-check.sh "$DAY"
t "SIDE-CHECK: a malformed side before-file (2 lines): refused, no phone call" eval '[ "$RC" -eq 3 ] && has "is missing, a symlink or malformed: nothing was compared$" && [ "$(calls)" -eq 0 ]'
/usr/bin/rm -f -- "$EV/p0-a11y-side-before.txt"; /usr/bin/ln -s "$WK/outside-target" "$EV/p0-a11y-side-before.txt"
calls0; runx tb-side-check.sh "$DAY"
t "LINK: a symlinked side before-file: refused, the target kept" eval '[ "$RC" -eq 3 ] && has "is missing, a symlink or malformed" && [ "$(/usr/bin/cat "$WK/outside-target")" = outside ]'
t "SIDE-CHECK: RESULT.md holds its heading" /usr/bin/grep -q -E '^## TalkBack side check \(tb-side-check\.sh sha256 [0-9a-f]{64}, ' "$RUNF/RESULT.md"
t "  ... output on the allowlist" allow "$CA"

# --- tb-aside.sh: the yes, each refusal, planted stamped names, links
phone UNSET 0 "$SAMP" "$SAMC"; aside "$AS" "$DAY"
t "ASIDE: no before-file: refused, nothing moved" eval '[ "$RC" -eq 3 ] && has "REFUSED: evidence/p0-talkback-before\.txt is missing, a symlink or malformed: nothing was moved$"'
run "$DAY"
t "ASIDE setup: tb-on.sh exit 0 (a write was sent)" [ "$RC" -eq 0 ]
calls0; aside "$AS" "$DAY"
t "ASIDE: after a write: refused, restore runs; nothing moved, no phone call" eval '[ "$RC" -eq 3 ] && has "REFUSED: the last TalkBack on run sent a write: \./restore-walk1\.sh 2026-12-19 runs \(it puts both keys back\); decide yourself whether to retry: nothing was moved$" && [ -f "$EV/p0-talkback-before.txt" ] && [ -f "$EV/p0-a11y-side-before.txt" ] && [ ! -e "$(asd talkback "$AS")" ] && [ "$(calls)" -eq 0 ]'
phone UNSET 0 "com.andvaripass.app" "$SAMC"; run "$DAY"
t "ASIDE setup: tb-on.sh refused with no key changed; its last line says so" eval '[ "$RC" -eq 3 ] && [ "$(lastline)" = "ended: no key was changed (no write was sent)" ]'
XM=$(fsum "$EV/p0-talkback-before.txt") XS=$(fsum "$EV/p0-a11y-side-before.txt")
run "$DAY"
t "ASIDE setup: a second tb-on.sh refused at its first step (it writes no before-file, so its section is skipped)" eval '[ "$RC" -eq 3 ] && has "already exists or is a symlink"'
calls0; aside "$AS" "$DAY"
t "ASIDE yes: exit 0; the proof line and the fresh read named" eval '[ "$RC" -eq 0 ] && has "the proof: the last TalkBack on run past its first step wrote the before-file and ended with its line .ended: no key was changed \(no write was sent\).; it holds no write line and no stop for a key that changed between reads$" && has "fresh read: both TalkBack keys equal the before-file exactly$" && has "a retry of \./tb-on\.sh 2026-12-19 may run$"'
t "ASIDE yes: both moved to their stamped names unchanged; nothing left, nothing deleted" eval '[ "$(fsum "$(asd talkback "$AS")")" = "$XM" ] && [ "$(fsum "$(asd a11y-side "$AS")")" = "$XS" ] && [ ! -e "$EV/p0-talkback-before.txt" ] && [ ! -e "$EV/p0-a11y-side-before.txt" ]'
t "ASIDE yes: one read, no write" eval '[ "$(calls)" -eq 2 ] && [ "$(puts)" -eq 0 ]'
t "  ... output on the allowlist" allow "$AA"
printf '%s\n' "$SAMP" > "$PH/system"; calls0; run "$DAY"
t "ASIDE yes: the retry of tb-on.sh then runs (exit 0)" [ "$RC" -eq 0 ]
phone UNSET 0 "com.andvaripass.app" "$SAMC"; run "$DAY"
/usr/bin/sed -i '$d' "$RUNF/RESULT.md"
calls0; aside "$AS2" "$DAY"
t "ASIDE: that run's ended line absent: refused (unknown), nothing moved, no phone call" eval '[ "$RC" -eq 3 ] && has "has no line .ended: no key was changed \(no write was sent\).: whether a write was sent is unknown: stop and check it yourself: nothing was moved$" && [ -f "$EV/p0-talkback-before.txt" ] && [ "$(calls)" -eq 0 ]'
printf 'another hand\n' > "$(asd talkback "$AS2")"
calls0; aside "$AS2" "$DAY"
t "ASIDE: a planted stamped name: refused before anything, that file kept" eval '[ "$RC" -eq 3 ] && has "REFUSED: the stamped name evidence/p0-talkback-before\.txt\.aside-20261219-120001 already exists: nothing is overwritten: nothing was moved$" && [ "$(/usr/bin/cat "$(asd talkback "$AS2")")" = "another hand" ] && [ -f "$EV/p0-talkback-before.txt" ]'
/usr/bin/rm -f -- "$(asd talkback "$AS2")"
/usr/bin/ln -s "$WK/outside-target" "$(asd a11y-side "$AS2")"
calls0; aside "$AS2" "$DAY"
t "LINK: a symlink at the side's stamped name: refused, its target kept" eval '[ "$RC" -eq 3 ] && has "already exists: nothing is overwritten" && [ "$(/usr/bin/cat "$WK/outside-target")" = outside ]'
/usr/bin/rm -f -- "$(asd a11y-side "$AS2")"
phone UNSET 0 "com.andvaripass.app" "$SAMC"; run "$DAY"
/usr/bin/mv "$EV/p0-a11y-side-before.txt" "$WK/kept-file"; /usr/bin/ln -s "$WK/kept-file" "$EV/p0-a11y-side-before.txt"
calls0; aside "$AS2" "$DAY"
t "LINK: a symlinked side before-file: refused, nothing moved" eval '[ "$RC" -eq 3 ] && has "evidence/p0-a11y-side-before\.txt is a symlink or not a plain file" && [ -f "$EV/p0-talkback-before.txt" ]'
/usr/bin/rm -f -- "$EV/p0-a11y-side-before.txt"; /usr/bin/mv "$WK/kept-file" "$EV/p0-a11y-side-before.txt"
/usr/bin/mv "$EV/p0-talkback-before.txt" "$WK/kept-file"; /usr/bin/ln -s "$WK/kept-file" "$EV/p0-talkback-before.txt"
calls0; aside "$AS2" "$DAY"
t "LINK: a symlinked before-file: refused, nothing moved" eval '[ "$RC" -eq 3 ] && has "evidence/p0-talkback-before\.txt is missing, a symlink or malformed"'
/usr/bin/rm -f -- "$EV/p0-talkback-before.txt"; /usr/bin/mv "$WK/kept-file" "$EV/p0-talkback-before.txt"
calls0; XE=(FAKE_PLANT_AT=1 FAKE_PLANT=asideside "FAKE_PLANT_STAMP=$AS3"); aside "$AS3" "$DAY"
t "MV -N: the side's stamped name appears during the read: mv -n keeps it; refused, both files in place" eval '[ "$RC" -eq 3 ] && has "REFUSED: evidence/p0-a11y-side-before\.txt could not be moved aside \(nothing is overwritten\): nothing was moved$" && [ "$(/usr/bin/cat "$(asd a11y-side "$AS3")")" = "another hand" ] && [ -f "$EV/p0-a11y-side-before.txt" ] && [ -f "$EV/p0-talkback-before.txt" ]'
calls0; XE=(FAKE_PLANT_AT=1 FAKE_PLANT=asidemain "FAKE_PLANT_STAMP=$AS4"); aside "$AS4" "$DAY"
t "MV -N: the before-file's stamped name appears during the read: the side moved, the before-file kept: STOP" eval '[ "$RC" -eq 4 ] && has "STOP: the side before-file was moved aside but evidence/p0-talkback-before\.txt was not: run \./tb-aside\.sh 2026-12-19 again$" && [ "$(/usr/bin/cat "$(asd talkback "$AS4")")" = "another hand" ] && [ -f "$(asd a11y-side "$AS4")" ] && [ -f "$EV/p0-talkback-before.txt" ]'
calls0; aside "$AS2" "$DAY"
t "MV -N: run again: the before-file moved aside alone (exit 0)" eval '[ "$RC" -eq 0 ] && [ -f "$(asd talkback "$AS2")" ] && [ ! -e "$EV/p0-talkback-before.txt" ] && [ ! -e "$(asd a11y-side "$AS2")" ]'
t "  ... output on the allowlist" allow "$AA"
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_SET_AT=5 FAKE_SET_KEY=enabled_accessibility_services "FAKE_SET_VAL=$OTHER"); run "$DAY"
t "ASIDE setup: the second-read stop, its last line 'ended: no key was changed (no write was sent)'" eval '[ "$RC" -eq 4 ] && [ "$(lastline)" = "ended: no key was changed (no write was sent)" ]'
key enabled_accessibility_services UNSET; calls0; aside "$AS5" "$DAY"
t "ASIDE: after a second-read stop: refused although the keys read as before again (no restore by habit); nothing moved, no phone call" eval '[ "$RC" -eq 3 ] && has "REFUSED: the last TalkBack on run stopped because a TalkBack key changed between its reads: no restore by habit; stop and check it yourself: nothing was moved$" && [ -f "$EV/p0-talkback-before.txt" ] && [ ! -e "$(asd talkback "$AS5")" ] && [ "$(calls)" -eq 0 ]'
for stp in cut cr off; do   # tb-on.sh's other stops at the second read (call 5) are second-read stops too; the keys then put back as before
  phone UNSET 0 "$SAMP" "$SAMC"
  case $stp in
    cut) XE=(FAKE_CUT=5); wd="did not finish" ;;
    cr) XE=(FAKE_SET_AT=5 FAKE_SET_KEY=accessibility_enabled "FAKE_SET_VAL=0$CR"); wd="holds a carriage return" ;;
    off) XE=(FAKE_SET_AT=5 FAKE_SET_KEY=enabled_accessibility_services "FAKE_SET_VAL=com.example.owner/bad value"); wd="is unparsable or a value is off the allowlist" ;;
  esac
  run "$DAY"; X1=$RC X2=n; has "\] STOP: the second TalkBack keys read $wd: nothing was changed on the phone$" && [ "$(lastline)" = "ended: no key was changed (no write was sent)" ] && X2=y
  key enabled_accessibility_services UNSET; key accessibility_enabled 0; calls0; aside "$AS5" "$DAY"
  t "ASIDE: tb-on.sh's second read $wd (a second-read stop): refused, stop and check it yourself; nothing moved, no phone call" eval '[ "$X1" -eq 4 ] && [ "$X2" = y ] && [ "$RC" -eq 3 ] && has "^\[aside [0-9:]{8}\] REFUSED: the last TalkBack on run stopped .*between its reads: no restore by habit; stop and check it yourself: nothing was moved$" && [ -f "$EV/p0-talkback-before.txt" ] && [ -f "$EV/p0-a11y-side-before.txt" ] && [ ! -e "$(asd talkback "$AS5")" ] && [ ! -e "$(asd a11y-side "$AS5")" ] && [ "$(calls)" -eq 0 ]'
done
phone UNSET 0 "$SAMP" "$SAMC"; XE=(FAKE_SYNC_FAIL=final); run "$DAY"
calls0; aside "$AS5" "$DAY"
t "ASIDE: the last run stopped before its before-file line (a failed sync): refused, nothing moved, no phone call" eval '[ "$RC" -eq 3 ] && has "REFUSED: the last TalkBack on run has no line .before-file: evidence/p0-talkback-before\.txt written whole.: whether this before-file is that run.s is unknown: stop and check it yourself: nothing was moved$" && [ -f "$EV/p0-talkback-before.txt" ] && [ "$(calls)" -eq 0 ]'
phone UNSET 0 "com.andvaripass.app" "$SAMC"; run "$DAY"
setkey accessibility_enabled 1; calls0; aside "$AS5" "$DAY"
t "ASIDE: no key changed by tb-on.sh, but the fresh read differs: refused, no restore by habit; nothing moved, no write" eval '[ "$RC" -eq 3 ] && has "REFUSED: the fresh read differs from the before-file: no restore by habit; stop and check it yourself: nothing was moved$" && [ -f "$EV/p0-talkback-before.txt" ] && [ ! -e "$(asd talkback "$AS5")" ] && [ "$(calls)" -eq 2 ] && [ "$(puts)" -eq 0 ]'
key accessibility_enabled "0${CR}"; calls0; aside "$AS5" "$DAY"
t "ASIDE: a carriage return in the fresh read: refused; nothing moved" eval '[ "$RC" -eq 3 ] && has "REFUSED: the fresh read holds a carriage return: no restore by habit; stop and check it yourself: nothing was moved$" && [ -f "$EV/p0-talkback-before.txt" ]'
key accessibility_enabled 0; calls0; XE=(FAKE_CUT=1); aside "$AS5" "$DAY"
t "ASIDE: the fresh read cut: STOP, nothing moved" eval '[ "$RC" -eq 4 ] && has "STOP: the fresh read did not finish: nothing was moved \(run it again\)$" && [ -f "$EV/p0-talkback-before.txt" ] && [ ! -e "$(asd talkback "$AS5")" ]'
R3=$WK/base/run-2026-12-23
/usr/bin/mkdir -p "$R3/evidence"
printf '%s\n- started (test)\n' "$HEAD1" > "$R3/RESULT.md"; printf 'S=192.0.2.10:5555\nDISP=1\n' > "$R3/run.env"
printf 'enabled_accessibility_services=null\naccessibility_enabled=0\n' > "$R3/evidence/p0-talkback-before.txt"
calls0; aside "$AS5" 2026-12-23
t "ASIDE: no TalkBack on section wrote the before-file: refused (unknown), nothing moved, no phone call" eval '[ "$RC" -eq 3 ] && has "REFUSED: no TalkBack on run in RESULT.md got past its first step: whether this before-file is tb-on.sh.s is unknown: stop and check it yourself: nothing was moved$" && [ -f "$R3/evidence/p0-talkback-before.txt" ] && [ "$(calls)" -eq 0 ]'
t "ASIDE: RESULT.md holds its heading" /usr/bin/grep -q -E '^## TalkBack aside \(tb-aside\.sh sha256 [0-9a-f]{64}, ' "$RUNF/RESULT.md"
t "  ... output on the allowlist" allow "$AA"

# --- no value anywhere: output, RESULT.md, adb's argv
NOV=0
for m in marvin accessibility.talkback com.google com.samsung OwnerReader OwnerFill com.example 192.0.2.10 "=null" \
  "accessibility_enabled=" "enabled_accessibility_services=" "touch_exploration_enabled=" "bad value" "bad side" twoline \
  "aaaaaaaaaa" "1'x" "another hand" "$NC" "$CR"; do
  if ! nofix "$m" <(/usr/bin/grep -v -E -e "$RB" "$WK/all-output.txt") || ! nofix "$m" <(/usr/bin/grep -v -E -e "$RB" "$RUNF/RESULT.md"); then NOV=$((NOV + 1)); fi
done
t "VALUES: no value, marker, component, package, serial or carriage return in any output or RESULT.md (but the read-back lines)" [ "$NOV" -eq 0 ]
rbonly() {   # every read-back line, in the output and RESULT.md, names one of the test's TalkBack components and nothing else
  local f l c n=0
  for f in "$WK/all-output.txt" "$RUNF/RESULT.md"; do
    while IFS= read -r l; do
      c=${l#*" package: "}; c=${c% (of *}
      case $c in "$SAMC"|"$SAML"|"$SAMS"|"$GOOC"|"$GOOS") n=$((n + 1)) ;; *) return 1 ;; esac
      [[ $l =~ ^(- )?\[tb-on\ [0-9:]{8}\]\ TalkBack\ service:\ the\ phone\ lists\ exactly\ one\ in\ (Samsung|Google).s\ package:\ [^\ ]+\ \(of\ [0-9]{1,6}\ accessibility\ services\)$ ]] || return 1
    done < <(/usr/bin/grep -E -e "$RB" "$f")
  done
  [ "$n" -gt 0 ]
}
t "VALUES: the read-back lines name only a TalkBack component, nothing else" rbonly
t "VALUES: no before-value in any adb argv (only the listed component and 1 are sent)" eval 'nofix OwnerReader "$WK/adb.log" && nofix OwnerFill "$WK/adb.log" && nofix "bad value" "$WK/adb.log" && nofix "bad side" "$WK/adb.log" && nofix "com.example" "$WK/adb.log"'
t "RESULT.md holds the TalkBack on sections" /usr/bin/grep -q -E '^## TalkBack on \(tb-on\.sh sha256 [0-9a-f]{64}, ' "$RUNF/RESULT.md"

cleantree "$WK" FILES DIRS
t "work/tb removed (no unknown file left)" [ ! -e "$WK" ]
echo "tests: $pass passed, $fail failed"
[ "$fail" -eq 0 ]
