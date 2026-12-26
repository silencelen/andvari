#!/usr/bin/env bash
# Copy ONE file or folder to the trial machine and keep a record of it. Run it on your own computer:
#   bash put-trial.sh put-<word> <local path> <path on the machine, relative to root's home folder>
# For a file that a step of the trial needs and the guide gives an operator no line for. The
# record is $TRIAL_DIR/log/put-<word>.txt.
set -euo pipefail

TRIAL_DIR="${TRIAL_DIR:-$HOME/andvari-trial}"
case "$TRIAL_DIR" in *[[:space:]%\$\"\'\\]*) echo "FAIL: the trial folder's path holds a space, a quote, a backslash, a '%' or a '\$', which ssh may not take as part of the path: choose a TRIAL_DIR without them"; exit 1 ;; esac
KEY="$TRIAL_DIR/id_ed25519"
KNOWN="$TRIAL_DIR/known_hosts"
LABEL="${1:-}"
SRC="${2:-}"
DST="${3:-}"
[[ "$LABEL" =~ ^put-[0-9a-z-]+$ ]] || { echo "usage: bash put-trial.sh put-<word> <local path> <path on the machine, relative to root's home folder>"; exit 1; }
[ -n "$SRC" ] && [ -e "$SRC" ] || { echo "FAIL: the local path does not exist"; exit 1; }
# A relative local path gets ./ in front, so a name starting with '-' or holding ':' is read as neither an option
# nor a machine. scp follows symbolic links, so a path that is one, or a folder that holds one, is refused.
case "$SRC" in /*) ;; *) SRC="./$SRC" ;; esac
[ -z "$(find "$SRC" -type l | sed -n 1p)" ] || { echo "FAIL: $SRC is or holds a symbolic link: scp would copy what it points to"; exit 1; }
# Only under root's home folder on the machine: no absolute path, no way up.
[ -n "$DST" ] && [[ "$DST" != /* && "$DST" != -* && "$DST" != *..* && "$DST" != \~* ]] || { echo "FAIL: the path on the machine must be relative to root's home folder, without '..' and not starting with '~' or '-'"; exit 1; }
[ -s "$TRIAL_DIR/address" ] && [ -s "$TRIAL_DIR/name" ] || { echo "FAIL: $TRIAL_DIR/address or $TRIAL_DIR/name is missing: run find-trial.sh first"; exit 1; }
[ -s "$KEY" ] && [ -s "$KNOWN" ] || { echo "FAIL: the trial's key or its known_hosts file is missing"; exit 1; }
ADDR=$(cat "$TRIAL_DIR/address")
NAME=$(cat "$TRIAL_DIR/name")
[[ "$ADDR" =~ ^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$ ]] || { echo "FAIL: $TRIAL_DIR/address does not hold an address"; exit 1; }
[ -n "$NAME" ] || { echo "FAIL: $TRIAL_DIR/name holds no name: run find-trial.sh again"; exit 1; }
mkdir -p "$TRIAL_DIR/log"
LOG=$TRIAL_DIR/log/$LABEL.txt
[ ! -e "$LOG" ] || { echo "FAIL: $LOG exists: a label is used once"; exit 1; }

OPTS=(-F /dev/null -i "$KEY" -o IdentitiesOnly=yes -o BatchMode=yes -o StrictHostKeyChecking=yes
      -o UserKnownHostsFile="$KNOWN" -o GlobalKnownHostsFile=/dev/null -o HostKeyAlias=self-hosting-trial
      -o ControlPath=none -o ClearAllForwardings=yes -o ConnectTimeout=8)
# The address must be the trial machine's: the host key find-trial.sh recorded, and its name.
SEEN=$(ssh -a -x -n -T "${OPTS[@]}" "root@$ADDR" hostname -s) || { echo "FAIL: no log-in at $ADDR with the trial's key and host key"; exit 1; }
[ "$SEEN" = "$NAME" ] || { echo "FAIL: the machine at $ADDR calls itself '$SEEN', not '$NAME'"; exit 1; }
{
  printf 'copied:  %s  ->  %s\n' "$SRC" "$DST"
  printf 'files:   %s\n' "$(find "$SRC" -type f | wc -l)"
  printf 'size:    %s\n' "$(du -sh "$SRC" | cut -f1)"
  printf 'started: %s\n' "$(date '+%F %T %Z')"
} > "$LOG"
RC=0
scp -q -r "${OPTS[@]}" "$SRC" "root@$ADDR:$DST" >> "$LOG" 2>&1 || RC=$?
{
  printf 'status:  %s\n' "$RC"
  printf 'ended:   %s\n' "$(date '+%F %T %Z')"
} >> "$LOG"
cat "$LOG"
exit "$RC"
