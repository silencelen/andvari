#!/usr/bin/env bash
# Type ONE command line on the trial machine and keep what it printed. Run it on your own computer,
# with the line on standard input, as the guide writes it, so that no shell on your computer changes it on the way:
#   bash on-trial.sh <label> < <file that holds the line>
#   bash on-trial.sh <label> <<'GUIDE'       (the line, then GUIDE on its own line; the quotes keep it as written)
#   TTY=1 bash on-trial.sh <label> < <file>   (for a line that wants a terminal)
# <label> is the line's number in your list of lines to try, with a letter when a line takes
# several steps (29, 39b), or a word starting with "pre" for a step of your own. A label is used
# once: a second try of the same line takes the next letter, so the first result stays on record.
# Each line starts in a new shell, in root's home folder or in the folder DIR names under it
# (DIR=andvari bash on-trial.sh ...): a cd in one line does not carry over to the next.
# The record is $TRIAL_DIR/log/<label>.txt: the line, its folder, when it started, everything it
# printed (both streams, in about the order they came), its exit status and when it ended.
# The last 40 lines are shown; the record holds all of it. The script ends with the line's status.
set -euo pipefail
# printf %q quotes the line safely for the machine's bash only in a plain locale, so this script runs in one.
export LC_ALL=C

TRIAL_DIR="${TRIAL_DIR:-$HOME/andvari-trial}"
case "$TRIAL_DIR" in *[[:space:]%\$\"\'\\]*) echo "FAIL: the trial folder's path holds a space, a quote, a backslash, a '%' or a '\$', which ssh may not take as part of the path: choose a TRIAL_DIR without them"; exit 1 ;; esac
KEY="$TRIAL_DIR/id_ed25519"
KNOWN="$TRIAL_DIR/known_hosts"
LABEL="${1:-}"
USAGE="usage: bash on-trial.sh <label like 29, 39b or pre-setup> < <file that holds the line> (or the line in a quoted here-document: see README.md)"
[[ "$LABEL" =~ ^([[:digit:]]{1,3}[[:lower:]]?|pre[[:digit:][:lower:]-]*)$ ]] && [ $# = 1 ] || { echo "$USAGE"; exit 1; }
# The line is read from standard input as given. Line breaks at its end are taken out, and so is any
# carriage return that a copy from another system may hold.
[ ! -t 0 ] || { echo "FAIL: the line comes on standard input, not from the keyboard: $USAGE"; exit 1; }
LINE=$(tr -d '\r')
[ -n "$LINE" ] || { echo "FAIL: no command line given"; exit 1; }
DIR="${DIR:-.}"
[[ "$DIR" != /* && "$DIR" != -* && "$DIR" != *..* && "$DIR" != \~* ]] || { echo "FAIL: DIR must be a folder relative to root's home folder, without '..' and not starting with '~' or '-'"; exit 1; }
[ -s "$TRIAL_DIR/address" ] && [ -s "$TRIAL_DIR/name" ] || { echo "FAIL: $TRIAL_DIR/address or $TRIAL_DIR/name is missing: run find-trial.sh first"; exit 1; }
[ -s "$KEY" ] && [ -s "$KNOWN" ] || { echo "FAIL: the trial's key or its known_hosts file is missing"; exit 1; }
ADDR=$(cat "$TRIAL_DIR/address")
NAME=$(cat "$TRIAL_DIR/name")
[[ "$ADDR" =~ ^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$ ]] || { echo "FAIL: $TRIAL_DIR/address does not hold an address"; exit 1; }
[ -n "$NAME" ] || { echo "FAIL: $TRIAL_DIR/name holds no name: run find-trial.sh again"; exit 1; }
mkdir -p "$TRIAL_DIR/log"
LOG=$TRIAL_DIR/log/$LABEL.txt
[ ! -e "$LOG" ] || { echo "FAIL: $LOG exists: a label is used once (take the next letter)"; exit 1; }

# None of your own ssh settings is read. The host key find-trial.sh recorded is the only one accepted,
# whatever answers at the address; no connection your own ssh keeps open is reused, so that key is
# checked at every log-in; and nothing of yours is forwarded to the machine: no access to your keys,
# no display and no ports.
OPTS=(-F /dev/null -i "$KEY" -o IdentitiesOnly=yes -o BatchMode=yes -o StrictHostKeyChecking=yes
      -o UserKnownHostsFile="$KNOWN" -o GlobalKnownHostsFile=/dev/null -o HostKeyAlias=self-hosting-trial
      -o ControlPath=none -o ClearAllForwardings=yes -o ConnectTimeout=8 -o ServerAliveInterval=30)
# Before the record is made, the address must be the trial machine's: the host key find-trial.sh
# recorded, and its name. A try refused here leaves no record, so its label stays free.
SEEN=$(ssh -a -x -n -T "${OPTS[@]}" "root@$ADDR" hostname -s) || { echo "FAIL: no log-in at $ADDR with the trial's key and host key"; exit 1; }
[ "$SEEN" = "$NAME" ] || { echo "FAIL: the machine at $ADDR calls itself '$SEEN', not '$NAME'"; exit 1; }
# With a terminal, ssh's own note that the connection closed is kept out of the record, and so is its
# note on why a connection broke; its errors still go in.
[ "${TTY:-0}" = 1 ] && OPTS+=(-tt -o LogLevel=ERROR)

{
  printf 'line:    %s\n' "$LINE"
  printf 'folder:  %s\n' "$DIR"
  printf 'started: %s\n' "$(date '+%F %T %Z')"
  printf -- '--- output\n'
} > "$LOG"
RC=0
# In the same log-in as the line, the machine checks its name once more before anything is typed. On
# another machine nothing is typed: the record's output says so, with status 90.
# Then the line is typed into a login shell of root, as an operator has one after `sudo -i`, in its folder.
# Where that folder is not there, nothing is typed: the record's output says so, with status 91. The folder is
# named with ./ in front, so cd looks for it in root's home folder only, never along a CDPATH.
CHECK="S=\$(hostname -s) && [ \"\$S\" = $(printf '%q' "$NAME") ] || { echo \"NOT THE TRIAL MACHINE: this one calls itself \$S; nothing was typed\"; exit 90; }"
INTO="cd -- ./$(printf '%q' "$DIR") || { echo \"NO SUCH FOLDER ON THE MACHINE: nothing was typed\"; exit 91; }"
ssh -a -x "${OPTS[@]}" "root@$ADDR" "$CHECK; $INTO; bash -lc $(printf '%q' "$LINE")" >> "$LOG" 2>&1 < /dev/null || RC=$?
# Output that does not end with a line break is ended with one, so the record's own lines stay apart.
TAIL=$(tail -c 1 "$LOG" | tr '\0' '@')
[ -z "$TAIL" ] || echo >> "$LOG"
{
  printf -- '--- end of output\n'
  [ -z "$TAIL" ] || printf 'note:    the output did not end with a line break; one was added\n'
  printf 'status:  %s\n' "$RC"
  [ "$RC" != 255 ] || printf 'note:    255 is also the status ssh gives when the log-in failed or broke\n'
  [ "$RC" != 255 ] || [ "${TTY:-0}" != 1 ] || printf 'note:    with TTY=1, ssh may not say why a connection broke\n'
  printf 'ended:   %s\n' "$(date '+%F %T %Z')"
} >> "$LOG"

N=$(wc -l < "$LOG")
[ "$N" -le 40 ] || echo "(${N} lines in $LOG; the last 40 follow)"
tail -n 40 "$LOG" | cut -c1-400
# Whether the record's output holds the words of one of this script's own refusals.
said() { awk -v t="$1" '/^--- end of output$/ { f = 0 } f && index($0, t) { hit = 1 } /^--- output$/ { f = 1 } END { exit !hit }' "$LOG"; }
if [ "$RC" = 90 ] && said 'NOT THE TRIAL MACHINE: '; then
  echo "FAIL: the machine at $ADDR is not the trial machine $NAME: nothing was typed"
  exit 1
fi
if [ "$RC" = 91 ] && said 'NO SUCH FOLDER ON THE MACHINE: '; then
  echo "FAIL: the machine has no folder $DIR in root's home folder: nothing was typed (take the label's next letter)"
  exit 1
fi
exit "$RC"
