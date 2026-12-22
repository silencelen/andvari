#!/bin/bash
# fake-adb-tb.sh: the TalkBack tests' stand-in for /usr/bin/adb, reached only through WALK1_TB_TEST_ADB from
# tests/work/tb/bin. Connects to nothing. It appends its argv to work/tb/adb.log and answers only:
#   -s <the test serial> get-state  -> device (FAKE_ADB_STATE=offline: nothing, exit 1)
#   -s <serial> shell <cmd>         -> <cmd> run by /bin/sh (dash: POSIX, as the phone's mksh), stdin /dev/null, with
#                                      stand-ins for settings, pm and cmd on work/tb/phone
# The phone: phone/s-<key> ("set" + value, every line after the first; or "unset"; no file = unset) for the 2 TalkBack
# keys and the 3 side keys, phone/system (the system packages, one per line), phone/pkgs (every package: the system
# ones and any sideloaded), phone/services (the lines `cmd package query-services --components` prints, set per test,
# written as is; empty = "No services found").
# phone/order.log: every phone call in order, each with both before-files' states at that moment (file= and side= a
# sha256, none or link; tmp= and stmp= yes|no for their .new): get <key>, pm-list-system, pm-list-all,
# query-services, put <key>; and phone-change <key> or plant <what> for the moves of another hand (below). Never a value.
#   FAKE_ADB_STATE offline | FAKE_PM fail | FAKE_CMD fail | FAKE_CMD empty (query-services prints nothing, exit 0: an
#   empty list) | FAKE_SETTINGS_FAIL 1 (every settings get fails) |
#   FAKE_GET_FAIL_KEY <key> (that key's get fails) | FAKE_SETTINGS_STUCK <key> (writes to it change nothing) |
#   FAKE_CUT <n> (the n-th shell call gets no answer: nothing printed, exit 255, as a cut connection) | FAKE_CRLF 1
#   (every answer line ends in a carriage return, as through a terminal) | FAKE_SET_AT <n> with FAKE_SET_KEY <key> and
#   FAKE_SET_VAL <value> (another hand sets that key just before the n-th shell call) | FAKE_PLANT_AT <n> with
#   FAKE_PLANT before|tmplink|asidemain|asideside (just before the n-th shell call: another hand's before-file, a
#   dangling symlink at its .new, or another hand's file at the before-file's or the side before-file's stamped name
#   .aside-<FAKE_PLANT_STAMP>). phone/count-shell counts the shell calls.
set -u
H=$(cd "$(/usr/bin/dirname "$0")" && pwd -P)
WK=$H/work/tb
printf '%s\n' "$*" >> "$WK/adb.log"
{ [ $# -ge 3 ] && [ "$1" = -s ] && [ "$2" = 192.0.2.10:5555 ]; } || { echo "fake-adb-tb: unexpected (CANARY-ADB)" >&2; exit 97; }
shift 2
export PH=$WK/phone EVF=$WK/base/run-2026-12-19/evidence/p0-talkback-before.txt \
  EVS=$WK/base/run-2026-12-19/evidence/p0-a11y-side-before.txt FAKE_SETTINGS_FAIL=${FAKE_SETTINGS_FAIL:-} \
  FAKE_GET_FAIL_KEY=${FAKE_GET_FAIL_KEY:-} FAKE_SETTINGS_STUCK=${FAKE_SETTINGS_STUCK:-} FAKE_PM=${FAKE_PM:-} FAKE_CMD=${FAKE_CMD:-}
PRE='
fst() {
  if [ -L "$EVF" ]; then s=link; elif [ -f "$EVF" ]; then s=$(/usr/bin/sha256sum < "$EVF" | /usr/bin/cut -c1-64); else s=none; fi
  if [ -e "$EVF.new" ] || [ -L "$EVF.new" ]; then t=yes; else t=no; fi
  if [ -L "$EVS" ]; then u=link; elif [ -f "$EVS" ]; then u=$(/usr/bin/sha256sum < "$EVS" | /usr/bin/cut -c1-64); else u=none; fi
  if [ -e "$EVS.new" ] || [ -L "$EVS.new" ]; then w=yes; else w=no; fi
  echo "file=$s tmp=$t side=$u stmp=$w"
}
settings() {
  [ "$2" = secure ] || return 2
  case $3 in enabled_accessibility_services|accessibility_enabled|touch_exploration_enabled|accessibility_button_targets|accessibility_shortcut_target_service) ;; *) return 2 ;; esac
  f=$PH/s-$3
  case $1 in
    get) [ $# -eq 3 ] || return 2
         echo "get $3 $(fst)" >> "$PH/order.log"
         [ -z "$FAKE_SETTINGS_FAIL" ] || return 1
         [ "$FAKE_GET_FAIL_KEY" = "$3" ] && return 1
         if [ -f "$f" ] && [ "$(sed -n 1p "$f")" = set ]; then sed -n "2,\$p" "$f"; else echo null; fi ;;
    put) [ $# -eq 4 ] || return 2
         echo "put $3 $(fst)" >> "$PH/order.log"
         [ "$FAKE_SETTINGS_STUCK" = "$3" ] || printf "set\n%s\n" "$4" > "$f" ;;
    *) return 2 ;;
  esac
}
pm() {
  case $* in
    "list packages -s --user 0") echo "pm-list-system $(fst)" >> "$PH/order.log"; f=$PH/system ;;
    "list packages --user 0") echo "pm-list-all $(fst)" >> "$PH/order.log"; f=$PH/pkgs ;;
    *) echo "pm-other $(fst)" >> "$PH/order.log"; return 2 ;;
  esac
  [ "$FAKE_PM" = fail ] && return 1
  sed "s/^/package:/" "$f"
}
cmd() {
  echo "query-services $(fst)" >> "$PH/order.log"
  if [ "$FAKE_CMD" = fail ]; then echo "Unknown command: query-services"; return 255; fi
  [ "$*" = "package query-services --user 0 --components -a android.accessibilityservice.AccessibilityService" ] || return 2
  [ "$FAKE_CMD" = empty ] && return 0
  if [ -s "$PH/services" ]; then cat "$PH/services"; else echo "No services found"; fi
}
'
case $1 in
  get-state) [ $# -eq 1 ] || exit 97
    if [ "${FAKE_ADB_STATE:-device}" = device ]; then echo device; else exit 1; fi ;;
  shell) [ $# -eq 2 ] || exit 97
    n=1
    if [ -f "$WK/phone/count-shell" ]; then n=$(( $(/usr/bin/cat "$WK/phone/count-shell") + 1 )); fi
    printf '%s\n' "$n" > "$WK/phone/count-shell"
    [ "${FAKE_CUT:-}" = "$n" ] && exit 255
    if [ "${FAKE_SET_AT:-}" = "$n" ]; then
      case ${FAKE_SET_KEY:-} in enabled_accessibility_services|accessibility_enabled|touch_exploration_enabled|accessibility_button_targets|accessibility_shortcut_target_service) ;; *) exit 97 ;; esac
      printf 'set\n%s\n' "${FAKE_SET_VAL:-}" > "$WK/phone/s-$FAKE_SET_KEY"
      echo "phone-change $FAKE_SET_KEY" >> "$WK/phone/order.log"
    fi
    if [ "${FAKE_PLANT_AT:-}" = "$n" ]; then
      case ${FAKE_PLANT:-} in
        before) printf 'another hand\n' > "$EVF" ;;
        tmplink) /usr/bin/ln -s "$WK/nowhere-target" "$EVF.new" ;;
        asidemain) printf 'another hand\n' > "$EVF.aside-${FAKE_PLANT_STAMP:-x}" ;;
        asideside) printf 'another hand\n' > "$EVS.aside-${FAKE_PLANT_STAMP:-x}" ;;
        *) exit 97 ;;
      esac
      echo "plant $FAKE_PLANT" >> "$WK/phone/order.log"
    fi
    if [ "${FAKE_CRLF:-}" = 1 ]; then
      /bin/sh -c "$PRE
$2" < /dev/null | /usr/bin/sed 's/$/\r/'
      exit 0
    fi
    exec /bin/sh -c "$PRE
$2" < /dev/null ;;
  *) exit 97 ;;
esac
