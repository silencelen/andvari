#!/bin/bash
# signin2.sh <test account> <signin x> <signin y>: signs a test account in on the sign-in screen. Once the address
# field holds text, the screen's title becomes "Master password for <address>
# on ..." and wraps, which moves every field down (~204 px). So no position is taken after the first character:
# - both fields empty and no value on screen (count-only), else the dump goes unread and it STOPS;
# - tap the address field (pre-keyboard position), focus check (email), the address by the pipe;
# - TAB to the password field, focus check (password; else force-stop: the address goes), the
#   password by the pipe;
# - tap Sign in where it was measured before the walk, on the sign-in screen with made-up text in both fields (x 540:
#   a miss lands on a field body, never on the show-password control at x 923-986); then adump.sh post (deleted unread
#   while a password node remains).
set -u
RUN=${ANDVARI_FOLD_RUN:?set ANDVARI_FOLD_RUN to the run folder}
. "$RUN/run.env"
D=${1:?usage: signin2.sh member|operator <x> <y>}; SX=${2:?x}; SY=${3:?y}
case "$D" in member|operator) ;; *) echo "not a test account (member or operator): $D"; exit 1 ;; esac
A() { /usr/bin/adb -s "$S" "$@"; }
say() { printf '[signin2 %s] %s\n' "$(date +%H:%M:%S)" "$*"; }
stop() { say "STOP: $*"; exit 1; }
n=si2-pre-$(date +%H%M%S); x=$RUN/evidence/$n.xml
A shell uiautomator dump "/data/local/tmp/$n.xml" >/dev/null 2>&1; A pull "/data/local/tmp/$n.xml" "$x" >/dev/null 2>&1; A shell rm -f "/data/local/tmp/$n.xml"
[ -f "$x" ] && [ -s "$x" ] || stop "no dump"
et=$(grep -o -E '<node [^>]*>' "$x" | grep -F 'class="android.widget.EditText"')
[ "$(printf '%s\n' "$et" | grep -c .)" -eq 2 ] || { rm -f "$x"; stop "not exactly two fields on screen (dump deleted unread)"; }
[ "$(printf '%s\n' "$et" | grep -c -F 'text=""')" -eq 2 ] || { rm -f "$x"; stop "a field is NOT empty (dump deleted unread): nothing typed; report it as SECURITY.md says"; }
# pattern fetch fails closed: a fetch exit other than 0, or fewer than 4 patterns (valclean.sh's count),
# deletes the dump unread and STOPS before anything is typed (exit 5, so an exit 3 from signin2 is only adump.sh's
# refusal after typing). The values live only in this variable (no argv).
{ [ -f "${ANDVARI_FOLD_VALUES:-}" ] && [ -x "${ANDVARI_FOLD_VALUES:-}" ]; } || { rm -f "$x"; say "STOP: ANDVARI_FOLD_VALUES is not an executable file: dump deleted unread, nothing typed"; exit 5; }
pats=$("$ANDVARI_FOLD_VALUES" all 2>/dev/null); rc=$?
np=$(printf '%s\n' "$pats" | grep -c .)
ns=$(printf '%s\n' "$pats" | grep -c -v -E '^.{6,}$')
{ [ "$rc" -eq 0 ] && [ "$np" -ge 4 ] && [ "$ns" -eq 0 ]; } || { pats=""; rm -f "$x"; say "STOP: values refused (exit $rc, patterns $np, $ns shorter than 6 characters): dump deleted unread, nothing typed"; exit 5; }
vh=$(printf '%s\n' "$pats" | grep -c -F -f - "$x"); pats=""
# an empty or non-numeric value count (grep could not read the dump) is signin2's own refusal too: exit 5, nothing typed
case "$vh" in ''|*[!0-9]*) pats=""; rm -f "$x"; say "STOP: secret line count failed closed (not a number): dump deleted unread, nothing typed"; exit 5 ;; esac
[ "$vh" -eq 0 ] || { rm -f "$x"; stop "a test value is on screen (dump deleted unread): nothing typed; report it as SECURITY.md says"; }
e1=$(printf '%s\n' "$et" | grep -F 'password="false"' | head -n 1)
set -- $(printf '%s' "$e1" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p')
[ $# -eq 4 ] || stop "no address field bounds"
A shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 )); say "tapped the address field"
sleep 2
bash "$RUN/focus.sh" email || stop "focus is not the address field (nothing typed)"
if ! bash "$RUN/type-value.sh" "$D/email"; then
  A shell am force-stop com.andvaripass.app.dev >/dev/null 2>&1
  stop "the address was not typed, or not in full: andvari dev was force-stopped, so nothing typed is left in the field (password NOT typed)"
fi
sleep 1
A shell input keyevent KEYCODE_TAB; say "TAB"
sleep 1
if ! bash "$RUN/focus.sh" password; then
  A shell am force-stop com.andvaripass.app.dev >/dev/null 2>&1
  stop "focus is not the password field: andvari dev was force-stopped, so the typed address is cleared (password NOT typed)"
fi
if ! bash "$RUN/type-value.sh" "$D/password"; then
  A shell am force-stop com.andvaripass.app.dev >/dev/null 2>&1
  stop "the password was not typed, or not in full: andvari dev was force-stopped, so nothing typed is left in the field (Sign in NOT tapped)"
fi
sleep 1
A shell input tap "$SX" "$SY"; say "tapped Sign in at $SX,$SY"
sleep 12
bash "$RUN/adump.sh" post "si2-after-$(date +%H%M%S)" "$D"
