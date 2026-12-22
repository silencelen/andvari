#!/bin/bash
# fake-adb.sh: the offline tests' stand-in for /usr/bin/adb (reached only through WALK1_TEST_ADB from tests/work/bin).
# Touches no phone and no network: it appends its argv to $FAKE_LOG, insists on -s fake-serial:5555, and answers the
# walk scripts' calls from synthetic data (mkframes.py, mkxml.py, ffmpeg lavfi, canned logcat lines). Every tool
# by absolute path, so it also runs with an empty PATH. The phone's /sdcard/window_dump.xml is the file $FAKE_WD
# ("1" = it exists). Anything else exits 98.
#   FAKE_FRAME   mkframes case for screencap. A screencap string WITHOUT the phone-side 2>/dev/null gets the
#                multi-display warning text before the frame, as on the Fold.
#   FAKE_LOGCAT  phone (filtered, then walk1-end) | raw (unfiltered, then walk1-end) | none (walk1-end only) |
#                cut (filtered lines, no walk1-end)
#   FAKE_DUMP    tty | stdout | tt (the road that gives XML) | wd (a road that drops the path: the dump lands in
#                /sdcard/window_dump.xml) | timeout (every road sends half a dump, then exits 124 as timed out) | none
#   FAKE_XML     mkxml case;  FAKE_WD_STUCK=1: rm leaves the file;  FAKE_WD_TIMEOUT=1: the check exits 124, silent
#   FAKE_MARKER  a path: the rm call logs "marker-at-rm yes|no" (whether that file exists when rm runs)
set -u
T=$(cd "$(/usr/bin/dirname "$0")" && pwd -P)
printf '%s\n' "$*" >> "${FAKE_LOG:?}"
{ [ "${1:-}" = "-s" ] && [ "${2:-}" = "fake-serial:5555" ]; } || { echo "fake adb: not -s fake-serial:5555" >&2; exit 99; }
shift 2
PY=/usr/bin/python3
PAT='Displayed com.andvaripass.app.dev/'
LRE="^logcat -d -s ActivityTaskManager -T '[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}\.[0-9]{3}' \| grep -F 'Displayed com\.andvaripass\.app\.dev/'; echo walk1-end$"
SCRE='^screencap -d [0-9]{1,20} 2>/dev/null$'
SCWARN='^screencap( -d [0-9]{1,20})?$'
SRRE='^screenrecord --display-id [0-9]{1,20} --output-format=h264 --time-limit [0-9]{1,3} - 2>/dev/null$'
WDQ='if [ -e /sdcard/window_dump.xml ]; then echo 1; else echo 0; fi'
lines() {
  printf '%s\r\n' "12-19 04:05:07.100  1234  1300 I ActivityTaskManager: START u0 {act=android.intent.action.VIEW dat=andvari://connect/FAKE-LINK-TOKEN-0000 cmp=com.andvaripass.app.dev/io.silencelen.andvari.app.MainActivity} from uid 2000" \
    "12-19 04:05:07.400  1234  1300 I ActivityTaskManager: Displayed com.andvaripass.app.dev/io.silencelen.andvari.app.autofill.AutofillUnlockActivity for user 0: +312ms" \
    "12-19 04:05:08.000  1234  1300 I ActivityTaskManager: Displayed com.android.chrome/org.chromium.chrome.browser.ChromeTabbedActivity for user 0: +500ms" \
    "12-19 04:05:09.000  1234  1300 I ActivityTaskManager: Displayed com.andvaripass.app/io.silencelen.andvari.app.MainActivity for user 0: +200ms" \
    "12-19 04:05:09.500  1234  1300 I ActivityTaskManager: Displayed com.andvaripass.app.dev/io.silencelen.andvari.app.autofill.CardFillConfirmActivity for user 0: +287ms"
}
dump() {   # dump <path> [crlf]: one uiautomator dump, by the road FAKE_DUMP names
  case "${FAKE_DUMP:-tty}" in
    wd) printf '1\n' > "${FAKE_WD:?}"; printf 'UI hierchary dumped to: /sdcard/window_dump.xml\n' ;;
    timeout) "$PY" -I "$T/mkxml.py" "${FAKE_XML:?}" | /usr/bin/head -c 600; exit 124 ;;
    # timeout-whole: every road sends a whole normal dump and its trailing line, then exits 124 as timed out
    timeout-whole) "$PY" -I "$T/mkxml.py" "${FAKE_XML:?}" ${2:+"$2"}; printf '\r\nUI hierchary dumped to: %s\r\n' "$1"; exit 124 ;;
    "$3") "$PY" -I "$T/mkxml.py" "${FAKE_XML:?}" ${2:+"$2"}; printf '\r\nUI hierchary dumped to: %s\r\n' "$1" ;;
    *) printf 'java.io.FileNotFoundException: %s: open failed: ENXIO\n' "$1" ;;
  esac
}
if [ $# -eq 2 ] && [ "$1" = exec-out ] && [[ $2 =~ $SCRE ]]; then
  exec "$PY" -I "$T/mkframes.py" "${FAKE_FRAME:?}"
elif [ "${1:-}" = exec-out ] && [[ "${*:2}" =~ $SCWARN ]]; then
  printf '[Warning] Multiple displays were found, but no display id was specified! Defaulting to the first display found, however this default is not guaranteed to be consistent across captures. A display id should be specified.\nA display ID can be specified with the [-d display-id] option.\nSee "dumpsys SurfaceFlinger --display-id" for valid display IDs.\n'
  exec "$PY" -I "$T/mkframes.py" "${FAKE_FRAME:?}"
elif [ $# -eq 2 ] && [ "$1" = exec-out ] && [[ $2 =~ $SRRE ]]; then
  exec /usr/bin/ffmpeg -nostdin -loglevel error -f lavfi -i "color=c=black:s=64x48:r=10:d=1" \
    -f lavfi -i "color=c=white:s=64x48:r=10:d=1" -filter_complex "[0:v][1:v]concat=n=2:v=1:a=0[v]" -map "[v]" \
    -c:v libx264 -pix_fmt yuv420p -f h264 pipe:1
elif [ $# -eq 2 ] && [ "$1" = shell ] && [ "$2" = "date '+%m-%d %H:%M:%S.000'" ]; then
  printf '12-19 04:05:06.000\r\n'
elif [ $# -eq 2 ] && [ "$1" = shell ] && [[ $2 =~ $LRE ]]; then
  case "${FAKE_LOGCAT:-phone}" in
    phone) lines | /usr/bin/grep -F "$PAT"; printf 'walk1-end\r\n' ;;
    raw) lines; printf 'walk1-end\r\n' ;;
    cut) lines | /usr/bin/grep -F "$PAT" ;;
    *) printf 'walk1-end\r\n' ;;
  esac
