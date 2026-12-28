#!/bin/bash
# confirm.sh <test account>: andvari dev's "Confirm it's you" dialog (one master-password field, Cancel, Confirm).
# The road: with the keyboard already up and BEFORE the first character, one dump gives the field and the
# Confirm button (found by its own label only: labels never print other text); the field must be empty (count-only);
# focus check (password); the password by the pipe; tap Confirm; adump.sh post (deleted unread on a password node or value).
set -u
RUN=${ANDVARI_FOLD_RUN:?set ANDVARI_FOLD_RUN to the run folder}
. "$RUN/run.env"
D=${1:?usage: confirm.sh member|operator}
case "$D" in member|operator) ;; *) echo "not a test account (member or operator): $D"; exit 1 ;; esac
A() { /usr/bin/adb -s "$S" "$@"; }
say() { printf '[confirm %s] %s\n' "$(date +%H:%M:%S)" "$*"; }
stop() { say "STOP: $*"; exit 1; }
b4() { printf '%s' "$1" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p'; }
n=cf-pre-$(date +%H%M%S); x=$RUN/evidence/$n.xml
A shell uiautomator dump "/data/local/tmp/$n.xml" >/dev/null 2>&1; A pull "/data/local/tmp/$n.xml" "$x" >/dev/null 2>&1; A shell rm -f "/data/local/tmp/$n.xml"
[ -s "$x" ] || stop "no dump"
nodes=$(grep -o -E '<node [^>]*>' "$x"); rm -f -- "$x"
p=$(printf '%s\n' "$nodes" | grep -F 'class="android.widget.EditText"' | grep -F 'password="true"')
[ "$(printf '%s\n' "$p" | grep -c .)" -eq 1 ] || stop "not exactly one password field"
[ "$(printf '%s' "$p" | grep -c -F 'text=""')" -eq 1 ] || stop "the password field is NOT empty"
c=$(printf '%s\n' "$nodes" | grep -F 'text="Confirm"' | head -n 1); nodes=""
set -- $(b4 "$c"); [ $# -eq 4 ] || stop "no Confirm button (nothing typed)"
cx=$(( ($1 + $3) / 2 )); cy=$(( ($2 + $4) / 2 ))
say "positions (keyboard up, before typing): Confirm $cx,$cy"
bash "$RUN/focus.sh" password || stop "focus is not the password field (nothing typed)"
if ! bash "$RUN/type-value.sh" "$D/password"; then
  A shell am force-stop com.andvaripass.app.dev >/dev/null 2>&1
  stop "the password was not typed, or not in full: andvari dev was force-stopped, so nothing typed is left in the field (Confirm NOT tapped)"
fi
sleep 1
A shell input tap "$cx" "$cy"; say "tapped Confirm"
sleep 4
bash "$RUN/adump.sh" post "cf-after-$(date +%H%M%S)" "$D"
