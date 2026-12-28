#!/bin/bash
# sdump.sh <name> <test account> [lines]: a screen dump while a test account is signed in. The road:
# a dump that still shows the sign-in screen is deleted UNREAD (only a fixed title is counted); any other dump has the
# account's values replaced (scrub.py, values on stdin) before one line of it is printed.
set -u
RUN=${ANDVARI_FOLD_RUN:?set ANDVARI_FOLD_RUN to the run folder}
. "$RUN/run.env"
n=${1:?name}; D=${2:?test account: member or operator}; L=${3:-60}
case "$D" in member|operator) ;; *) echo "not a test account (member or operator): $D"; exit 1 ;; esac
A() { /usr/bin/adb -s "$S" "$@"; }
x=$RUN/evidence/$n.xml
A shell uiautomator dump "/data/local/tmp/$n.xml" >/dev/null 2>&1
A pull "/data/local/tmp/$n.xml" "$x" >/dev/null 2>&1
A shell rm -f "/data/local/tmp/$n.xml"
[ -f "$x" ] && [ -s "$x" ] || { echo "no dump"; exit 1; }
# The guard keys on the FIELD LABELS, never a title (the title changes to "Master password for <address>"
# once the address field holds text, so a title guard would let a dump through).
# Its count fails closed: empty or not a number (grep could not read the dump) deletes the dump unread,
# one fixed line naming the count, exit 3.
sg=$(grep -c -F -e 'text="Email address"' -e 'text="Master password"' -e 'Master password for' "$x")
case "$sg" in ''|*[!0-9]*) pats=""; rm -f "$x"; echo "sign-in field count failed closed (not a number): dump deleted unread"; exit 3 ;; esac
if [ "$sg" -gt 0 ]; then
  rm -f "$x"; echo "a sign-in or password field is on screen: dump deleted unread"; exit 2
fi
# pattern fetch fails closed: a fetch exit other than 0, or fewer than 2 patterns (one account's address and
# password; at least 2: the two lines of "$ANDVARI_FOLD_VALUES" two), deletes the dump unread, one fixed line, exit 3; so does scrub.py
# exiting non-zero (exit 4): an unscrubbed dump is never printed, nor anything scrub.py wrote (its stdout is held until it
# exits 0, then printed byte for byte; its stderr is dropped: on success it writes none). The values live only in this
# variable (printf is a builtin: no argv).
{ [ -f "${ANDVARI_FOLD_VALUES:-}" ] && [ -x "${ANDVARI_FOLD_VALUES:-}" ]; } || { rm -f "$x"; echo "ANDVARI_FOLD_VALUES is not an executable file: dump deleted unread"; exit 3; }
pats=$("$ANDVARI_FOLD_VALUES" two "$D" 2>/dev/null); rc=$?
np=$(printf '%s\n' "$pats" | grep -c .)
ne=$(printf '%s\n' "$pats" | grep -c -v .)
{ [ "$rc" -eq 0 ] && [ "$np" -ge 2 ] && [ "$ne" -eq 0 ]; } || { pats=""; rm -f "$x"; echo "values refused (exit $rc, patterns $np, $ne empty lines): dump deleted unread"; exit 3; }
so=$(printf '%s\n' "$pats" | python3 -I "$RUN/scrub.py" "$x" 2>/dev/null; r=$?; printf x; exit "$r") || { pats=""; so=""; rm -f "$x"; echo "scrub failed: dump deleted unread"; exit 4; }
pats=""; printf '%s' "${so%x}"; so=""
grep -o -E '(text|content-desc)="[^"]+"' "$x" | sed -E 's/^(text|content-desc)="//; s/"$//' | head -n "$L"
