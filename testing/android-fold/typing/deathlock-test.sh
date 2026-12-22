#!/bin/bash
# deathlock-test.sh: tests of fold.sh's run lock (deathlock), on a COPY with a stand-in adb, in a scratch
# folder that is removed at the end. Touches neither the real fold.sh, /usr/bin/adb nor any run folder.
# Usage: bash deathlock-test.sh   (prints PASS/FAIL per case and a total; exit 0 only when every case passes)
set -u
SRC=$(cd "$(dirname "$0")" && pwd)/fold.sh
T=$(mktemp -d "$(cd "$(dirname "$0")" && pwd)/.deathlock-test.XXXXXX") || exit 2
pass=0; fail=0
ok() { pass=$((pass + 1)); echo "PASS $1"; }
no() { fail=$((fail + 1)); echo "FAIL $1"; }
# the copy: only RUN= and ADB= differ (checked below)
sed -e 's#^RUN=\${ANDVARI_FOLD_RUN:?set ANDVARI_FOLD_RUN to the run folder}$#RUN=${STANDIN_RUN:?}#' \
    -e 's#^ADB=/usr/bin/adb$#ADB=${STANDIN_ADB:?}#' "$SRC" > "$T/fold.sh"
d=$(diff "$SRC" "$T/fold.sh" | grep -c '^>')
if [ "$d" = 2 ] && grep -q -x -F 'RUN=${STANDIN_RUN:?}' "$T/fold.sh" && grep -q -x -F 'ADB=${STANDIN_ADB:?}' "$T/fold.sh"; then
  ok "copy differs in RUN= and ADB= only"
else
  echo "FAIL copy differs in $d lines, or a stand-in line is missing: STOP, nothing run"; rm -rf -- "$T"; exit 1
fi
# stand-in adb: records whether fd 8 is open in it; pidof sleeps SLEEP seconds, then answers 1234; anything else: nothing
cat > "$T/adb" <<'EOF'
#!/bin/bash
[ -e /proc/$$/fd/8 ] && echo open >> "$STANDIN_FD8" || echo closed >> "$STANDIN_FD8"
case "$*" in *pidof*) sleep "${STANDIN_SLEEP:-0}"; echo 1234 ;; esac
exit 0
EOF
chmod 700 "$T/adb"
export STANDIN_ADB=$T/adb STANDIN_FD8=$T/fd8.log
newrun() { R=$T/run-$1; mkdir -p -m 700 "$R"; echo 'S=standin:5555' > "$R/run.env"; export STANDIN_RUN=$R; }
F() { bash "$T/fold.sh" "$@"; }
sums() { (cd "$R" && find . -maxdepth 1 -type f ! -name .death.lock -printf '%P\n' | sort | while read -r x; do printf '%s %s\n' "$x" "$(sha256sum < "$x" | cut -c1-16)"; done); }
LOCKMSG='refused: another deathmark or deathcheck is running in this run: one at a time'

# 1. deathcheck while the lock is held: refused at once, exit 1, nothing else read or written
newrun 1; printf 'old counts\n' > "$R/death.log"; chmod 600 "$R/death.log"; printf 'pid=none\n' > "$R/death.mark"
before=$(sums); : > "$STANDIN_FD8"
flock -x "$R/.death.lock" sleep 5 & h=$!; sleep 0.5
out=$(F deathcheck 2>&1); rc=$?
[ "$rc" = 1 ] && [ "$out" = "deathcheck: $LOCKMSG" ] && ok "1 deathcheck refused while held: $out" || no "1 rc=$rc out=$out"
[ "$(sums)" = "$before" ] && ok "1 nothing written (death.log, death.mark unchanged)" || no "1 files changed"
[ ! -s "$STANDIN_FD8" ] && ok "1 adb never called" || no "1 adb was called"
n=$(find "$R" -maxdepth 1 -name '.death.mark.*' | wc -l); [ "$n" = 0 ] && ok "1 no temp mark" || no "1 temp marks $n"
kill "$h" 2>/dev/null; wait "$h" 2>/dev/null

# 2. deathmark while the lock is held: refused at once, no death.log made
newrun 2; flock -x "$R/.death.lock" sleep 5 & h=$!; sleep 0.5
out=$(F deathmark 2>&1); rc=$?
[ "$rc" = 1 ] && [ "$out" = "deathmark: $LOCKMSG" ] && ok "2 deathmark refused while held" || no "2 rc=$rc out=$out"
[ ! -e "$R/death.log" ] && [ ! -e "$R/death.mark" ] && ok "2 no death.log or death.mark made" || no "2 files made"
kill "$h" 2>/dev/null; wait "$h" 2>/dev/null

# 3. lock free: deathcheck passes the lock and gets its old refusal (walk not started); the lock file is empty, mode 600
newrun 3; out=$(F deathcheck 2>&1); rc=$?
[ "$rc" = 1 ] && [ "$out" = "deathcheck: refused: the walk has not started: deathmark opens the first window" ] \
  && ok "3 free lock: the old not-started refusal" || no "3 rc=$rc out=$out"
[ -f "$R/.death.lock" ] && [ ! -s "$R/.death.lock" ] && [ "$(stat -c %a "$R/.death.lock")" = 600 ] \
  && ok "3 lock file empty, mode 600" || no "3 lock file: $(stat -c '%s %a' "$R/.death.lock" 2>&1)"
