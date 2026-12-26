#!/usr/bin/env bash
# Self-test for scripts/ci/doc-leak-scan.sh (H109, docs/design/2026-09-13-full-surface-audit.md).
#
# The §5.5 prose gate was widened from three hand-picked literals to address CLASSES and the
# operator's machine names, and its scope grew to include the normative spec/. A widened pattern
# that nobody proves still fires is exactly the shape of the defect being fixed — the previous
# version was described in a release note as covering "the whole public tree" while it read six
# paths for three strings. So: every fixtures/doc-leak/fail-* root MUST trip the scanner (exit 1),
# every pass-* root MUST come back clean (exit 0), and the live tree MUST be clean.
#
# Three fail-* roots are the exception: each is committed without its address, because the
# pull-request check reads every added line of every Markdown file for private addresses, and a
# committed address would trip it. As committed, each MUST pass. This test copies each to a
# temporary root under the same name and adds the address to its root file there, and the copy
# MUST trip the scanner on line 5 of that file. So the address is what trips the copy.
#
# Usage: scripts/ci/doc-leak-scan.test.sh
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "$HERE/../.." && pwd)"
SCAN="$HERE/doc-leak-scan.sh"
FIXTURES="$HERE/fixtures/doc-leak"
# The three exceptions, by folder name under fixtures/doc-leak/.
BUILT_CASES=(fail-code-of-conduct-private-ip fail-root-guide-private-ip fail-security-review-private-ip)

fails=0 ran=0
expect() {  # expect <want-exit> <label> <root> [<text the output must hold>]
  local want="$1" label="$2" root="$3" text="${4:-}" out rc
  out=$(bash "$SCAN" "$root" 2>&1); rc=$?
  ran=$((ran + 1))
  if [ "$rc" = "$want" ] && [[ "$out" == *"$text"* ]]; then
    echo "  ok   $label (exit $rc)"
  else
    echo "  FAIL $label: wanted exit $want${text:+ and output holding $text}, got $rc" >&2
    printf '%s\n' "$out" | sed 's/^/       /' >&2
    fails=$((fails + 1))
  fi
}
is_built() {  # is_built <folder name>: true if BUILT_CASES lists it
  local c
  for c in "${BUILT_CASES[@]}"; do [ "$c" = "$1" ] && return 0; done
  return 1
}

echo "==> doc-leak scan self-test"
# The copies go in a temporary directory, removed on exit. The address is split in two because
# doc-leak-scan.sh also reads every .sh under scripts/ for addresses, this file included: written
# whole, it would trip "live tree is clean" below.
BUILT=$(mktemp -d) || { echo "  FAIL could not make a temporary directory" >&2; exit 1; }
trap 'rm -rf -- "$BUILT"' EXIT
addr="10.0.0"".1"
shopt -s nullglob
# The three exceptions are skipped here and checked in the next loop.
for d in "$FIXTURES"/fail-*/; do
  name="${d%/}"; name="${name##*/}"
  is_built "$name" && continue
  expect 1 "trips on ${d#"$FIXTURES"/}" "${d%/}"
