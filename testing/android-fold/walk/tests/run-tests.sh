#!/bin/bash
# run-tests.sh: offline tests for displayed.sh (in this folder) and for strips.py, bright.py and tbread.py (in
# ../talkback, run in place). Synthetic only: no phone, no network, never the real adb. displayed.sh runs DIRECTLY
# (so its -p shebang holds) as a byte-identical copy in tests/work/bin beside a stub run.env (S=fake-serial:5555,
# DISP), with WALK1_TEST_ADB naming tests/fake-adb.sh (the only test adb it accepts, and only from that folder); the
# tool's own folder gets no run.env. tests/work is removed at the end.
set -u
T=$(cd "$(dirname "$0")" && pwd -P)
W=$(dirname "$T")
WORK=$T/work
B=$WORK/bin
DISPID=4619827259835644672
SCRIPTS="displayed.sh"
pass=0
fail=0
ok() { pass=$((pass + 1)); }
no() { fail=$((fail + 1)); printf 'FAIL %s\n' "$1"; [ $# -lt 2 ] || printf '%s\n' "$2" | head -n 12 | sed 's/^/    got: /'; }
eq() { if [ "$2" = "$3" ]; then ok; else no "$1 (want: $2)" "$3"; fi; }
line() { if printf '%s\n' "$3" | grep -q -x -F -- "$2"; then ok; else no "$1 (want line: $2)" "$3"; fi; }
nlines() { printf '%s' "$1" | grep -c '^'; }
joined() { printf '%s' "$1" | paste -s -d'|' -; }
calls() { grep -c '^' "$FAKE_LOG"; }
yn() { if [ -e "$1" ]; then echo yes; else echo no; fi; }
sec_name="" sec_pass=0 sec_fail=0
sec() {
  [ -z "$sec_name" ] || printf '  %-26s %3d passed, %d failed\n' "$sec_name" "$((pass - sec_pass))" "$((fail - sec_fail))"
  sec_name=$1 sec_pass=$pass sec_fail=$fail
}

[ "$WORK" = "$W/tests/work" ] || { echo "unexpected work dir"; exit 2; }
rm -rf -- "$WORK"
install -d -m 0700 "$B" || exit 2
for f in $SCRIPTS; do
  { install -m 0700 "$W/$f" "$B/$f" && cmp -s "$W/$f" "$B/$f"; } || { echo "cannot copy $f"; exit 2; }
done
printf 'S=fake-serial:5555\nDISP=%s\n' "$DISPID" > "$B/run.env"
cp "$B/run.env" "$WORK/run.env.keep"
export WALK1_TEST_ADB="$T/fake-adb.sh" FAKE_LOG="$WORK/adb.log" FAKE_WD="$WORK/phone-wd"
[ -x "$WALK1_TEST_ADB" ] || { echo "fake adb missing or not executable"; exit 2; }
: > "$FAKE_LOG"
printf '0\n' > "$FAKE_WD"
WR() { if [ "${WALK1_TEST_ADB:-}" = "$T/fake-adb.sh" ]; then "$B/$1" "${@:2}"; else echo "REFUSED: no fake adb"; return 97; fi; }
F() { python3 -I "$T/mkframes.py" "$1"; }
SP() { python3 -I "$W/../talkback/strips.py" "$@"; }

sec "strips.py"
NAMES='(username|password|cc-name|cc-exp-month|cc-exp-year|cc-csc|cc-number|control|control-x|control-r)'
SRE="^$NAMES x=[0-9]+ y=[0-9]+ w=[0-9]+ h=[0-9]+\$|^count [58] \((login|card)\)\$"
RRE="^$NAMES [0-9]{1,3} [0-9]{1,3} [0-9]{1,3} (grey|green|other)\$|^verdict: "
CHG="verdict: control changed: re-place from an empty frame"
CTLS="control control-x control-r"
JL=$WORK/login.json JC=$WORK/card.json JX=$WORK/refused.json
out=$(F login-empty16 | SP place "$JL"); rc=$?
eq "place login: exit" 0 "$rc"
line "place login: count" "count 5 (login)" "$out"
line "place login: username strip, top band, margin tt//4" "username x=300 y=488 w=120 h=19" "$out"
line "place login: password strip" "password x=300 y=678 w=120 h=19" "$out"
line "place login: control strip, TOP band, margin tt//4-2" "control x=344 y=296 w=32 h=23" "$out"
line "place login: control-x strip, left band" "control-x x=303 y=325 w=19 h=60" "$out"
line "place login: control-r strip, right band" "control-r x=398 y=325 w=19 h=60" "$out"
eq "place login: prints only rectangles and the count" "6|0" "$(nlines "$out")|$(printf '%s\n' "$out" | grep -c -v -E "$SRE")"
eq "place login: strips.json names" "username password $CTLS" "$(grep -o '"name": "[a-z-]*"' "$JL" | cut -d'"' -f4 | paste -s -d' ' -)"
eq "place login: strips.json only frame and strips" 0 "$(grep -c -v -E '^\{"frame": \[0, 0, 720, 1600\], "strips": \[\{"name": "[a-z-]+", "rect": \[[0-9, ]+\]\}(, \{"name": "[a-z-]+", "rect": \[[0-9, ]+\]\})*\]\}$' "$JL")"
eq "place login: strips.json mode 600" 600 "$(stat -c %a "$JL")"
chk_read() {   # chk_read <case> <strips.json> <verdict> <exit> <lines>
  local out rc
  out=$(F "$1" | SP read "$2" 2>&1); rc=$?
  eq "read $1" "$3|$4|$5" "$(printf '%s\n' "$out" | tail -n 1)|$rc|$(nlines "$out")"
  eq "read $1: only strip lines and one verdict" "0|1" "$(printf '%s\n' "$out" | grep -c -v -E "$RRE")|$(printf '%s\n' "$out" | grep -c '^verdict: ')"
}
chk_read login-empty16 "$JL" "verdict: control grey; username empty; password empty" 0 6
chk_read login-empty12 "$JL" "verdict: control grey; username empty; password empty" 0 6
chk_read login-filled12 "$JL" "verdict: control grey; username filled; password filled" 0 6
chk_read login-user16 "$JL" "verdict: control grey; username filled; password empty" 0 6
chk_read login-p3 "$JL" "verdict: control grey; username filled; password empty" 0 6
chk_read login-moved "$JL" "$CHG" 3 4
chk_read login-pitch "$JL" "$CHG" 3 4
chk_read login-up "$JL" "$CHG" 3 4
chk_read login-small "$JL" "verdict: frame size changed: re-place from an empty frame" 3 1
eq "read: the controls first, then the fields" "$CTLS username password" "$(F login-filled12 | SP read "$JL" | head -n 5 | cut -d' ' -f1 | paste -s -d' ' -)"
eq "read moved: control lines only, no field line" "$CTLS verdict:" "$(F login-moved | SP read "$JL" | cut -d' ' -f1 | paste -s -d' ' -)"
line "read: the filled username's means" "username 0 160 0 green" "$(F login-filled12 | SP read "$JL")"
line "read: a P3-shifted green still reads green" "username 70 156 43 green" "$(F login-p3 | SP read "$JL")"
line "read: the control's means" "control 128 128 128 grey" "$(F login-filled12 | SP read "$JL")"
out=$(F card-empty16 | SP place "$JC"); rc=$?
eq "place card: exit" 0 "$rc"
line "place card: count" "count 8 (card)" "$out"
eq "place card: prints only rectangles and the count" "9|0" "$(nlines "$out")|$(printf '%s\n' "$out" | grep -c -v -E "$SRE")"
eq "place card: names in reading order" "cc-name cc-exp-month cc-exp-year cc-csc cc-number $CTLS" "$(grep -o '"name": "[a-z-]*"' "$JC" | cut -d'"' -f4 | paste -s -d' ' -)"
chk_read card-empty16 "$JC" "verdict: control grey; cc-name empty; cc-exp-month empty; cc-exp-year empty; cc-csc empty; cc-number empty" 0 9
chk_read card-a12 "$JC" "verdict: control grey; cc-name filled; cc-exp-month filled; cc-exp-year filled; cc-csc filled; cc-number filled" 0 9
chk_read card-b16 "$JC" "verdict: control grey; cc-name filled; cc-exp-month filled; cc-exp-year filled; cc-csc empty; cc-number filled" 0 9
for c in login-filled12 login-covered card-twosquares card-clash card-a12; do
  out=$(F "$c" | SP place "$JX"); rc=$?
  eq "place refuses $c (exit 5, one line, no file)" "5|1|no" "$rc|$(nlines "$out")|$(yn "$JX")"
done
for c in bad-trunc bad-format bad-empty; do
  out=$(F "$c" | SP read "$JL"); rc=$?
  eq "read $c" "unreadable frame|2" "$out|$rc"
done
printf '{"frame": [0, 0, 720, 1600], "strips": [{"name": "username", "rect": [300, 488, 120, 19]}, {"name": "password", "rect": [300, 678, 120, 19]}, {"name": "control", "rect": [344, 296, 32, 23]}, {"name": "control-x", "rect": [303, 325, 19, 60]}]}\n' > "$JX"
out=$(F login-empty16 | SP read "$JX"); rc=$?
eq "read: a two-control strips file (before control-r) is refused" "unreadable strips file: place first|2" "$out|$rc"
rm -f -- "$JX"
out=$(SP place "$WORK/x.txt" < /dev/null); rc=$?
eq "strips.py: usage (a non-json path)" "2" "$rc"

sec "moves -40..40"
for kind in login card; do
  J=$JL steady="verdict: control grey; username filled; password filled"
  [ "$kind" = card ] && J=$JC steady="verdict: control grey; cc-name filled; cc-exp-month filled; cc-exp-year filled; cc-csc filled; cc-number filled"
  badc="" bads="" nc=0 ns=0
  for dy in $(seq -40 40); do
    [ "$dy" -eq 0 ] && continue
    out=$(F "moved:$kind:$dy" | SP read "$J" 2>&1); rc=$?
    if [ "${dy#-}" -ge 7 ]; then
      nc=$((nc + 1))
      [ "$rc|$(printf '%s\n' "$out" | cut -d' ' -f1 | paste -s -d' ' -)|$(printf '%s\n' "$out" | tail -n 1)" = "3|$CTLS verdict:|$CHG" ] || badc="$badc $dy"
    else
      ns=$((ns + 1))
      [ "$rc|$(printf '%s\n' "$out" | tail -n 1)" = "0|$steady" ] || bads="$bads $dy"
    fi
  done
  eq "moved $kind: every |dy| 7..40 reads control changed, control lines only, exit 3 ($nc frames; bad dy:)" "" "$badc"
  eq "moved $kind: every |dy| 1..6 keeps every strip in its band and reads all filled, exit 0 ($ns frames; bad dy:)" "" "$bads"
  eq "moved $kind: 80 frames" 80 "$((nc + ns))"
done

sec "aliases"
for kind in login card; do
  J=$JL; [ "$kind" = card ] && J=$JC
  al=$(python3 -I "$T/aliases.py" "$J" "$kind" 2>&1)
  n2=$(printf '%s\n' "$al" | sed -n 's/^aliases2 //p'); n3=$(printf '%s\n' "$al" | sed -n 's/^aliases3 //p')
  eq "aliases $kind: translations that fool control and control-x exist" yes "$([ "${n2:-0}" -gt 0 ] && echo yes || echo "no: $n2")"
  eq "aliases $kind: none fools control-r too (complete search, every field empty)" 0 "${n3:-none}"
  bad="" ns=0
  while read -r _ dx dy box; do
    ns=$((ns + 1))
    out=$(F "shift:$kind:$dx:$dy:$box" | SP read "$J" 2>&1); rc=$?
    sig=$(printf '%s\n' "$out" | sed -E 's/ [0-9]{1,3} [0-9]{1,3} [0-9]{1,3} / /' | paste -s -d'|' -)
    case "$rc|$sig" in
      "3|control grey|control-x grey|control-r other|$CHG"|"3|control grey|control-x grey|control-r green|$CHG") ;;
      *) bad="$bad ($dx,$dy,$box)" ;;
    esac
  done < <(printf '%s\n' "$al" | grep '^sample ')
  [ "$ns" -gt 0 ] || bad="no sample"
  eq "aliases $kind: each sampled frame (that box empty, the rest filled) keeps control and control-x grey; control-r reads it, control changed ($ns frames; bad:)" "" "$bad"
