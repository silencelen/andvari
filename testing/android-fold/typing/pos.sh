#!/bin/bash
# pos.sh <label>...: ALLOWLIST read for screens that name the account (e.g. andvari dev's Settings, whose title is the
# address): prints ONLY the bounds of nodes whose text or content-desc EQUALS one of the given fixed labels; no other
# text of the dump is ever printed or read; the dump file is deleted at once. (labels.sh deletes such dumps unread.)
set -u
RUN=${ANDVARI_FOLD_RUN:?set ANDVARI_FOLD_RUN to the run folder}
. "$RUN/run.env"
A() { /usr/bin/adb -s "$S" "$@"; }
n=pos-$(date +%H%M%S); x=$RUN/evidence/$n.xml
A shell uiautomator dump "/data/local/tmp/$n.xml" >/dev/null 2>&1
A pull "/data/local/tmp/$n.xml" "$x" >/dev/null 2>&1
A shell rm -f "/data/local/tmp/$n.xml"
[ -s "$x" ] || { echo "no dump"; exit 1; }
for l in "$@"; do
  b=$(grep -o -E '<node [^>]*>' "$x" | grep -F -e "text=\"$l\"" -e "content-desc=\"$l\"" | head -n 1 | grep -o -E 'bounds="[^"]*"')
  printf '%s: %s\n' "$l" "${b:--}"
done
rm -f -- "$x"
