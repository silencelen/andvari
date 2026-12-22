#!/bin/bash
# type-value.sh <test value name>: types that value into the Fold's focused field, by one road only:
# "$ANDVARI_FOLD_VALUES" one <name> into a shell variable, then `adb shell -T` on stdin. No value in any argv; the values
# command's stderr and adb's stdout and stderr go to /dev/null; nothing of the value is printed. Nothing is typed unless
# the command exits 0 with exactly one non-empty line holding no ' (the phone shell's quote). Any other answer exits
# non-zero, and the callers stop. The caller taps the field first, and takes no dump or screenshot until the sign-in
# screen is gone.
# Exit: 0 typed; 2 ANDVARI_FOLD_VALUES not set or not executable; 3 no usable value (nothing typed); 4 adb failed (some
# of the value may be in the field).
set -u
RUN=${ANDVARI_FOLD_RUN:?set ANDVARI_FOLD_RUN to the run folder}
. "$RUN/run.env"
F=${1:?usage: type-value.sh <account>/<email|password>}
case "$F" in
  member/email|member/password|operator/email|operator/password) ;;
  *) echo "not a test value name (member or operator, then /email or /password): $F"; exit 1 ;;
esac
{ [ -f "${ANDVARI_FOLD_VALUES:-}" ] && [ -x "${ANDVARI_FOLD_VALUES:-}" ]; } || { echo "typed nothing: ANDVARI_FOLD_VALUES is not an executable file"; exit 2; }
# The x keeps every trailing newline, so a second line cannot hide behind the first.
v=$("$ANDVARI_FOLD_VALUES" one "$F" 2>/dev/null; r=$?; printf x; exit "$r"); rc=$?
v=${v%x}
[ "$rc" -eq 0 ] || { v=""; echo "typed nothing: the values command failed (exit $rc)"; exit 3; }
v=${v%$'\n'}
case "$v" in
  ''|*$'\n'*|*$'\r'*|*"'"*) v=""; echo "typed nothing: the value must be one line, not empty, with no ' and no carriage return"; exit 3 ;;
esac
# printf is a builtin: the value reaches adb's stdin, never an argv.
printf "input text '%s'\n" "$v" | /usr/bin/adb -s "$S" shell -T > /dev/null 2>&1; rc=$?
v=""
[ "$rc" -eq 0 ] || { echo "adb failed (exit $rc): part of the value may be in the field"; exit 4; }
echo "typed $F"