done
out=$(F "shift:card:38:-380:cc-exp-year" | SP read "$JC" 2>&1); rc=$?
eq "a large diagonal alias (38 right, 380 up, cc-exp-year empty): control-r catches it" "3|control grey|control-x grey|control-r other|$CHG" "$rc|$(printf '%s\n' "$out" | sed -E 's/ [0-9]{1,3} [0-9]{1,3} [0-9]{1,3} / /' | paste -s -d'|' -)"

sec "catch-alls, caps"
out=$(python3 -I "$W/../talkback/strips.py" read "$JL" <&- 2>&1); rc=$?
eq "strips.py: an exception prints only error" "error|2" "$out|$rc"
out=$(python3 -I "$W/../talkback/bright.py" 32 32 <&- 2>&1); rc=$?
eq "bright.py: an exception prints only error" "error|2" "$out|$rc"
out=$(python3 -I "$W/../talkback/tbread.py" <&- 2>&1); rc=$?
eq "tbread.py: an exception prints only error" "error|2" "$out|$rc"
out=$(head -c $((16 + 8192 * 8192 * 4 + 1)) /dev/zero | python3 -I "$W/../talkback/strips.py" read "$JL" 2>&1); rc=$?
eq "strips.py: a stream past 16+8192*8192*4 bytes is an error" "error|2" "$out|$rc"
out=$(head -c $((64 * 1024 * 1024 + 1)) /dev/zero | python3 -I "$W/../talkback/tbread.py" 2>&1); rc=$?
eq "tbread.py: a stream past 64 MiB is an error" "error|2" "$out|$rc"
out=$(head -c $((64 * 1024 * 1024)) /dev/zero | python3 -I "$W/../talkback/tbread.py" 2>&1); rc=$?
eq "tbread.py: 64 MiB exactly is read (no XML: silent, exit 3)" "|3" "$out|$rc"

