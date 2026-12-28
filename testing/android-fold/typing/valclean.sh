#!/bin/bash
# valclean.sh: every dump file (evidence/*.xml) holding any of the walk's test
# values ("$ANDVARI_FOLD_VALUES" all, piped count-only) is deleted UNREAD; a hit in any other file of the run (logcat, logs, RESULT)
# is a FINDING, reported by file name only and not deleted. Prints only names and counts.
set -u
RUN=${ANDVARI_FOLD_RUN:?set ANDVARI_FOLD_RUN to the run folder}
{ [ -f "${ANDVARI_FOLD_VALUES:-}" ] && [ -x "${ANDVARI_FOLD_VALUES:-}" ]; } || { echo "STOP: ANDVARI_FOLD_VALUES is not an executable file"; exit 1; }
pats=$("$ANDVARI_FOLD_VALUES" all 2>/dev/null); rc=$?
[ "$rc" -eq 0 ] || { pats=""; echo "STOP: the values command failed (exit $rc): nothing deleted"; exit 1; }
n=$(printf '%s\n' "$pats" | grep -c .)
# A short or empty pattern would match nearly every file, and every dump would be deleted.
ns=$(printf '%s\n' "$pats" | grep -c -v -E '^.{6,}$')
{ [ "$n" -ge 4 ] && [ "$ns" -eq 0 ]; } || { pats=""; echo "STOP: $n patterns, $ns shorter than 6 characters (at least 4 are needed, none shorter): nothing deleted"; exit 1; }
hits=$(printf '%s\n' "$pats" | grep -r -l -F -f - "$RUN" 2>/dev/null)
pats=""
d=0; f=0
while IFS= read -r h; do
  [ -n "$h" ] || continue
  case "$h" in
    "$RUN"/evidence/*.xml) rm -f -- "$h"; d=$((d + 1)) ;;
    *) echo "FINDING: a secret in ${h#"$RUN"/}"; f=$((f + 1)) ;;
  esac
done <<< "$hits"
echo "patterns $n; dump files deleted unread: $d; other files with a hit (findings): $f"
