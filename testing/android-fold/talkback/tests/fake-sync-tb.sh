#!/bin/bash
# fake-sync-tb.sh: the TalkBack tests' stand-in for /usr/bin/sync, reached only through WALK1_TB_TEST_SYNC
# from tests/work/tb/bin. It syncs nothing. It notes each call in work/tb/phone/order.log as "sync <paths relative to
# the run folder>", so the tests see it in order with the phone's calls, and answers 0, except:
#   FAKE_SYNC_FAIL tmp|final|side-tmp|side-final: exit 1 for the call naming the before-file's temp (tmp), the
#     before-file and evidence/ (final), or the same two for the side before-file (side-tmp, side-final);
#   FAKE_SYNC_PLANT 1|side: on that temp's call, another hand's before-file (1) or side before-file (side) appears
#     (the rename must not overwrite it).
# Any other call: exit 97.
set -u
H=$(cd "$(/usr/bin/dirname "$0")" && pwd -P)
WK=$H/work/tb R=$H/work/tb/base/run-2026-12-19
[ "${1:-}" = -- ] || exit 97
shift
l=sync
for a in "$@"; do l="$l ${a#"$R/"}"; done
printf '%s\n' "$l" >> "$WK/phone/order.log"
case $l in
  "sync evidence/p0-talkback-before.txt.new")
    if [ "${FAKE_SYNC_PLANT:-}" = 1 ]; then printf 'another hand\n' > "$R/evidence/p0-talkback-before.txt"; fi
    if [ "${FAKE_SYNC_FAIL:-}" = tmp ]; then exit 1; fi ;;
  "sync evidence/p0-talkback-before.txt evidence")
    if [ "${FAKE_SYNC_FAIL:-}" = final ]; then exit 1; fi ;;
  "sync evidence/p0-a11y-side-before.txt.new")
    if [ "${FAKE_SYNC_PLANT:-}" = side ]; then printf 'another hand\n' > "$R/evidence/p0-a11y-side-before.txt"; fi
    if [ "${FAKE_SYNC_FAIL:-}" = side-tmp ]; then exit 1; fi ;;
  "sync evidence/p0-a11y-side-before.txt evidence")
    if [ "${FAKE_SYNC_FAIL:-}" = side-final ]; then exit 1; fi ;;
  *) exit 97 ;;
esac
exit 0
