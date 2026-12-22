#!/bin/bash
# unlock.sh <test account>: andvari dev's unlock screen (one password field; the account named in the title, so no
# text of any dump is read). The road: tap the password field; ONE allowlist dump with the keyboard up and
# BEFORE the first character for positions; focus check (password); the password by the pipe; tap the first full-width
# button below the field (never the control inside the field: show-password); adump.sh post.
set -u
RUN=${ANDVARI_FOLD_RUN:?set ANDVARI_FOLD_RUN to the run folder}
. "$RUN/run.env"
D=${1:?usage: unlock.sh member|operator}
case "$D" in member|operator) ;; *) echo "not a test account (member or operator): $D"; exit 1 ;; esac
A() { /usr/bin/adb -s "$S" "$@"; }
say() { printf '[unlock %s] %s\n' "$(date +%H:%M:%S)" "$*"; }
stop() { say "STOP: $*"; exit 1; }
b4() { printf '%s' "$1" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p'; }
grab() { A shell uiautomator dump "/data/local/tmp/$1.xml" >/dev/null 2>&1; A pull "/data/local/tmp/$1.xml" "$RUN/evidence/$1.xml" >/dev/null 2>&1; A shell rm -f "/data/local/tmp/$1.xml"; [ -s "$RUN/evidence/$1.xml" ] && echo "$RUN/evidence/$1.xml"; }
pwnode() { grep -o -E '<node [^>]*>' "$1" | grep -F 'class="android.widget.EditText"' | grep -F 'password="true"' | head -n 1; }
x1=$(grab ul-pre-$(date +%H%M%S)) || stop "no dump"
p=$(pwnode "$x1"); [ -n "$p" ] || stop "no password field on screen"
[ "$(printf '%s' "$p" | grep -c -F 'text=""')" -eq 1 ] || { rm -f "$x1"; stop "the password field is NOT empty (dump deleted unread)"; }
set -- $(b4 "$p"); [ $# -eq 4 ] || stop "no field bounds"
A shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 )); say "tapped the password field"
sleep 2
x2=$(grab ul-kbd-$(date +%H%M%S)) || stop "no dump"
p=$(pwnode "$x2"); [ -n "$p" ] || stop "no password field with the keyboard up"
[ "$(printf '%s' "$p" | grep -c -F 'text=""')" -eq 1 ] || { rm -f "$x2"; stop "the password field is NOT empty (dump deleted unread)"; }
set -- $(b4 "$p"); [ $# -eq 4 ] || stop "no field bounds"
fbot=$4
bt=""
while IFS= read -r node; do
  set -- $(b4 "$node"); [ $# -eq 4 ] || continue
  [ "$2" -ge "$fbot" ] && [ $(( $3 - $1 )) -ge 600 ] && { bt="$(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))"; break; }
done < <(grep -o -E '<node [^>]*>' "$x2" | grep -F 'clickable="true"' | grep -v -F 'android.widget.EditText')
[ -n "$bt" ] || stop "no full-width button below the field with the keyboard up (nothing typed)"
say "positions (keyboard up): button $bt"
bash "$RUN/focus.sh" password || stop "focus is not the password field (nothing typed)"
if ! bash "$RUN/type-value.sh" "$D/password"; then
  A shell am force-stop com.andvaripass.app.dev >/dev/null 2>&1
  stop "the password was not typed, or not in full: andvari dev was force-stopped, so nothing typed is left in the field (button NOT tapped)"
fi
sleep 1
A shell input tap $bt; say "tapped the button at $bt"
sleep 10
bash "$RUN/adump.sh" post "ul-after-$(date +%H%M%S)" "$D"
