#!/bin/bash
# tdump.sh <name> [lines]: a TEXT dump after sign-in. Before one line is read or printed:
# a dump with a password="true" node, or holding any of the walk's test values ("$ANDVARI_FOLD_VALUES" all: both accounts' address and
# new password, every kit line; piped count-only), is deleted UNREAD. The phone's copy is always deleted after the pull.
# Screens that show a kit, a link, a revealed password or a one-time code use adump.sh (allowlist) instead.
set -u
RUN=${ANDVARI_FOLD_RUN:?set ANDVARI_FOLD_RUN to the run folder}
. "$RUN/run.env"
n=${1:?name}; L=${2:-60}
A() { /usr/bin/adb -s "$S" "$@"; }
x=$RUN/evidence/$n.xml
A shell uiautomator dump "/data/local/tmp/$n.xml" >/dev/null 2>&1
A pull "/data/local/tmp/$n.xml" "$x" >/dev/null 2>&1
A shell rm -f "/data/local/tmp/$n.xml"
[ -f "$x" ] && [ -s "$x" ] || { echo "no dump"; exit 1; }
pw=$(grep -c 'password="true"' "$x")
# counts fail closed: an empty or non-numeric count (grep could not read the dump) deletes the dump unread,
# one fixed line naming the count, exit 3: pw before the values are fetched, vh before it is tested.
case "$pw" in ''|*[!0-9]*) pats=""; rm -f "$x"; echo "password node count failed closed (not a number): dump deleted unread"; exit 3 ;; esac
# pattern fetch fails closed: a fetch exit other than 0, or fewer than 4 patterns (valclean.sh's count),
# deletes the dump unread, one fixed line, exit 3. The values live only in this variable (printf is a builtin: no argv).
{ [ -f "${ANDVARI_FOLD_VALUES:-}" ] && [ -x "${ANDVARI_FOLD_VALUES:-}" ]; } || { rm -f "$x"; echo "ANDVARI_FOLD_VALUES is not an executable file: dump deleted unread"; exit 3; }
pats=$("$ANDVARI_FOLD_VALUES" all 2>/dev/null); rc=$?
np=$(printf '%s\n' "$pats" | grep -c .)
ns=$(printf '%s\n' "$pats" | grep -c -v -E '^.{6,}$')
{ [ "$rc" -eq 0 ] && [ "$np" -ge 4 ] && [ "$ns" -eq 0 ]; } || { pats=""; rm -f "$x"; echo "values refused (exit $rc, patterns $np, $ns shorter than 6 characters): dump deleted unread"; exit 3; }
vh=$(printf '%s\n' "$pats" | grep -c -F -f - "$x"); pats=""
case "$vh" in ''|*[!0-9]*) pats=""; rm -f "$x"; echo "secret line count failed closed (not a number): dump deleted unread"; exit 3 ;; esac
if [ "$pw" -gt 0 ] || [ "$vh" -gt 0 ]; then rm -f "$x"; echo "deleted unread (password nodes $pw, secret lines $vh)"; exit 2; fi
grep -o -E '(text|content-desc)="[^"]+"' "$x" | sed -E 's/^(text|content-desc)="//; s/"$//' | head -n "$L"
