#!/usr/bin/env bash
# Run INSIDE the trial machine, as root, once (send-trial.sh does this):
#   bash setup-in-vm.sh <source archive> <the machine's name>
# It refuses to run on a machine with another name, so it cannot set up a computer it was not meant for.
# It installs by name only what the "What you need" part of andvari's docs/self-hosting.md names, the
# way an operator on Debian gets it: the distribution's Docker with Docker Compose. apt adds what those
# packages recommend, as it does for an operator. Nothing else is installed by name, not cron,
# sqlite3, a mail program, buildx, git or curl either, so a line that needs a program the host does
# not have shows it, and the records show what the host has. A line that needs one installs it when
# it is reached, as a step with a record of its own.
# Then it prints the versions the trial's records need and unpacks the source under test into
# andvari-src in root's home folder. It builds no image and starts no server: those are the guide's
# own lines.
set -euo pipefail

SRC_TAR="${1:-}"
NAME="${2:-}"
SRC_DIR="$HOME/andvari-src"
[ "$(id -u)" = 0 ] || { echo "FAIL: run as root"; exit 1; }
[ -n "$NAME" ] || { echo "usage: bash setup-in-vm.sh <source archive> <the machine's name>"; exit 1; }
[ "$(hostname -s)" = "$NAME" ] || { echo "FAIL: this is $(hostname -s), not the trial machine $NAME"; exit 1; }
[ -n "$SRC_TAR" ] && [ -s "$SRC_TAR" ] || { echo "FAIL: give the source archive as the first argument"; exit 1; }
[ ! -e "$SRC_DIR" ] || { echo "FAIL: $SRC_DIR exists already; this script runs once"; exit 1; }

echo "== The first boot's own work (cloud-init may upgrade the packages; apt is busy until it ends) =="
if command -v cloud-init >/dev/null 2>&1; then
  cloud-init status --wait || echo "note: cloud-init ended with a status of its own (above); going on"
fi

echo "== Packages (as 'apt install' gives them, recommended packages included) =="
export DEBIAN_FRONTEND=noninteractive
apt-get update
apt-get install -y docker.io docker-compose

echo "== What the host has now (goes into the trial's records) =="
# shellcheck disable=SC1091
. /etc/os-release
echo "os: $PRETTY_NAME"
echo "kernel: $(uname -r)"
docker --version
# Each of these two decides whether the guide's lines can work at all. A missing one is a finding
# for the guide's "What you need", not a reason to stop here.
docker compose version || echo "FINDING: 'docker compose version' does not work after 'apt install docker.io docker-compose'"
docker buildx version || echo "FINDING: 'docker buildx version' does not work after 'apt install docker.io docker-compose' (the Dockerfile uses FROM --platform=\$BUILDPLATFORM)"
echo "cron: $(dpkg-query -W -f='${Version}' cron 2>/dev/null || echo 'not installed')   service: $(systemctl is-active cron || true)"
# Whether the host has the programs and certificates the guide's lines may need; none is installed here by name.
echo "git: $(git --version 2>/dev/null || echo 'not installed')"
echo "curl: $(curl --version 2>/dev/null | sed -n 1p || echo 'not installed')"
echo "ca-certificates: $(dpkg-query -W -f='${Version}' ca-certificates 2>/dev/null || echo 'not installed')"
echo "a program that can send mail (cron mails through it): $(command -v sendmail || echo 'none, so cron cannot mail what a line printed')"
echo "sqlite3: $(command -v sqlite3 || echo 'not installed, on purpose')"
echo "python3: $(python3 --version 2>&1 || echo 'not installed')"
flock --version
echo "selinux: $(command -v getenforce >/dev/null 2>&1 && getenforce || echo 'not installed')"
echo "memory: $(awk '/MemTotal/ {printf "%d MB", $2/1024}' /proc/meminfo)   disk free on /: $(df -BG --output=avail / | tail -1 | tr -d ' ')"
echo "docker service: $(systemctl is-active docker || true)"

echo "== The source under test =="
mkdir "$SRC_DIR"
tar -xf "$SRC_TAR" -C "$SRC_DIR" --strip-components=1
for f in Dockerfile docs/self-hosting.md deploy/docker-compose.yml deploy/docker-entrypoint.sh; do
  [ -s "$SRC_DIR/$f" ] || { echo "FAIL: the archive does not hold $f"; exit 1; }
done
echo "unpacked to $SRC_DIR: $(find "$SRC_DIR" -type f | wc -l) files"
[ -s "$SRC_DIR/.trial-commit" ] && echo "commit under test: $(cat "$SRC_DIR/.trial-commit")"

echo
echo "== DONE. Next: the lines of your list, in its order, each typed once with on-trial.sh."
