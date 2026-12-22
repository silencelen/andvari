#!/bin/bash
# chipfind.sh labels <label>... | clickables <package>: an all-windows read (secret-checked, only the given labels
# printed, the dump deleted). Inline autofill chips live in the IME window, which a plain `uiautomator dump` never
# shows; `uiautomator dump --windows` does.
# Before ONE line of the dump is read for output: the test-value patterns ("$ANDVARI_FOLD_VALUES" all,
# held only in a shell variable, never in argv; at least 4 or it fails closed) and password="true" are counted; any
# hit deletes the dump UNREAD (exit 2). Password nodes: every password="true"
# mark must sit in a node tag, and every such node must carry package="org.example.filltarget" (FT, fixed here, never
# an argument): the fill-target app's own fields, which the walk fills and checks by test values; any other password
# node, or a mark outside a node tag, still deletes the dump unread (exit 2). The test-value count stays 0 or exit 2.
# Then it prints ONLY:
#   labels:     the bounds of nodes whose text or content-desc EQUALS a given label (never any other text);
#   clickables: the bounds and class of clickable nodes of <package> smaller than a quarter of the screen (no text).
# The phone's copy is deleted after the pull; the local copy is deleted at the end, whatever the exit.
# Exits: 0 printed; 1 usage or no dump; 2 a value or password node: deleted unread; 3 pattern fetch failed closed.
set -u
RUN=${ANDVARI_FOLD_RUN:?set ANDVARI_FOLD_RUN to the run folder}
G=/usr/bin/grep
FT=org.example.filltarget
S=$(/usr/bin/sed -n -E 's/^S=([A-Za-z0-9._:-]{1,64})$/\1/p' "$RUN/run.env")
[[ $S =~ ^[A-Za-z0-9._:-]{1,64}$ ]] || { echo "no phone serial in run.env"; exit 1; }
mode=${1:-}; shift || true
case "$mode" in labels) [ $# -ge 1 ] || { echo "usage: chipfind.sh labels <label>..."; exit 1; } ;;
  clickables) [ $# -eq 1 ] || { echo "usage: chipfind.sh clickables <package>"; exit 1; } ;;
  *) echo "usage: chipfind.sh labels <label>... | clickables <package>"; exit 1 ;; esac
n=chip-$(date +%H%M%S); X=$RUN/evidence/$n.xml
trap '/usr/bin/rm -f -- "$X"' EXIT
/usr/bin/adb -s "$S" shell "uiautomator dump --windows /data/local/tmp/$n.xml" </dev/null >/dev/null 2>&1
/usr/bin/adb -s "$S" pull "/data/local/tmp/$n.xml" "$X" </dev/null >/dev/null 2>&1
/usr/bin/adb -s "$S" shell "rm -f /data/local/tmp/$n.xml" </dev/null >/dev/null 2>&1
[ -f "$X" ] && [ ! -L "$X" ] && [ -s "$X" ] || { echo "no dump"; exit 1; }
{ [ -f "${ANDVARI_FOLD_VALUES:-}" ] && [ -x "${ANDVARI_FOLD_VALUES:-}" ]; } || { echo "refused: ANDVARI_FOLD_VALUES is not an executable file; dump deleted unread"; exit 3; }
pats=$("$ANDVARI_FOLD_VALUES" all 2>/dev/null); rc=$?
np=$(printf '%s\n' "$pats" | $G -c .)
ns=$(printf '%s\n' "$pats" | $G -c -v -E '^.{6,}$')
{ [ "$rc" = 0 ] && [[ $np =~ ^[0-9]+$ ]] && [ "$np" -ge 4 ] && [ "$ns" = 0 ]; } || { echo "refused: pattern fetch failed closed; dump deleted unread"; exit 3; }
hit=$($G -c -a -F -f <(printf '%s\n' "$pats") "$X")
pw=$($G -o -a -F 'password="true"' "$X" | $G -c .)
pwn=$($G -o -a -E '<node [^>]*>' "$X" | $G -c -F 'password="true"')
pwo=$($G -o -a -E '<node [^>]*>' "$X" | $G -F 'password="true"' | $G -c -v -F "package=\"$FT\"")
{ [[ $hit =~ ^[0-9]+$ ]] && [[ $pw =~ ^[0-9]+$ ]] && [[ $pwn =~ ^[0-9]+$ ]] && [[ $pwo =~ ^[0-9]+$ ]]; } \
  || { echo "refused: a count was not a number; dump deleted unread"; exit 3; }
[ "$hit" = 0 ] || { echo "a test value on screen: dump deleted unread"; exit 2; }
[ "$pw" = "$pwn" ] || { echo "password marks $pw but password nodes $pwn: dump deleted unread"; exit 2; }
[ "$pwo" = 0 ] || { echo "a password node not the fill-target app's own: dump deleted unread"; exit 2; }
echo "secret check: test values 0, password nodes $pwn (all the fill-target app's own)"
if [ "$mode" = labels ]; then
  for l in "$@"; do
    b=$($G -o -a -E '<node [^>]*>' "$X" | $G -F -e "text=\"$l\"" -e "content-desc=\"$l\"" | $G -o -E 'bounds="[^"]*"' | /usr/bin/paste -sd' ')
    echo "$l: ${b:--}"
  done
else
  $G -o -a -E '<node [^>]*>' "$X" | $G -F "package=\"$1\"" | $G -F 'clickable="true"' | while IFS= read -r line; do
    set -- $(printf '%s' "$line" | /usr/bin/sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p')
    [ $# -eq 4 ] || continue
    [ $(( ($3 - $1) * ($4 - $2) )) -lt $(( 1968 * 2184 / 4 )) ] || continue
    c=$(printf '%s' "$line" | $G -o -E 'class="[^"]*"')
    echo "clickable [$1,$2][$3,$4] $c"
  done
fi
exit 0
