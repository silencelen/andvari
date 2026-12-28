#!/bin/bash
# valcheck.sh <test account>: count-only. Neither value of that account appears in
# this run's logcat or in any file this run wrote. The values come by the same pipe and live only in a shell
# variable used as grep patterns (printf is a builtin: no argv); only file names and counts are printed.
set -u
RUN=${ANDVARI_FOLD_RUN:?set ANDVARI_FOLD_RUN to the run folder}
D=${1:?usage: valcheck.sh member|operator}
case "$D" in member|operator) ;; *) echo "not a test account (member or operator): $D"; exit 1 ;; esac
{ [ -f "${ANDVARI_FOLD_VALUES:-}" ] && [ -x "${ANDVARI_FOLD_VALUES:-}" ]; } || { echo "STOP: ANDVARI_FOLD_VALUES is not an executable file"; exit 1; }
pats=$("$ANDVARI_FOLD_VALUES" two "$D" 2>/dev/null); rc=$?
[ "$rc" -eq 0 ] || { pats=""; echo "STOP: the values command failed (exit $rc): nothing checked"; exit 1; }
n=$(printf '%s\n' "$pats" | grep -c .)
ne=$(printf '%s\n' "$pats" | grep -c -v .)
{ [ "$n" -eq 2 ] && [ "$ne" -eq 0 ]; } || { pats=""; echo "STOP: expected 2 patterns and no empty line, got $n patterns and $ne empty lines"; exit 1; }
hits=$(printf '%s\n' "$pats" | grep -r -c -F -f - "$RUN" 2>/dev/null | grep -v -E ':0$')
pats=""
echo "patterns: 2; files under the run with a hit: $(printf '%s' "$hits" | grep -c .)"
[ -n "$hits" ] && printf '%s\n' "$hits" | sed -E 's/:[0-9]+$//; s#^.*/##'
exit 0