[ ! -e "$R/death.log" ] && ok "3 no death.log made" || no "3 death.log made"

# 4. a symlink (or a folder) at the lock's path: refused, nothing followed
newrun 4; ln -s "$T/elsewhere" "$R/.death.lock"; out=$(F deathcheck 2>&1); rc=$?
[ "$rc" = 1 ] && [[ $out == *"is not a regular file" ]] && [ ! -e "$T/elsewhere" ] && ok "4 symlink refused, not followed" || no "4 rc=$rc out=$out"
newrun 4b; mkdir "$R/.death.lock"; out=$(F deathmark 2>&1); rc=$?
[ "$rc" = 1 ] && [[ $out == *"is not a regular file" ]] && ok "4b folder refused" || no "4b rc=$rc out=$out"

# 5. two deathchecks at once, 6 rounds: the first holds the lock while its pid read hangs (3 s), the second is refused
#    at once; death.log gets exactly one check (n=1: its counts line and its verdict line); adb never sees fd 8 open
for i in 1 2 3 4 5 6; do
  newrun 5-$i; : > "$R/death.log"; chmod 600 "$R/death.log"; : > "$STANDIN_FD8"
  STANDIN_SLEEP=3 F deathcheck > "$T/a.out" 2>&1 & a=$!; sleep 0.7
  out=$(F deathcheck 2>&1); rc=$?
  wait "$a"; ra=$?
  c=$(grep -c ' deathcheck counts: ' "$R/death.log"); v=$(grep -c ' deathcheck: ' "$R/death.log")
  n1=$(grep -c -E '^[^ ]+ n=1 deathcheck' "$R/death.log")
  if [ "$rc" = 1 ] && [ "$out" = "deathcheck: $LOCKMSG" ] && [ "$c" = 1 ] && [ "$v" = 1 ] && [ "$n1" = 2 ] \
     && grep -q '^n=1 deathcheck: ' "$T/a.out" && ! grep -q open "$STANDIN_FD8" && [ -s "$STANDIN_FD8" ]; then
    ok "5.$i second refused; one check n=1 (first exit $ra); adb calls $(wc -l < "$STANDIN_FD8"), fd 8 closed in each"
  else
    no "5.$i rc=$rc out=$out counts=$c verdicts=$v n1=$n1 fd8=$(sort "$STANDIN_FD8" | uniq -c | tr '\n' ' ') a=$(head -c 300 "$T/a.out")"
  fi
  # then a third check, run alone, gets n=2
  F deathcheck > /dev/null 2>&1
  [ "$(grep -c -E '^[^ ]+ n=2 deathcheck' "$R/death.log")" = 2 ] && ok "5.$i next check alone: n=2" || no "5.$i next n: $(cut -d' ' -f2 "$R/death.log" | tr '\n' ' ')"
done

# 6. deathmark and deathcheck at once: deathmark holds the lock (its pid read hangs), deathcheck is refused at once
newrun 6; : > "$STANDIN_FD8"
STANDIN_SLEEP=3 F deathmark > "$T/m.out" 2>&1 & m=$!; sleep 0.7
out=$(F deathcheck 2>&1); rc=$?; wait "$m"
[ "$rc" = 1 ] && [ "$out" = "deathcheck: $LOCKMSG" ] && ok "6 deathcheck refused while deathmark runs ($(head -c 120 "$T/m.out"))" || no "6 rc=$rc out=$out"

# 7. a deathcheck killed (SIGKILL) while its adb hangs frees the lock at once: the next deathcheck is not refused by it,
#    and nothing still running holds fd 8 on the lock file
newrun 7; : > "$R/death.log"; chmod 600 "$R/death.log"; : > "$STANDIN_FD8"
STANDIN_SLEEP=6 bash "$T/fold.sh" deathcheck > /dev/null 2>&1 & k=$!; sleep 1
kill -9 "$k" 2>/dev/null; wait "$k" 2>/dev/null; sleep 0.3
holders=0
for p in /proc/[0-9]*; do
  for fdl in "$p"/fd/*; do [ "$(readlink "$fdl" 2>/dev/null)" = "$R/.death.lock" ] && holders=$((holders + 1)); done
done
[ "$holders" = 0 ] && ok "7 after the kill no process holds the lock file open" || no "7 $holders open copies of the lock file"
out=$(F deathcheck 2>&1); rc=$?
[[ $out != *"another deathmark or deathcheck"* ]] && grep -q '^n=1 deathcheck: ' <<< "$out" \
  && ok "7 the next deathcheck ran (n=1, exit $rc) while the killed one's adb still hung" || no "7 rc=$rc out=$(head -c 200 <<< "$out")"
sleep 6   # the orphaned stand-in adb ends on its own

# 8. a lock file that cannot be made: its own refusal words, not "another ... is running"
export S=standin:5555; STANDIN_RUN=$T/no-such-folder; out=$(F deathcheck 2>&1); rc=$?; unset S
[ "$rc" = 1 ] && [[ $out == *"cannot be made or opened" ]] && ok "8 unmakeable lock file: its own words" || no "8 rc=$rc out=$out"

echo "TOTAL: $pass passed, $fail failed"
rm -rf -- "$T"
[ "$fail" = 0 ]
