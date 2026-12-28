#!/bin/bash
# focus.sh email|password: the focus check before each typed value. Reads ONLY the current
# editor block of `dumpsys input_method` (curEditorInfo: its inputType hex and package; no field text) and exits 0 only if
# andvari dev's focused field is an email field (variation 0x20 or 0xd0) or a password field (0x80 or 0xe0; never the
# visible-password 0x90). Anything else: STOP, nothing typed.
set -u
RUN=${ANDVARI_FOLD_RUN:?set ANDVARI_FOLD_RUN to the run folder}
. "$RUN/run.env"
want=${1:?usage: focus.sh email|password}
blk=$(/usr/bin/adb -s "$S" shell dumpsys input_method 2>/dev/null | tr -d '\r' | grep -A6 -m1 'curEditorInfo:')
it=$(printf '%s\n' "$blk" | sed -n 's/.*inputType=\(0x[0-9a-fA-F]*\).*/\1/p' | head -n 1)
pk=$(printf '%s\n' "$blk" | grep -c 'packageName=com.andvaripass.app.dev ')
[ -n "$it" ] || { echo "FOCUS: no current editor: STOP"; exit 1; }
v=$(( it )); cls=$(( v & 0xF )); var=$(( v & 0xFF0 ))
printf 'FOCUS: inputType=%s (class 0x%x, variation 0x%x); andvari dev editor: %s\n' "$it" "$cls" "$var" "$pk"
{ [ "$pk" -eq 1 ] && [ "$cls" -eq 1 ]; } || { echo "FOCUS: not andvari dev's text field: STOP"; exit 1; }
ok=""
case "$want" in
  email)    { [ "$var" -eq $((0x20)) ] || [ "$var" -eq $((0xd0)) ]; } && ok=1 ;;
  password) { [ "$var" -eq $((0x80)) ] || [ "$var" -eq $((0xe0)) ]; } && ok=1 ;;
  *) echo "usage: focus.sh email|password"; exit 1 ;;
esac
[ -n "$ok" ] && { echo "FOCUS: the $want field: OK"; exit 0; }
echo "FOCUS: not the $want field: STOP"; exit 1