done
# Each built case's root file, collected in the loop below for the pairing check after it.
built_files=()
for name in "${BUILT_CASES[@]}"; do
  expect 0 "passes $name/ as committed, without its address" "$FIXTURES/$name"
  # Its root file: the one regular file in its folder other than README.md, hidden files counted.
  # If there is not exactly one, that is a FAIL, and the case is not built.
  files=()
  shopt -s dotglob
  for f in "$FIXTURES/$name"/*; do
    if [ -f "$f" ] && [ ! -L "$f" ] && [ "${f##*/}" != README.md ]; then files+=("${f##*/}"); fi
  done
  shopt -u dotglob
  if [ "${#files[@]}" -ne 1 ]; then
    echo "  FAIL $name/: wanted exactly 1 regular file other than README.md, found ${#files[@]}; not built" >&2
    fails=$((fails + 1)); ran=$((ran + 1))
    continue
  fi
  file="${files[0]}"
  built_files+=("$file")
  cp -RH "$FIXTURES/$name" "$BUILT/$name"
  # A blank line, then the planted text, which lands on line 5 after the root file's three lines.
  printf '\nPlanted for the scanner self-test: a private address, %s, in this root file.\n' "$addr" >>"$BUILT/$name/$file"
  expect 1 "trips on $name/ copied with the address in its root file" "$BUILT/$name" "$file:5:"
done
# Pairing: sorted, the built cases' root files must equal the root files in pass-new-root-files/,
# read the same way as each case folder above, and must not both be empty. So each root file that
# folder holds has exactly one built case, and no built case's root file is outside that set.
found=()
shopt -s dotglob
for f in "$FIXTURES/pass-new-root-files"/*; do
  if [ -f "$f" ] && [ ! -L "$f" ] && [ "${f##*/}" != README.md ]; then found+=("${f##*/}"); fi
done
shopt -u dotglob
got=$(printf '%s\n' ${built_files[@]+"${built_files[@]}"} | LC_ALL=C sort)
want=$(printf '%s\n' ${found[@]+"${found[@]}"} | LC_ALL=C sort)
ran=$((ran + 1))
if [ "${#found[@]}" -gt 0 ] && [ "${#built_files[@]}" -eq "${#found[@]}" ] && [ "$got" = "$want" ]; then
  echo "  ok   pairing: the built cases' root files are the ${#found[@]} that pass-new-root-files/ holds, each once"
else
  echo "  FAIL pairing: the built cases' root files must be the ones pass-new-root-files/ holds, each once" >&2
  echo "       built cases (${#built_files[@]}): ${got//$'\n'/ }" >&2
  echo "       pass-new-root-files/ (${#found[@]}): ${want//$'\n'/ }" >&2
  fails=$((fails + 1))
fi
for d in "$FIXTURES"/pass-*/; do expect 0 "passes ${d#"$FIXTURES"/}" "${d%/}"; done
# A pin, not a red-first case (old and new scanner both pass it): a scoped root file that is ABSENT
# is nothing to scan, never an error. A tree may lack AGENTS.md, CODE_OF_CONDUCT.md and
# SECURITY-REVIEW.md for a while. pass-new-root-files-absent, scanned clean by the loop above, holds
# a clean README.md and none of the three; this check keeps it that way, so the pin stays real.
absent="$FIXTURES/pass-new-root-files-absent"
ran=$((ran + 1))
if [ -f "$absent/README.md" ] && [ ! -e "$absent/AGENTS.md" ] && [ ! -e "$absent/CODE_OF_CONDUCT.md" ] && [ ! -e "$absent/SECURITY-REVIEW.md" ]; then
  echo "  ok   absent new root files: pass-new-root-files-absent holds README.md and none of the three"
else
  echo "  FAIL absent new root files: pass-new-root-files-absent must hold README.md and none of AGENTS.md, CODE_OF_CONDUCT.md, SECURITY-REVIEW.md" >&2
  fails=$((fails + 1))
fi
# Scanning nothing must not pass: an empty scope exiting 0 is the collected-nothing trap that
# scripts/verify.sh calls out for `node --test`, and a gate is the last place to repeat it.
empty=$(mktemp -d); expect 1 "refuses a root with none of the scoped paths" "$empty"; rmdir "$empty"
expect 1 "refuses a missing root" "$FIXTURES/does-not-exist"
# The fixtures are only worth their bytes if the real tree is held to the same scanner.
expect 0 "live tree is clean" "$REPO_DIR"

# Floors, so a deleted fixture cannot silently shrink the claim this test makes.
n_fail=$(find "$FIXTURES" -maxdepth 1 -type d -name 'fail-*' | wc -l)
n_pass=$(find "$FIXTURES" -maxdepth 1 -type d -name 'pass-*' | wc -l)
if [ "$n_fail" -lt 8 ] || [ "$n_pass" -lt 4 ]; then
  echo "  FAIL fixture floor: $n_fail fail-* / $n_pass pass-* dirs, expected at least 8/4 — did a fixture get deleted?" >&2
  fails=$((fails + 1)); ran=$((ran + 1))
fi

if [ "$fails" -ne 0 ]; then
  echo "==> doc-leak scan self-test: $fails of $ran checks FAILED" >&2
  exit 1
fi
echo "==> doc-leak scan self-test: $ran checks pass"