sec "displayed.sh"
: > "$FAKE_LOG"
out=$(WR displayed.sh mark); rc=$?
eq "displayed.sh mark" "12-19 04:05:06.000|0" "$out|$rc"
DREQ="-s fake-serial:5555 shell logcat -d -s ActivityTaskManager -T '12-19 04:05:06.000' | grep -F 'Displayed com.andvaripass.app.dev/'; echo walk1-end"
for mode in phone raw; do
  export FAKE_LOGCAT=$mode
  out=$(WR displayed.sh read '12-19 04:05:06.000'); rc=$?
  eq "displayed.sh read ($mode): exit and the two dev lines" "0|2" "$rc|$(nlines "$out")"
  eq "displayed.sh read ($mode): only dev Displayed lines" 0 "$(printf '%s\n' "$out" | grep -c -v -F 'ActivityTaskManager: Displayed com.andvaripass.app.dev/')"
  eq "displayed.sh read ($mode): no START line, no link, no CR, no end marker" 0 "$(printf '%s\n' "$out" | grep -c -e START -e FAKE-LINK -e $'\r' -e walk1-end)"
done
export FAKE_LOGCAT=none
out=$(WR displayed.sh read '12-19 04:05:06.000'); rc=$?
eq "displayed.sh read (no line): silent, exit 1" "|1" "$out|$rc"
export FAKE_LOGCAT=cut
out=$(WR displayed.sh read '12-19 04:05:06.000'); rc=$?
eq "displayed.sh read without walk1-end last: adb failed, exit 3" "adb failed|3" "$out|$rc"
eq "displayed.sh: one adb shell per read, filtered on the phone, ending walk1-end" 4 "$(grep -c -x -F -- "$DREQ" "$FAKE_LOG")"
export FAKE_LOGCAT=phone
n0=$(calls)
for a in "12-19 04:05:06.000'; id; '" "12-19 4:05:06.000" "13-01 00:00:00.000" "12-19 24:00:00.000" "12-19 04:05:06" "" $'12-19 04:05:06.000\nx' "12-19T04:05:06.000"; do
  out=$(WR displayed.sh read "$a"); rc=$?
  eq "displayed.sh refuses a bad time" 2 "$rc"