elif [ $# -eq 4 ] && [ "$1 $2 $3" = "exec-out uiautomator dump" ]; then
  case "$4" in /dev/tty) dump "$4" "" tty ;; /dev/stdout) dump "$4" "" stdout ;; *) exit 98 ;; esac
elif [ "$*" = "shell -tt uiautomator dump /dev/tty" ]; then
  dump /dev/tty crlf tt
elif [ $# -eq 2 ] && [ "$1" = shell ] && [ "$2" = "$WDQ" ]; then
  [ "${FAKE_WD_TIMEOUT:-0}" = 1 ] && exit 124
  printf '%s\r\n' "$(/usr/bin/cat "${FAKE_WD:?}" 2>/dev/null || echo 0)"
elif [ $# -eq 2 ] && [ "$1" = shell ] && [ "$2" = "rm -f /sdcard/window_dump.xml" ]; then
  [ -n "${FAKE_MARKER:-}" ] && { [ -s "$FAKE_MARKER" ] && echo "marker-at-rm yes" || echo "marker-at-rm no"; } >> "$FAKE_LOG"
  [ "${FAKE_WD_STUCK:-0}" = 1 ] || printf '0\n' > "${FAKE_WD:?}"
else
  echo "fake adb: unexpected call" >&2; exit 98
fi
