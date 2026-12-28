#!/bin/bash
# labels.sh <label>...: which of the GIVEN exact labels (text or content-desc) are on screen, each with its bounds. Prints
# only the labels it was given, never any other text of the dump (for screens that name the account). The dump file is
# then deleted (it may hold the account's address).
set -u
RUN=${ANDVARI_FOLD_RUN:?set ANDVARI_FOLD_RUN to the run folder}
. "$RUN/run.env"
A() { /usr/bin/adb -s "$S" "$@"; }
n=labels-$(date +%H%M%S); x=$RUN/evidence/$n.xml
A shell uiautomator dump "/data/local/tmp/$n.xml" >/dev/null 2>&1
A pull "/data/local/tmp/$n.xml" "$x" >/dev/null 2>&1
A shell rm -f "/data/local/tmp/$n.xml"
[ -f "$x" ] && [ -s "$x" ] || { echo "no dump"; exit 1; }
# the piped count-only value check FIRST; a dump holding any test value is deleted unread
# pattern fetch fails closed: a fetch exit other than 0, or fewer than 4 patterns (valclean.sh's count),
# deletes the dump unread, one fixed line, exit 3. The values live only in this variable (printf is a builtin: no argv).
{ [ -f "${ANDVARI_FOLD_VALUES:-}" ] && [ -x "${ANDVARI_FOLD_VALUES:-}" ]; } || { rm -f -- "$x"; echo "ANDVARI_FOLD_VALUES is not an executable file: dump deleted unread"; exit 3; }
pats=$("$ANDVARI_FOLD_VALUES" all 2>/dev/null); rc=$?
np=$(printf '%s\n' "$pats" | grep -c .)
ns=$(printf '%s\n' "$pats" | grep -c -v -E '^.{6,}$')
{ [ "$rc" -eq 0 ] && [ "$np" -ge 4 ] && [ "$ns" -eq 0 ]; } || { pats=""; rm -f -- "$x"; echo "values refused (exit $rc, patterns $np, $ns shorter than 6 characters): dump deleted unread"; exit 3; }
vh=$(printf '%s\n' "$pats" | grep -c -F -f - "$x"); pats=""
# count fails closed: an empty or non-numeric count (grep could not read the dump) deletes the dump unread,
# one fixed line naming the count, exit 3.
case "$vh" in ''|*[!0-9]*) pats=""; rm -f -- "$x"; echo "secret line count failed closed (not a number): dump deleted unread"; exit 3 ;; esac
if [ "$vh" -gt 0 ]; then rm -f -- "$x"; echo "deleted unread (secret lines $vh)"; exit 2; fi
nodes=$(grep -o -E '<node [^>]*>' "$x")
rm -f -- "$x"
for l in "$@"; do
  line=$(printf '%s\n' "$nodes" | grep -F -e "text=\"$l\"" -e "content-desc=\"$l\"" | head -n 1)
  if [ -n "$line" ]; then
    printf '%s: %s\n' "$l" "$(printf '%s' "$line" | grep -o -E 'bounds="[^"]*"')"
  else
    printf '%s: -\n' "$l"
  fi
done
nodes=""
