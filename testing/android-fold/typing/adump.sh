#!/bin/bash
# adump.sh pre|post <name> [test account]: the ALLOWLIST dump. No text or content-desc is ever
# printed or read: both attributes are dropped first, and only class, resource-id, clickable, focused, password and bounds
# are shown. pre = before the first typed character (positions). post = after typing: a dump holding a password="true" node,
# or either value of the account (piped count-only check), is deleted UNREAD here (the phone's copy always is).
set -u
RUN=${ANDVARI_FOLD_RUN:?set ANDVARI_FOLD_RUN to the run folder}
. "$RUN/run.env"
mode=${1:?pre|post}; n=${2:?name}; D=${3:-}
A() { /usr/bin/adb -s "$S" "$@"; }
x=$RUN/evidence/$n.xml
A shell uiautomator dump "/data/local/tmp/$n.xml" >/dev/null 2>&1
A pull "/data/local/tmp/$n.xml" "$x" >/dev/null 2>&1
A shell rm -f "/data/local/tmp/$n.xml"
[ -f "$x" ] && [ -s "$x" ] || { echo "no dump"; exit 1; }
if [ "$mode" = post ]; then
  case "$D" in member|operator) ;; *) rm -f "$x"; echo "post needs a test account (member or operator): dump deleted"; exit 1 ;; esac
  pw=$(grep -c 'password="true"' "$x")
  # counts fail closed: an empty or non-numeric count (grep could not read the dump) deletes the dump
  # unread, one fixed line naming the count, exit 3: pw before the values are fetched, vh before it is tested.
  case "$pw" in ''|*[!0-9]*) pats=""; rm -f "$x"; echo "password node count failed closed (not a number): dump deleted unread"; exit 3 ;; esac
  # pattern fetch fails closed: a fetch exit other than 0, or fewer than 2 patterns (one account's address
  # and password; at least 2: the two lines of "$ANDVARI_FOLD_VALUES" two), deletes the dump unread, one fixed line, exit 3 (values only
  # in this variable).
  { [ -f "${ANDVARI_FOLD_VALUES:-}" ] && [ -x "${ANDVARI_FOLD_VALUES:-}" ]; } || { rm -f "$x"; echo "ANDVARI_FOLD_VALUES is not an executable file: dump deleted unread"; exit 3; }
  pats=$("$ANDVARI_FOLD_VALUES" two "$D" 2>/dev/null); rc=$?
  np=$(printf '%s\n' "$pats" | grep -c .)
  ne=$(printf '%s\n' "$pats" | grep -c -v .)
  { [ "$rc" -eq 0 ] && [ "$np" -ge 2 ] && [ "$ne" -eq 0 ]; } || { pats=""; rm -f "$x"; echo "values refused (exit $rc, patterns $np, $ne empty lines): dump deleted unread"; exit 3; }
  vh=$(printf '%s\n' "$pats" | grep -c -F -f - "$x"); pats=""
  case "$vh" in ''|*[!0-9]*) pats=""; rm -f "$x"; echo "value line count failed closed (not a number): dump deleted unread"; exit 3 ;; esac
  if [ "$pw" -gt 0 ] || [ "$vh" -gt 0 ]; then rm -f "$x"; echo "deleted unread (password nodes $pw, value lines $vh)"; exit 2; fi
  echo "post: no password node, no value"
fi
grep -o -E '<node [^>]*>' "$x" | sed -E 's/ text="[^"]*"//; s/ content-desc="[^"]*"//' \
  | sed -E 's/.*(resource-id="[^"]*").*(class="[^"]*").* (clickable="[^"]*").*(focused="[^"]*").*(password="[^"]*").*(bounds="[^"]*").*/\2 \3 \4 \5 \6 \1/' \
  | grep -E 'EditText|clickable="true"|focused="true"|password="true"' | head -n 30