done
eq "displayed.sh: no adb call for a refused time" "$n0" "$(calls)"

sec "tbread.py"
ALLOW='^(refused|error|account: (yes|no)|server: (yes|no)|field: (yes|no|absent|n/a))$'
LEAK='example|drill|staging|secret|master|unlock|account, |server, |hierchary|<|="'
chk_tb() {   # chk_tb <case> <want lines joined by |> <exit>
  local out rc
  out=$(python3 -I "$T/mkxml.py" "$1" | python3 -I "$W/../talkback/tbread.py" 2>&1); rc=$?
  eq "tbread $1" "$2|$3" "$(joined "$out")|$rc"
  eq "tbread $1: allowlisted lines only, no label text" "0|0" "$(printf '%s' "$out" | grep -c -v -E "$ALLOW")|$(printf '%s' "$out" | grep -c -i -E "$LEAK")"
}
chk_tb lock-yes "account: yes|server: yes|field: yes" 0
chk_tb lock-hint "account: yes|server: yes|field: yes" 0
chk_tb lock-no "account: yes|server: yes|field: no" 0
chk_tb lock-absent "account: yes|server: yes|field: absent" 0
chk_tb lock-nolabel "account: yes|server: no|field: n/a" 0
chk_tb dup-labels "account: yes|server: yes|field: yes" 0
chk_tb no-pw "account: yes|server: yes|field: n/a" 0
chk_tb focused-other "account: yes|server: yes|field: yes" 0
chk_tb nested "account: yes|server: yes|field: yes" 0
chk_tb deep "account: yes|server: yes|field: yes" 0
chk_tb text-not-desc "account: no|server: no|field: n/a" 0
chk_tb none "account: no|server: no|field: n/a" 0
chk_tb focused-edit "refused" 4
chk_tb compat-edit "refused" 4
chk_tb edit-text "refused" 4
chk_tb pw-edit-text "refused" 4
chk_tb pw-view-text "refused" 4
chk_tb hint-as-text "refused" 4
chk_tb actv-focused "refused" 4
chk_tb mactv-text "refused" 4
chk_tb typed-tail "refused" 4
chk_tb typed-trunc "refused" 4
chk_tb typed-bad-after "refused" 4
chk_tb typed-bad-inside "refused" 4
chk_tb typed-wrong-root "refused" 4
chk_tb typed-first "refused" 4
chk_tb focused-tail "refused" 4
chk_tb typed-doctype "refused" 4
chk_tb sq-typed-tail "refused" 4
chk_tb sq-typed-trunc "refused" 4
chk_tb sq-typed-bad-after "refused" 4
chk_tb sq-plain-tail "error" 2
chk_tb two-pw "error" 2
chk_tb two-pw-nosrv "error" 2
chk_tb two-pw-nolabels "error" 2
chk_tb two-pw-text "refused" 4
chk_tb empty-acc "account: no|server: yes|field: n/a" 0
chk_tb blank-acc "account: no|server: yes|field: n/a" 0
chk_tb empty-srv "account: yes|server: no|field: n/a" 0
chk_tb acc-on-pw "account: no|server: yes|field: n/a" 0
chk_tb overlap "account: yes|server: yes|field: no" 0
chk_tb overlap-both "account: yes|server: yes|field: yes" 0
chk_tb malformed "error" 2
chk_tb truncated "error" 2
chk_tb doctype "error" 2
chk_tb badbytes "error" 2
chk_tb wrong-root "error" 2
chk_tb noxml "" 3
out=$( { python3 -I "$T/mkxml.py" lock-yes crlf; printf '\r\nUI hierchary dumped to: /dev/tty\r\n'; } | python3 -I "$W/../talkback/tbread.py" 2>&1); rc=$?
eq "tbread: a CRLF stream reads" "account: yes|server: yes|field: yes|0" "$(joined "$out")|$rc"
out=$( { python3 -I "$T/mkxml.py" lock-absent linker-crlf; printf '\r\nUI hierchary dumped to: /dev/tty\r\n'; } | python3 -I "$W/../talkback/tbread.py" 2>&1); rc=$?
eq "tbread: linker noise before a CRLF stream" "account: yes|server: yes|field: absent|0" "$(joined "$out")|$rc"
out=$( { python3 -I "$T/mkxml.py" lock-yes; printf 'Account, drill-a@example.test\n'; } | python3 -I "$W/../talkback/tbread.py" 2>&1); rc=$?
eq "tbread: an unknown tail without typed content is an error" "error|2" "$out|$rc"
out=$( { python3 -I "$T/mkxml.py" pw-view-text; printf 'Account, drill-a@example.test\n'; } | python3 -I "$W/../talkback/tbread.py" 2>&1); rc=$?
eq "tbread: typed content with an unknown tail is refused" "refused|4" "$out|$rc"
out=$(python3 -I "$W/../talkback/tbread.py" extra < /dev/null 2>&1); rc=$?
eq "tbread: any argument is an error (nothing from outside the dump)" "error|2" "$out|$rc"

