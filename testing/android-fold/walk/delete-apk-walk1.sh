#!/bin/bash -p
# delete-apk-walk1.sh: the last step after a walk: deletes the dev APK named by ANDVARI_FOLD_APK, so the debuggable
# build does not stay on this computer. One file, by that path, deleted only when it is a plain file (a symlink is
# refused) whose sha256 matches ANDVARI_FOLD_APK_SHA256; then checked gone. Already gone: nothing deleted, exit 0
# (safe to run twice). The folder stays. Never touched here: the fill-target APK.
# No arguments. Run it DIRECTLY (./delete-apk-walk1.sh), after the walk has been stopped. Prints only fixed lines.
# Exit: 0 deleted and checked gone, or already gone; 1 the delete did not take; 2 usage, not run directly, or a test
# setting outside the test tree; 3 refused, nothing deleted: a symlink, not a plain file, or the sum does not match.
set -u
umask 077
case $- in *p*) ;; *) echo "error: run it directly (./delete-apk-walk1.sh), so its -p shebang holds"; exit 2 ;; esac
D=$(cd "$(/usr/bin/dirname "$0")" && pwd -P) || { echo "error"; exit 2; }
cd / || { echo "error"; exit 2; }
[ $# -eq 0 ] || { echo "usage: delete-apk-walk1.sh (no arguments)"; exit 2; }
F=${ANDVARI_FOLD_APK:-}
WANT=${ANDVARI_FOLD_APK_SHA256:-}
{ [ -n "$F" ] && [ -n "$WANT" ]; } || { echo "error: ANDVARI_FOLD_APK and ANDVARI_FOLD_APK_SHA256 must both be set (your dev APK and its sha256)"; exit 2; }
if [ -n "${WALK1_2C_TEST_ADB:-}${WALK1_2C_TEST_SSH:-}" ]; then   # only the offline tests' copy: a placeholder file in that tree, its own fixed sum
  case "$D" in */walk/tests/work/2c/bin) ;; *) echo "error: test settings outside the test tree"; exit 2 ;; esac
  TT=${D%/work/2c/bin}
  { [ "${WALK1_2C_TEST_ADB:-}" = "$TT/fake-adb-2c.sh" ] && [ "${WALK1_2C_TEST_SSH:-}" = "$TT/fake-ssh-2c.sh" ]; } \
    || { echo "error: test settings outside the test tree"; exit 2; }
  F=${D%/bin}/apk/andvari-dev-test.apk
  WANT=19eee1bf97baeca9477ca8201a70245d207ebe33df841f079185171ef7df8407
fi
SHA=/usr/bin/sha256sum SED=/usr/bin/sed
say() { printf '[apk %s] %s\n' "$(/usr/bin/date +%H:%M:%S)" "$*"; }
if [ -L "$F" ]; then say "REFUSED: the dev APK's path is a symlink: nothing deleted"; exit 3; fi
if [ ! -e "$F" ]; then say "the dev APK is not at its path: already gone, nothing deleted"; exit 0; fi
[ -f "$F" ] || { say "REFUSED: the dev APK's path is not a plain file: nothing deleted"; exit 3; }
s=$("$SHA" 2>/dev/null < "$F" | "$SED" -n -E 's/^([0-9a-f]{64})  -$/\1/p')
[ "$s" = "$WANT" ] || { say "REFUSED: the dev APK's sha256 does not match its pinned sum: nothing deleted"; exit 3; }
say "the dev APK matches its pinned sum"
if [ -L "$F" ] || [ ! -f "$F" ]; then say "REFUSED: the dev APK's path changed before the delete: nothing deleted"; exit 3; fi
/usr/bin/rm -f -- "$F"
if [ -e "$F" ] || [ -L "$F" ]; then say "the dev APK is STILL there"; exit 1; fi
say "the dev APK is deleted and checked gone"
say "not touched: the fill-target APK (this tool deletes only the dev APK)"
exit 0
