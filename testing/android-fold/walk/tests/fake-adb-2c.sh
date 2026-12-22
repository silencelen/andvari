#!/bin/bash
# fake-adb-2c.sh: the 2c tests' stand-in for /usr/bin/adb, reached only through WALK1_2C_TEST_ADB from
# tests/work/2c/bin. Connects to nothing. It appends its argv to work/2c/adb.log and answers only:
#   -s <the test serial> get-state            -> device (FAKE_ADB_STATE=offline: nothing, exit 1)
#   -s <serial> shell <cmd> | shell -T <cmd>  -> <cmd> run by /bin/sh (dash: POSIX, as the phone's mksh) with
#                                                stand-ins for settings and pm on work/2c/phone; -T passes stdin
#                                                through (no tty), as the real road; without -T stdin is /dev/null
#   -s <serial> uninstall <package>           -> Success, or Failure [DELETE_FAILED_INTERNAL_ERROR] with exit 1
# The phone: phone/s-<key> ("set" + value, or "unset"), phone/pkgs (one package per line), phone/ops.log (each settings
# write as put|put-empty|put-null|delete <key>, each uninstall).
#   FAKE_ADB_STATE offline | FAKE_UNINSTALL fail | FAKE_PM fail | FAKE_SETTINGS_FAIL 1 (every settings get fails) |
#   FAKE_SETTINGS_STUCK <key> (writes to it change nothing)
set -u
H=$(cd "$(/usr/bin/dirname "$0")" && pwd -P)
WK=$H/work/2c
printf '%s\n' "$*" >> "$WK/adb.log"
{ [ $# -ge 3 ] && [ "$1" = -s ] && [ "$2" = 192.0.2.10:5555 ]; } || { echo "fake-adb-2c: unexpected (CANARY-ADB)" >&2; exit 97; }
shift 2
export PH=$WK/phone FAKE_SETTINGS_FAIL=${FAKE_SETTINGS_FAIL:-} FAKE_SETTINGS_STUCK=${FAKE_SETTINGS_STUCK:-} FAKE_PM=${FAKE_PM:-}
PRE='
settings() {
  [ "$2" = secure ] || return 2
  case $3 in autofill_service|credential_service|credential_service_primary|enabled_accessibility_services|accessibility_enabled) ;; *) return 2 ;; esac
  f=$PH/s-$3
  case $1 in
    get) [ $# -eq 3 ] || return 2
         [ -z "$FAKE_SETTINGS_FAIL" ] || return 1
         if [ -f "$f" ] && [ "$(sed -n 1p "$f")" = set ]; then sed -n 2p "$f"; else echo null; fi ;;
    put) [ $# -eq 4 ] || return 2
         if [ "$4" = null ]; then echo "put-null $3" >> "$PH/ops.log"; elif [ -z "$4" ]; then echo "put-empty $3" >> "$PH/ops.log"; else echo "put $3" >> "$PH/ops.log"; fi
         [ "$FAKE_SETTINGS_STUCK" = "$3" ] || printf "set\n%s\n" "$4" > "$f" ;;
    delete) [ $# -eq 3 ] || return 2
         echo "delete $3" >> "$PH/ops.log"
         [ "$FAKE_SETTINGS_STUCK" = "$3" ] || printf "unset\n" > "$f" ;;
    *) return 2 ;;
  esac
}
pm() {
  [ "$FAKE_PM" = fail ] && return 1
  [ "$*" = "list packages --user 0" ] || return 2
  sed "s/^/package:/" "$PH/pkgs"
}
'
case $1 in
  get-state) [ $# -eq 1 ] || exit 97
    if [ "${FAKE_ADB_STATE:-device}" = device ]; then echo device; else exit 1; fi ;;
  shell)
    if [ "${2:-}" = -T ] && [ $# -eq 3 ]; then exec /bin/sh -c "$PRE
$3"
    elif [ $# -eq 2 ]; then exec /bin/sh -c "$PRE
$2" < /dev/null
    else exit 97; fi ;;
  uninstall) [ $# -eq 2 ] || exit 97
    echo "uninstall $2" >> "$WK/phone/ops.log"
    if [ "${FAKE_UNINSTALL:-}" != fail ] && /usr/bin/grep -q -x -F -- "$2" "$WK/phone/pkgs"; then
      rest=$(/usr/bin/grep -v -x -F -- "$2" "$WK/phone/pkgs"); printf '%s\n' "$rest" | /usr/bin/sed '/^$/d' > "$WK/phone/pkgs"; echo Success
    else echo "Failure [DELETE_FAILED_INTERNAL_ERROR]"; exit 1; fi ;;
  *) exit 97 ;;
esac
