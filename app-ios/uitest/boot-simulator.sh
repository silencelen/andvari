#!/usr/bin/env bash
# Creates and boots a fresh iPhone simulator on iOS 18.6, or the iOS that UITEST_IOS names, trusts the test site's CA in it,
# and enrolls its Face ID. Prints the device's UDID on the last line. macOS only.
# Usage: app-ios/uitest/boot-simulator.sh [ca.pem]
# Without the certificate (the job of pictures, which serves no test site) no CA is trusted; every other job passes it.
# UITEST_DEVICE_ENDINGS (optional, endings separated by spaces, the first one found wins) replaces the four preferred
# device types; where it is set and no supported iPhone type has one of its endings, the script stops with an error.
# UITEST_IOS (18.6 where it is not set) is the iOS of the simulator: fetched first where it is not installed. Xcode 26
# fetches an iOS older than its own; where it cannot, the script stops with an error.
set -euo pipefail
CA="${1:-}"
NAME="andvari-uitest"

xcrun simctl delete "$NAME" > /dev/null 2>&1 || true
export UITEST_IOS="${UITEST_IOS:-18.6}"
if ! xcrun simctl list -j runtimes | python3 -c '
import json, os, sys
have = [r["version"] for r in json.load(sys.stdin)["runtimes"] if r.get("isAvailable") and r["identifier"].startswith("com.apple.CoreSimulator.SimRuntime.iOS")]
sys.exit(0 if os.environ["UITEST_IOS"] in have else 1)
'; then
  echo "boot-simulator.sh: iOS $UITEST_IOS is not installed; it is fetched" >&2
  df -h / >&2
  xcodebuild -downloadPlatform iOS -buildVersion "$UITEST_IOS" >&2
fi
read -r RUNTIME DEVICE_TYPE < <(xcrun simctl list -j runtimes devicetypes | python3 -c '
import json, os, sys
data = json.load(sys.stdin)
runtimes = [r for r in data["runtimes"] if r.get("isAvailable") and r.get("platform", "iOS") == "iOS" and r["identifier"].startswith("com.apple.CoreSimulator.SimRuntime.iOS")]
asked = os.environ["UITEST_IOS"]
runtimes = [r for r in runtimes if r["version"] == asked]
if not runtimes:
    sys.exit("boot-simulator.sh: iOS " + asked + " is not installed")
runtimes.sort(key=lambda r: [int(p) for p in r["version"].split(".")])
runtime = runtimes[-1]
supported = [d["identifier"] for d in runtime.get("supportedDeviceTypes", []) if d.get("productFamily") == "iPhone"]
wanted = os.environ.get("UITEST_DEVICE_ENDINGS", "").split()
if wanted:
    # Only a type with one of the endings asked for: a picture on another phone is of no use.
    chosen = [d for e in wanted for d in supported if d.endswith(e)]
    if not chosen:
        sys.exit("boot-simulator.sh: no supported iPhone type ends with one of: " + " ".join(wanted))
    print(runtime["identifier"], chosen[0])
    sys.exit(0)
# A Face ID phone of the current line when there is one; any iPhone otherwise.
preferred = [d for d in supported if d.endswith(("iPhone-17", "iPhone-17-Pro", "iPhone-16", "iPhone-16-Pro"))]
print(runtime["identifier"], (preferred or supported)[0])
')
if [ -z "${DEVICE_TYPE:-}" ]; then
  echo "boot-simulator.sh: no device type was chosen" >&2
  exit 1
fi
echo "runtime: $RUNTIME, device type: $DEVICE_TYPE" >&2
UDID="$(xcrun simctl create "$NAME" "$DEVICE_TYPE" "$RUNTIME")"
xcrun simctl boot "$UDID"
xcrun simctl bootstatus "$UDID" -b >&2
if [ -n "$CA" ]; then
  xcrun simctl keychain "$UDID" add-root-cert "$CA"
fi
# The keyboard's one-time swipe-typing lesson covers the keys the tests type on.
for domain in com.apple.keyboard.preferences com.apple.Preferences; do
  xcrun simctl spawn "$UDID" defaults write "$domain" DidShowContinuousPathIntroduction -bool true || true
done
# Features > Face ID > Enrolled. The tests set it again from inside (Biometrics.swift).
xcrun simctl spawn "$UDID" notifyutil -s com.apple.BiometricKit.enrollmentChanged 1 >&2 || true
xcrun simctl spawn "$UDID" notifyutil -p com.apple.BiometricKit.enrollmentChanged >&2 || true
echo "$UDID"