sec "run.env, -p, paths"
export FAKE_FRAME=login-filled12
cp "$WORK/run.env.keep" "$B/run.env"
printf 'echo ran >> %s\n' "$WORK/bashenv-log" > "$WORK/bashenv.sh"
n0=$(calls)
out=$(BASH_ENV="$WORK/bashenv.sh" "$B/displayed.sh" bogus 2>&1); rc=$?
eq "run directly (-p): BASH_ENV is not read (a usage call: no adb, no other bash runs)" "2|no|$n0" "$rc|$(yn "$WORK/bashenv-log")|$(calls)"
out=$(BASH_ENV="$WORK/bashenv.sh" bash "$B/displayed.sh" bogus 2>&1); rc=$?
eq "run as 'bash script' instead, BASH_ENV IS read (why the README says run them directly)" "2|yes" "$rc|$(yn "$WORK/bashenv-log")"
out=$( tr() { echo PWNED; }; grep() { echo PWNED; }; sed() { echo PWNED; }; export -f tr grep sed; "$B/displayed.sh" read '12-19 04:05:06.000' 2>&1 ); rc=$?
eq "exported functions named like the tools change nothing" "0|2|0" "$rc|$(nlines "$out")|$(printf '%s\n' "$out" | grep -c PWNED)"
out=$(PATH=/nonexistent "$B/displayed.sh" read '12-19 04:05:06.000' 2>&1); rc=$?
eq "displayed.sh with an empty PATH" "0|2" "$rc|$(nlines "$out")"

