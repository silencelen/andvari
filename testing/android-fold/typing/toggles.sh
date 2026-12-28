#!/bin/bash
# toggles.sh <label>...: for each GIVEN label on screen, its bounds and the checked flag of the switch, radio button or
# check box on the same row (the one whose vertical span overlaps the label's). Prints no other text; the dump is deleted.
set -u
RUN=${ANDVARI_FOLD_RUN:?set ANDVARI_FOLD_RUN to the run folder}
. "$RUN/run.env"
A() { /usr/bin/adb -s "$S" "$@"; }
n=tg-$(date +%H%M%S); x=$RUN/evidence/$n.xml
A shell uiautomator dump "/data/local/tmp/$n.xml" >/dev/null 2>&1
A pull "/data/local/tmp/$n.xml" "$x" >/dev/null 2>&1
A shell rm -f "/data/local/tmp/$n.xml"
[ -s "$x" ] || { echo "no dump"; exit 1; }
nodes=$(grep -o -E '<node [^>]*>' "$x"); rm -f -- "$x"
b4() { printf '%s' "$1" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p'; }
sw=$(printf '%s\n' "$nodes" | grep -E 'class="android\.widget\.(Switch|CompoundButton|RadioButton|CheckBox|ToggleButton)"|checkable="true"' | grep -o -E '(checked="[^"]*"|bounds="[^"]*")' | paste -d' ' - -)
for l in "$@"; do
  line=$(printf '%s\n' "$nodes" | grep -F -e "text=\"$l\"" -e "content-desc=\"$l\"" | head -n 1)
  [ -n "$line" ] || { printf '%s: -\n' "$l"; continue; }
  set -- $(b4 "$line"); ly1=$2; ly2=$4
  hit=""
  while IFS= read -r s; do
    [ -n "$s" ] || continue
    set -- $(b4 "$s"); [ $# -eq 4 ] || continue
    # the switch's row overlaps the label's row (allow the label to sit in a taller row)
    if [ "$2" -le $((ly2 + 60)) ] && [ "$4" -ge $((ly1 - 60)) ]; then hit=$(printf '%s' "$s" | grep -o -E 'checked="[^"]*"'); break; fi
  done <<< "$sw"
  printf '%s: label %s; %s\n' "$l" "$(printf '%s' "$line" | grep -o -E 'bounds="[^"]*"')" "${hit:-no toggle on its row}"
done
nodes=""
