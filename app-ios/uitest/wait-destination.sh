#!/usr/bin/env bash
# Waits until xcodebuild lists the simulator with the given id among the scheme's destinations. xcodebuild keeps
# its own list of simulators, and that list can lag behind simctl after a fresh simulator is made and booted: a
# build started before then ends with "Unable to find a device matching the provided destination specifier".
# What xcodebuild lists is kept in the given file, and printed when the simulator never shows up. This script
# never fails: the build that follows says what is wrong. macOS only; run from the repository's root.
# Usage: app-ios/uitest/wait-destination.sh <udid> <file to keep the list in>
set -uo pipefail
UDID="${1:?usage: wait-destination.sh <udid> <file>}"
OUT="${2:?usage: wait-destination.sh <udid> <file>}"
n=0
while :; do
  xcodebuild -project app-ios/Andvari.xcodeproj -scheme AndvariUITests -showdestinations > "$OUT" 2>&1 || true
  n=$((n + 1))
  if grep -q "$UDID" "$OUT"; then
    echo "xcodebuild lists the simulator $UDID (try $n)"
    exit 0
  fi
  if [ "$n" -ge 6 ]; then break; fi
  sleep 20
done
echo "::warning::xcodebuild does not list the simulator $UDID after $n tries; what it lists:"
cat "$OUT"
exit 0