sec "test adb only in bin"
install -d -m 0700 "$WORK/elsewhere"
for f in $SCRIPTS; do install -m 0700 "$W/$f" "$WORK/elsewhere/$f"; done
cp "$WORK/run.env.keep" "$WORK/elsewhere/run.env"
n0=$(calls)
for s in displayed.sh; do
  case $s in strips.sh) a="read $WORK/w.json" ;; bright.sh) a=2 ;; displayed.sh) a=mark ;; *) a="" ;; esac
  out=$("$WORK/elsewhere/$s" $a 2>&1); rc=$?
  eq "$s outside tests/work/bin refuses the test adb" "error|2" "$out|$rc"
  out=$("$W/$s" $a 2>&1); rc=$?
  eq "the real $s with the test adb set ends at exit 2" 2 "$rc"
done
eq "no adb call from any refused script" "$n0" "$(calls)"

sec "more checks"
printf '{"frame": [0, 0, 720, 1600], "strips": [{"name": "username", "rect": [300, 488, 120, 19]}, {"name": "password", "rect": [300, 678, 120, 19]}]}\n' > "$JX"
out=$(F login-empty16 | SP read "$JX"); rc=$?
eq "read: a strips file without its controls is refused" "unreadable strips file: place first|2" "$out|$rc"
printf '{"frame": [0, 0, 720, 1600], "strips": [{"name": "username", "rect": [300, 488, 120, 19]}, {"name": "password", "rect": [300, 678, 120, 19]}, {"name": "control", "rect": [344, 296, 32, 23]}]}\n' > "$JX"
out=$(F login-empty16 | SP read "$JX"); rc=$?
eq "read: an old one-control strips file is refused" "unreadable strips file: place first|2" "$out|$rc"
rm -f -- "$JX"
out=$(bash "$T/fake-adb.sh" -s fake-serial:5555 exec-out "screencap" | SP place "$WORK/v.json" 2>&1); rc=$?
eq "a frame behind the multi-display warning, screencap without -d, is refused" "unreadable frame|2|no" "$out|$rc|$(yn "$WORK/v.json")"
cp "$WORK/run.env.keep" "$B/run.env"
: > "$FAKE_LOG"
out=$(WR displayed.sh mark); rc=$?
eq "displayed.sh mark: the adb call" "-s fake-serial:5555 shell date '+%m-%d %H:%M:%S.000'" "$(cat "$FAKE_LOG")"
out=$(WR displayed.sh read '12-19 04:05:06.000' extra); rc=$?
eq "displayed.sh refuses a third argument" 2 "$rc"
out=$(WR displayed.sh); rc=$?
eq "displayed.sh: usage" 2 "$rc"
eq "displayed.sh: no adb call for a refused call" 1 "$(calls)"
out=$( { python3 -I "$T/mkxml.py" lock-yes; printf '\nUI hierchary dumped to: /dev/tty\n'; } | python3 -I "$W/../talkback/tbread.py" 2>&1); rc=$?
eq "tbread drops the trailing line (LF)" "account: yes|server: yes|field: yes|0" "$(joined "$out")|$rc"

sec ""
rm -rf -- "$WORK"
printf 'tests: %d passed, %d failed\n' "$pass" "$fail"
[ "$fail" -eq 0 ]
