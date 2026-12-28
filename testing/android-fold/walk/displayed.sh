#!/bin/bash -p
# displayed.sh mark | read '<MM-DD hh:mm:ss.mmm>': times how fast the dev build shows its screens. mark prints the
# phone's current time. read runs ONE adb shell command whose own pipeline filters ON THE PHONE
# (logcat -d -s ActivityTaskManager -T '<time>' | grep -F 'Displayed com.andvaripass.app.dev/'; echo walk1-end),
# so no unfiltered logcat ever reaches this computer (ActivityTaskManager logs START lines with intents). The last
# line must be exactly walk1-end (the command ran to its end), else "adb failed". This computer filters the same
# way again and prints only those lines. The time must be a time from mark; its shape is checked before it is used.
# Run it DIRECTLY (./displayed.sh), so the -p shebang holds. run.env (in this tool's own folder) is parsed, never
# sourced: S. Refuses while STOP-window-dump exists in this folder. Every tool is called by its absolute path.
# Exit: 0 lines printed; 1 no such line; 2 usage or a bad time; 3 adb failed; 5 STOP.
set -u
D=$(cd "$(/usr/bin/dirname "$0")" && pwd -P) || { echo "error"; exit 2; }
[ -e "$D/STOP-window-dump" ] && { echo "error: STOP-window-dump is set: a screen dump was left on the phone; reads stop until you check it and remove this file"; exit 5; }
S=$(/usr/bin/sed -n -E 's/^S=([A-Za-z0-9._:-]{1,64})$/\1/p' "$D/run.env" 2>/dev/null)
ADB=/usr/bin/adb
if [ -n "${WALK1_TEST_ADB:-}" ]; then   # only the offline tests' copies in tests/work/bin, with that tree's fake adb
  case "$D" in */walk/tests/work/bin) ;; *) echo "error"; exit 2 ;; esac
  [ "$WALK1_TEST_ADB" = "${D%/work/bin}/fake-adb.sh" ] || { echo "error"; exit 2; }
  ADB=$WALK1_TEST_ADB
fi
[[ $S =~ ^[A-Za-z0-9._:-]{1,64}$ ]] || { echo "error: no phone serial in run.env"; exit 2; }
PAT='Displayed com.andvaripass.app.dev/'
TRE='^(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01]) ([01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9]\.[0-9]{3}$'
USAGE="usage: displayed.sh mark | read '<MM-DD hh:mm:ss.mmm>' (a time printed by mark)"
case "${1:-}" in
  mark)
    [ $# -eq 1 ] || { echo "$USAGE"; exit 2; }
    t=$("$ADB" -s "$S" shell "date '+%m-%d %H:%M:%S.000'" </dev/null 2>/dev/null | /usr/bin/tr -d '\r')
    [[ $t =~ $TRE ]] || { echo "no phone time"; exit 3; }
    printf '%s\n' "$t" ;;
  read)
    { [ $# -eq 2 ] && [[ $2 =~ $TRE ]]; } || { echo "$USAGE"; exit 2; }
    out=$("$ADB" -s "$S" shell "logcat -d -s ActivityTaskManager -T '$2' | grep -F '$PAT'; echo walk1-end" </dev/null 2>/dev/null | /usr/bin/tr -d '\r')
    [ "$(printf '%s\n' "$out" | /usr/bin/tail -n 1)" = "walk1-end" ] || { out=""; echo "adb failed"; exit 3; }
    lines=$(printf '%s\n' "$out" | /usr/bin/grep -F -- "$PAT")
    out=""
    [ -n "$lines" ] || exit 1
    printf '%s\n' "$lines" ;;
  *) echo "$USAGE"; exit 2 ;;
esac
