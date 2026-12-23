#!/usr/bin/env bash
# Find the trial machine, log in to it once with the trial's key, and record its host key, its
# name and its address. Run it on your own computer, the one that holds the trial's private key:
#   bash find-trial.sh <machine name> <address>
#   bash find-trial.sh <machine name> <MAC address> <network interface>
# <machine name> is the machine's short host name: this script and the later ones refuse a machine
# that calls itself anything else. <address> is an IPv4 address or a host name. When you know only
# the machine's MAC address and it is on the same local network as this
# computer, give the MAC and this computer's interface on that network instead: the machine is then
# found by its IPv6 link-local address, and its IPv4 address is asked of it. That way needs Linux's
# ip and ping.
# It changes nothing on the machine. Here it writes three files into the trial folder, $TRIAL_DIR
# (default ~/andvari-trial): known_hosts (the machine's host key), address and name. The later
# scripts read them there.
set -euo pipefail

TRIAL_DIR="${TRIAL_DIR:-$HOME/andvari-trial}"
case "$TRIAL_DIR" in *[[:space:]%\$\"\'\\]*) echo "FAIL: the trial folder's path holds a space, a quote, a backslash, a '%' or a '\$', which ssh may not take as part of the path: choose a TRIAL_DIR without them"; exit 1 ;; esac
KEY="$TRIAL_DIR/id_ed25519"
KNOWN="$TRIAL_DIR/known_hosts"
NAME="${1:-}"
WHERE="${2:-}"
IF="${3:-}"
USAGE="usage: bash find-trial.sh <machine name> <address>   or   bash find-trial.sh <machine name> <MAC address> <network interface>"
HOSTISH='^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$'

[[ "$NAME" =~ ^[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?$ ]] && [ -n "$WHERE" ] || { echo "$USAGE"; exit 1; }
[ -s "$KEY" ] || { echo "FAIL: $KEY is missing (README.md, step 1)"; exit 1; }

MAC=$(printf '%s' "$WHERE" | tr 'A-F' 'a-f')
BYMAC=0
if [[ "$MAC" =~ ^([0-9a-f]{2}:){5}[0-9a-f]{2}$ ]]; then
  BYMAC=1
  [ -n "$IF" ] && ip link show dev "$IF" >/dev/null 2>&1 || { echo "FAIL: with a MAC address, give this computer's network interface on the machine's network as the third argument"; exit 1; }
  # Every machine on the link answers a ping to the all-nodes address; its link-local address then
  # stands in the neighbour table beside its MAC.
  TARGET=""
  for _ in $(seq 1 20); do
    ping -6 -c1 -W1 "ff02::1%${IF}" >/dev/null 2>&1 || true
    LL=$(ip -6 neigh show dev "$IF" | awk -v m="$MAC" '$1 ~ /^fe80:/ { for (i = 2; i < NF; i++) if ($i == "lladdr" && tolower($(i + 1)) == m) { print $1; exit } }')
    [ -n "$LL" ] && { TARGET="${LL}%${IF}"; break; }
    sleep 2
  done
  [ -n "$TARGET" ] || { echo "FAIL: no neighbour with MAC $MAC on $IF; give the machine's address instead (its console shows it)"; exit 1; }
else
  [ -z "$IF" ] || { echo "$USAGE"; exit 1; }
  [[ "$WHERE" =~ $HOSTISH ]] || { echo "FAIL: '$WHERE' is not an IPv4 address, a host name or a MAC address"; exit 1; }
  TARGET="$WHERE"
fi
echo "trying: $TARGET"

# The host key is kept under one fixed name (HostKeyAlias), whatever address the machine is reached
# by: the later scripts then refuse any machine with another key. A machine on its first boot needs
# a moment before it takes the key, so the log-in is tried for two minutes.
mkdir -p "$TRIAL_DIR"
# A new key is first kept in a file of its own, and it is put in place only when the machine's name
# is right; that file is deleted whenever this script ends otherwise. Once the trial folder holds a
# key, it is copied in and is the only one accepted, so a machine with another key is refused. With
# no key kept yet, each try starts from an empty file, so a key that changes as the machine first
# boots is not held against it. None of your own ssh settings is read.
TRY="$KNOWN.try"
rm -f "$TRY"
trap 'rm -f "$TRY"' EXIT
SHK=accept-new
[ ! -e "$KNOWN" ] || { cp "$KNOWN" "$TRY"; SHK=yes; }
OUT=""
for _ in $(seq 1 20); do
  [ "$SHK" = yes ] || rm -f "$TRY"
  OUT=$(ssh -F /dev/null -a -x -n -T -i "$KEY" -o IdentitiesOnly=yes -o BatchMode=yes -o StrictHostKeyChecking=$SHK \
        -o UserKnownHostsFile="$TRY" -o GlobalKnownHostsFile=/dev/null -o HostKeyAlias=self-hosting-trial \
        -o ControlPath=none -o ClearAllForwardings=yes -o ConnectTimeout=8 \
        "root@${TARGET}" 'hostname -s; hostname -I' 2>/dev/null) && [ -n "$OUT" ] && break
  OUT=""
  sleep 6
done
[ -n "$OUT" ] || { rm -f "$TRY"; echo "FAIL: no log-in as root at $TARGET with the trial's key (a $KNOWN left from an earlier machine refuses a new one: remove it when you made a new machine; with a cloud image, root's log-in must also be allowed: README.md step 2)"; exit 1; }
SEEN=$(printf '%s\n' "$OUT" | sed -n 1p)
if [ "$SEEN" != "$NAME" ]; then
  # Keep no host key of a machine that is not the trial machine.
  rm -f "$TRY"
  echo "FAIL: the machine at $TARGET calls itself '$SEEN', not '$NAME'"
  exit 1
fi
if [ "$BYMAC" = 1 ]; then
  ADDR=$(printf '%s\n' "$OUT" | sed -n 2p | tr ' ' '\n' | grep -m1 -E '^[0-9]{1,3}(\.[0-9]{1,3}){3}$' || true)
  [ -n "$ADDR" ] || { echo "FAIL: the machine reports no IPv4 address"; exit 1; }
else
  ADDR="$WHERE"
fi
# Only now, with the name right and the address known, is the key put in place.
[ -s "$TRY" ] || { echo "FAIL: ssh kept no host key of $TARGET"; exit 1; }
mv "$TRY" "$KNOWN"
printf '%s\n' "$ADDR" > "$TRIAL_DIR/address"
printf '%s\n' "$NAME" > "$TRIAL_DIR/name"
echo "machine: $NAME at $ADDR   (written to $TRIAL_DIR/address and $TRIAL_DIR/name)"
printf 'log in:  ssh -F /dev/null -a -x -i %q -o IdentitiesOnly=yes -o StrictHostKeyChecking=yes -o UserKnownHostsFile=%q -o GlobalKnownHostsFile=/dev/null -o HostKeyAlias=self-hosting-trial -o ControlPath=none -o ClearAllForwardings=yes root@%s\n' "$KEY" "$KNOWN" "$ADDR"
echo "Next:  bash send-trial.sh <your andvari repository> <commit under test>"
