#!/usr/bin/env bash
# Pack one commit of your andvari repository, copy it and setup-in-vm.sh to the trial machine, run
# the setup there once, and keep what it printed. Run it on your own computer, after find-trial.sh:
#   bash send-trial.sh <path of your andvari repository> <commit under test>
# The commit is packed with `git archive`: tracked files only, no history, nothing from a working
# tree, line ends as the repository gives them whatever this computer's line-end settings and
# attributes file (a .git/info/attributes in your clone is still applied), and one added
# file that holds the commit's id. So the trial tests that commit's files exactly, also a commit that
# is not released, instead of the `git clone` the guide gives for a released version. Nothing is
# pushed anywhere, and this computer contacts no machine but the trial machine (the setup there
# fetches Debian's packages). The setup's output is kept in $TRIAL_DIR/log/setup-<time>.txt.
set -euo pipefail

TRIAL_DIR="${TRIAL_DIR:-$HOME/andvari-trial}"
case "$TRIAL_DIR" in *[[:space:]%\$\"\'\\]*) echo "FAIL: the trial folder's path holds a space, a quote, a backslash, a '%' or a '\$', which ssh may not take as part of the path: choose a TRIAL_DIR without them"; exit 1 ;; esac
KEY="$TRIAL_DIR/id_ed25519"
KNOWN="$TRIAL_DIR/known_hosts"
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
REPO="${1:-}"
C="${2:-}"

[ -n "$REPO" ] && [ -n "$C" ] || { echo "usage: bash send-trial.sh <path of your andvari repository> <commit under test>"; exit 1; }
[ -s "$TRIAL_DIR/address" ] && [ -s "$TRIAL_DIR/name" ] || { echo "FAIL: $TRIAL_DIR/address or $TRIAL_DIR/name is missing: run find-trial.sh first"; exit 1; }
[ -s "$KEY" ] && [ -s "$KNOWN" ] || { echo "FAIL: the trial's key or its known_hosts file is missing: run find-trial.sh first"; exit 1; }
ADDR=$(cat "$TRIAL_DIR/address")
NAME=$(cat "$TRIAL_DIR/name")
[[ "$ADDR" =~ ^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$ ]] || { echo "FAIL: $TRIAL_DIR/address does not hold an address"; exit 1; }
[ -n "$NAME" ] || { echo "FAIL: $TRIAL_DIR/name holds no name: run find-trial.sh again"; exit 1; }
FULL=$(git -C "$REPO" rev-parse --verify --quiet "${C}^{commit}") || { echo "FAIL: $C is not a commit of $REPO"; exit 1; }

OPTS=(-F /dev/null -i "$KEY" -o IdentitiesOnly=yes -o BatchMode=yes -o StrictHostKeyChecking=yes
      -o UserKnownHostsFile="$KNOWN" -o GlobalKnownHostsFile=/dev/null -o HostKeyAlias=self-hosting-trial
      -o ControlPath=none -o ClearAllForwardings=yes -o ConnectTimeout=8)
# The address must be the trial machine's: the host key find-trial.sh recorded, and its name.
SEEN=$(ssh -a -x -n -T "${OPTS[@]}" "root@$ADDR" hostname -s) || { echo "FAIL: no log-in at $ADDR with the trial's key and host key"; exit 1; }
[ "$SEEN" = "$NAME" ] || { echo "FAIL: the machine at $ADDR calls itself '$SEEN', not '$NAME'"; exit 1; }

mkdir -p "$TRIAL_DIR/stamp/andvari-src" "$TRIAL_DIR/log"
LOG=$TRIAL_DIR/log/setup-$(date +%F-%H%M%S).txt
[ ! -e "$LOG" ] || { echo "FAIL: $LOG exists: wait a second and run this again"; exit 1; }
TAR=$TRIAL_DIR/andvari-src-${FULL:0:8}.tar
git -C "$REPO" -c core.autocrlf=false -c core.eol=lf -c core.attributesFile=/dev/null archive --format=tar --prefix=andvari-src/ "$FULL" -o "$TAR"
# The commit's full id rides along in the archive, so the machine can print what it tests.
printf '%s\n' "$FULL" > "$TRIAL_DIR/stamp/andvari-src/.trial-commit"
tar -C "$TRIAL_DIR/stamp" -rf "$TAR" andvari-src/.trial-commit
echo "packed $FULL: $(du -h "$TAR" | cut -f1)"

# Both files land in root's home folder on the machine, where the remote command also starts.
scp -q "${OPTS[@]}" "$TAR" "root@$ADDR:andvari-src.tar"
scp -q "${OPTS[@]}" "$HERE/setup-in-vm.sh" "root@$ADDR:setup-in-vm.sh"
RC=0
ssh -a -x -n -T "${OPTS[@]}" "root@$ADDR" "bash setup-in-vm.sh andvari-src.tar $(printf '%q' "$NAME")" > "$LOG" 2>&1 || RC=$?
cat "$LOG"
echo
echo "setup ended with status $RC; its output is kept in $LOG"
[ "$RC" = 0 ] || exit "$RC"
echo "Next: the trial itself (README.md, 'Recording a line')."
