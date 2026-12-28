#!/bin/bash -p
# bright.sh <seconds>: the Fold walk's brightness check (a dark flash between the pick and the fill). adb exec-out
# "screenrecord --display-id $DISP ... - 2>/dev/null" (raw h264 to stdout, no phone file; the phone-side 2>/dev/null
# keeps any warning out of the stream) piped into ffmpeg, which decodes in memory, scales to 32x32 and grays
# (rawvideo to stdout), piped into bright.py (its stderr to /dev/null): one line per frame, its index and mean
# brightness 0-255. Nothing stored on the phone or on this machine; only numbers printed. Run it DIRECTLY (./bright.sh), so
# the -p shebang holds. run.env is parsed, never sourced: S and DISP. Refuses while STOP-window-dump exists. Every
# tool is called by its absolute path. Exit: bright.py's (0 frames; 1 none; 2 error), 2 usage, 5 STOP.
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
SECS=${1:-}
{ [ $# -eq 1 ] && [[ $SECS =~ ^[1-9][0-9]{0,2}$ ]] && [ "$SECS" -le 180 ]; } || { echo "usage: bright.sh <seconds 1-180>"; exit 2; }
"$ADB" -s "$S" exec-out "screenrecord --display-id $DISP --output-format=h264 --time-limit $SECS - 2>/dev/null" </dev/null \
  | /usr/bin/ffmpeg -nostdin -loglevel error -f h264 -i pipe:0 -an -vf "scale=32:32:flags=area,format=gray" \
      -fps_mode passthrough -f rawvideo -pix_fmt gray pipe:1 \
  | /usr/bin/python3 -I "$D/bright.py" 32 32 2>/dev/null
exit "${PIPESTATUS[2]}"
