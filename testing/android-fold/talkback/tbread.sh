#!/bin/bash -p
# tbread.sh: the TalkBack read of the Fold walk. Three roads, each adb under timeout -k 5 90, stdin from /dev/null,
# stderr to /dev/null, piped straight into tbread.py under timeout -k 5 150 (its stderr to /dev/null): 1 exec-out
# "uiautomator dump /dev/tty"; 2 the same to /dev/stdout; 3 shell -tt (a pty) to /dev/tty. A road whose stream holds
# no XML at all (reader exit 3), or whose adb timed out (unless its reader said refused), passes to the next. A reader
# that timed out or crashed gives "error": the 64 MiB cap bounds its input, not its time. Nothing is written on the
# phone or on this machine.
# The reader's answer is held; then, whatever it was, a count-only check (timeout -k 5 20) that
# /sdcard/window_dump.xml (uiautomator's default path, shared storage) does not exist. On anything but 0:
# STOP-window-dump is written first (umask 077: the UTC time and the before count), the file removed (timeout -k 5
# 20), the removal re-checked and its count appended, the marker checked non-empty; then "error", exit 5, written or
# not. Every reader in this folder then refuses until a person has checked it and removed the marker. Run it DIRECTLY
# (./tbread.sh), so the -p shebang holds. run.env (beside this script) is parsed, never sourced: S. Every tool is
# called by its absolute path. Only the offline tests' copies may shorten the reader's allowance (WALK1_TEST_RT, under
# the WALK1_TEST_ADB guard); set anywhere else, it is an error before anything else is read.
# Prints only "refused", "error", or the three answers. Exit: 0 answers; 2 error; 4 refused; 5 STOP.
set -u
D=$(cd "$(/usr/bin/dirname "$0")" && pwd -P) || { echo "error"; exit 2; }
ADB=/usr/bin/adb RT=150
if [ -n "${WALK1_TEST_ADB:-}" ]; then   # only the offline tests' copies in tests/work/bin, with that tree's fake adb
  case "$D" in */talkback/tests/work/bin) ;; *) echo "error"; exit 2 ;; esac
  [ "$WALK1_TEST_ADB" = "${D%/work/bin}/fake-adb.sh" ] || { echo "error"; exit 2; }
  ADB=$WALK1_TEST_ADB
  if [ -n "${WALK1_TEST_RT:-}" ]; then   # the reader's allowance, shortened by those tests only
    [[ $WALK1_TEST_RT =~ ^[1-9][0-9]{0,2}$ ]] || { echo "error"; exit 2; }
    RT=$WALK1_TEST_RT
  fi
elif [ -n "${WALK1_TEST_RT:-}" ]; then
  echo "error"; exit 2
fi
[ -e "$D/STOP-window-dump" ] && { echo "error"; exit 5; }
S=$(/usr/bin/sed -n -E 's/^S=([A-Za-z0-9._:-]{1,64})$/\1/p' "$D/run.env" 2>/dev/null)
{ [ $# -eq 0 ] && [[ $S =~ ^[A-Za-z0-9._:-]{1,64}$ ]]; } || { echo "error"; exit 2; }
TO=/usr/bin/timeout
PY=/usr/bin/python3
road() {   # road <adb arguments...>: one road into the reader, adb and the reader each under its own time-out
  "$TO" -k 5 90 "$ADB" -s "$S" "$@" </dev/null 2>/dev/null | "$TO" -k 5 "$RT" "$PY" -I "$D/tbread.py" 2>/dev/null
  local st=("${PIPESTATUS[@]}")
  case ${st[1]} in 0|2|3|4) ;; *) return "${st[1]}" ;; esac   # the reader timed out (124, 137) or crashed: error
  if [ "${st[1]}" -ne 4 ] && { [ "${st[0]}" -eq 124 ] || [ "${st[0]}" -eq 137 ]; }; then return 3; fi
  return "${st[1]}"
}
ans="error" rc=2
for n in 1 2 3; do
  case $n in
    1) ans=$(road exec-out uiautomator dump /dev/tty); rc=$? ;;
    2) ans=$(road exec-out uiautomator dump /dev/stdout); rc=$? ;;
    3) ans=$(road shell -tt uiautomator dump /dev/tty); rc=$? ;;
  esac
  case $rc in
    0|2|4) break ;;
    3) ans="error" rc=2 ;;
    *) ans="error" rc=2; break ;;
  esac
done
wd() { "$TO" -k 5 20 "$ADB" -s "$S" shell 'if [ -e /sdcard/window_dump.xml ]; then echo 1; else echo 0; fi' </dev/null 2>/dev/null | /usr/bin/tr -d '\r'; }
before=$(wd)
if [ "$before" != "0" ]; then
  case $before in 1) ;; *) before=other ;; esac
  ( umask 077; printf '%s before=%s' "$(/usr/bin/date -u '+%Y-%m-%dT%H:%M:%SZ')" "$before" > "$D/STOP-window-dump" ) 2>/dev/null
  "$TO" -k 5 20 "$ADB" -s "$S" shell 'rm -f /sdcard/window_dump.xml' </dev/null >/dev/null 2>&1
  after=$(wd)
  case $after in 0|1) ;; *) after=other ;; esac
  ( umask 077; printf ' after=%s\n' "$after" >> "$D/STOP-window-dump" ) 2>/dev/null
  if [ -s "$D/STOP-window-dump" ]; then echo "error"; exit 5; fi
  echo "error"   # the marker could not be written: still error, exit 5 (then stop the walk yourself)
  exit 5
fi
printf '%s\n' "$ans"
exit "$rc"
