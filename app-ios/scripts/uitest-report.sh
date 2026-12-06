#!/usr/bin/env bash
# Downloads what an "iOS UI tests" run kept and prints its summary, for a reader with no Mac.
# Usage: app-ios/scripts/uitest-report.sh <run id> [directory]     (needs gh, signed in)
# A run keeps one artifact per part, ios-uitest-part-1 to ios-uitest-part-3, each downloaded into
# <directory>/part-<n>; a run from before the parts kept one, ios-uitest, downloaded into <directory> itself.
# Afterwards, in each: uitest-summary.json, screenshots/<Class>.<test>__NN_<step>.png, server.log,
# xcodebuild-test.log and AndvariUITests.xcresult.
set -euo pipefail
RUN="${1:?usage: uitest-report.sh <run id> [directory]}"
OUT="${2:-uitest-run-$RUN}"
REPO="${UITEST_REPO:-silencelen/andvari}"
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

report() {
  python3 "$HERE/../uitest/summarize.py" "$1/uitest-summary.json" || true
  echo "screenshots: $1/screenshots ($(find "$1/screenshots" -name '*.png' 2> /dev/null | wc -l | tr -d ' ') files)"
}

NL=$'\n'
NAMES="$NL$(gh api "repos/$REPO/actions/runs/$RUN/artifacts" --paginate --jq '.artifacts[].name')$NL"
mkdir -p "$OUT"
PARTS=""
for n in 1 2 3; do
  case "$NAMES" in
    *"${NL}ios-uitest-part-$n$NL"*)
      gh run download "$RUN" --repo "$REPO" --name "ios-uitest-part-$n" --dir "$OUT/part-$n"
      PARTS="$PARTS $n"
      ;;
  esac
done
if [ -z "$PARTS" ]; then
  case "$NAMES" in
    *"${NL}ios-uitest$NL"*) gh run download "$RUN" --repo "$REPO" --name ios-uitest --dir "$OUT" ;;
    *) echo "run $RUN kept no UI test results" >&2 ;;
  esac
fi
gh run view "$RUN" --repo "$REPO" --json conclusion,headBranch,headSha,url \
  --jq '"run \(.url)  \(.headBranch) \(.headSha[0:8])  conclusion: \(.conclusion)"'
if [ -n "$PARTS" ]; then
  for n in 1 2 3; do
    case "$PARTS " in
      *" $n "*) echo "part $n of 3:"; report "$OUT/part-$n" ;;
      *) echo "part $n of 3: kept no results" ;;
    esac
  done
else
  report "$OUT"
fi
