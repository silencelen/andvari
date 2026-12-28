#!/bin/bash -p
# strips.sh place|read <strips.json>: the Fold walk's fill evidence by border colour.
# Streams ONE raw frame of display $DISP (adb exec-out "screencap -d $DISP 2>/dev/null": RAW, no -p; the
# phone-side 2>/dev/null keeps screencap's multi-display warning out of the frame stream) straight into strips.py
# (its stderr to /dev/null): no file, no tee, nothing stored on the phone or on this machine. strips.py prints only
# rectangles and a count (place), or the three control lines then the field lines and one verdict line (read). Place
# from a frame of the EMPTY page (field focused, keyboard or suggestions up, before any fill) and copy the printed
# rectangles into the run record before the first fill. On "control changed", re-place from an empty-page frame.
# Run it DIRECTLY (./strips.sh), so the -p shebang holds. run.env is parsed, never sourced: S (adb serial) and DISP
# (display id). Refuses while STOP-window-dump exists. Every tool is called by its absolute path.
# Exit: strips.py's (0 done; 2 unreadable, usage or error; 3 changed; 4 a field unclear; 5 place refused); 5 STOP.
set -u
D=$(cd "$(/usr/bin/dirname "$0")" && pwd -P) || { echo "error"; exit 2; }
[ -e "$D/STOP-window-dump" ] && { echo "error: STOP-window-dump is set: a screen dump was left on the phone; reads stop until you check it and remove this file"; exit 5; }
S=$(/usr/bin/sed -n -E 's/^S=([A-Za-z0-9._:-]{1,64})$/\1/p' "$D/run.env" 2>/dev/null)
DISP=$(/usr/bin/sed -n -E 's/^DISP=([0-9]{1,20})$/\1/p' "$D/run.env" 2>/dev/null)
ADB=/usr/bin/adb
if [ -n "${WALK1_TEST_ADB:-}" ]; then   # only the offline tests' copies in tests/work/bin, with that tree's fake adb
  case "$D" in */talkback/tests/work/bin) ;; *) echo "error"; exit 2 ;; esac
  [ "$WALK1_TEST_ADB" = "${D%/work/bin}/fake-adb.sh" ] || { echo "error"; exit 2; }
  ADB=$WALK1_TEST_ADB
fi
[[ $S =~ ^[A-Za-z0-9._:-]{1,64}$ ]] || { echo "error: no phone serial in run.env"; exit 2; }
[[ $DISP =~ ^[0-9]{1,20}$ ]] || { echo "error: no display id in run.env"; exit 2; }
case "${1:-}" in place|read) ;; *) echo "usage: strips.sh place|read <strips.json>"; exit 2 ;; esac
{ [ $# -eq 2 ] && [[ $2 == *.json ]]; } || { echo "usage: strips.sh place|read <strips.json>"; exit 2; }
"$ADB" -s "$S" exec-out "screencap -d $DISP 2>/dev/null" </dev/null | /usr/bin/python3 -I "$D/strips.py" "$1" "$2" 2>/dev/null
exit "${PIPESTATUS[1]}"
