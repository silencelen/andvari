#!/usr/bin/env bash
# Starts everything the iOS UI tests talk to, on loopback, with a throwaway work directory: the andvari server
# (unmodified, from this checkout), set up the way `andvari setup --test` sets up a test instance (its test operator
# enrolled by andvari-cli, two enrol links minted), the two accounts of env.sh made with those links, the test
# account's eight items, and the static test site over https and http. Runs on macOS's own bash 3.2 and on Linux.
# Usage: app-ios/uitest/start-backend.sh <work dir>   (a new or empty directory)
# Leaves <work dir>/server.log, setup.log, seed.log, verify.log, site.log, ca.pem and pids; stop with stop-backend.sh.
set -euo pipefail
WORK="${1:?usage: start-backend.sh <work dir>}"
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
# shellcheck source=env.sh
. "$HERE/env.sh"
mkdir -p "$WORK"
WORK="$(cd "$WORK" && pwd)"
if [ -e "$WORK/server" ] || [ -e "$WORK/private" ]; then
  echo "$WORK already holds a server: start-backend.sh sets one up only in a new work directory"
  exit 1
fi

SERVER_JAR="$REPO/server/build/libs/andvari-server.jar"
SEED_JAR="$REPO/tools/uitest-seed/build/libs/andvari-uitest-seed.jar"
CLI="$REPO/tools/andvari-cli/build/install/andvari-cli/bin/andvari-cli"
if [ ! -f "$SERVER_JAR" ] || [ ! -f "$SEED_JAR" ] || [ ! -x "$CLI" ]; then
  (cd "$REPO" && ./gradlew --no-daemon :server:shadowJar :tools:uitest-seed:shadowJar :tools:andvari-cli:installDist)
fi

# Everything this script writes is its user's alone. The account passwords go into files for the tools that sign in
# (printf is the shell's own, so no process list shows them), with setup's output (its enrol links) beside them;
# that folder is removed when this script ends, however it ends.
umask 077
PRIVATE="$WORK/private"
mkdir "$PRIVATE"
trap 'rm -rf "$PRIVATE"' EXIT
printf '%s\n' "$UITEST_PASSWORD" > "$PRIVATE/account"
printf '%s\n' "$UITEST_THROWAWAY_PASSWORD" > "$PRIVATE/throwaway"

# bounded <seconds> <what> <stdout file> <log file> <command...>: runs the command for at most that long; when it
# fails or runs out of time, prints its log, says which step it was, and stops the script.
bounded() {
  local seconds="$1" what="$2" out="$3" log="$4" pid waited=0
  shift 4
  if [ "$out" = "$log" ]; then "$@" > "$out" 2>&1 & else "$@" > "$out" 2> "$log" & fi
  pid=$!
  while kill -0 "$pid" 2> /dev/null; do
    if [ "$waited" -ge "$seconds" ]; then
      kill "$pid" 2> /dev/null || true
      cat "$log"
      echo "$what did not end within $seconds seconds"
      exit 1
    fi
    sleep 1
    waited=$((waited + 1))
  done
  if ! wait "$pid"; then
    cat "$log"
    echo "$what failed"
    exit 1
  fi
}

# The server's settings and database, made by setup: it starts the new instance in its own process, has andvari-cli
# enrol the test operator and sign card 0, and prints one JSON object (card 0's hash and the enrol links) to stdout.
# Its data directory is server/data, beside its settings file.
mkdir "$WORK/server"
bounded 300 "andvari setup --test" "$PRIVATE/setup.json" "$WORK/setup.log" \
  java -jar "$SERVER_JAR" setup --test --origin "$UITEST_SERVER_ORIGIN" --name uitest --mode links --enrol 2 \
    --env-file "$WORK/server/andvari.env" --cli "$CLI"
UITEST_CARD0="$(python3 -c 'import json, sys; print(json.load(open(sys.argv[1]))["card0Hash"])' "$PRIVATE/setup.json")" \
  || { cat "$WORK/setup.log"; echo "andvari setup --test printed no card 0"; exit 1; }
export UITEST_CARD0

# The server gets the names setup wrote, all of them names it knows, and refuses to start on any other. Not the test
# clock: the server keeps the wall clock, so sessions and rate limits run as on a real server.
while IFS= read -r line; do
  case "$line" in
    ANDVARI_TEST_CLOCK=*) ;;
    ANDVARI_*=*) export "$line" ;;
  esac
done < "$WORK/server/andvari.env"
export ANDVARI_HOST=127.0.0.1 ANDVARI_STRICT_ENV=1
# The sign-in tests sign in more often than a person would in a minute.
export ANDVARI_LOGIN_RATE_PER_MIN=120
nohup java -jar "$SERVER_JAR" > "$WORK/server.log" 2>&1 &
echo $! > "$WORK/server.pid"
for _ in $(seq 1 60); do
  curl -fsS "$UITEST_SERVER_ORIGIN/healthz" > /dev/null 2>&1 && break
  kill -0 "$(cat "$WORK/server.pid")" 2>/dev/null || { cat "$WORK/server.log"; echo "the server exited"; exit 1; }
  sleep 1
done
curl -fsS "$UITEST_SERVER_ORIGIN/healthz" > /dev/null || { cat "$WORK/server.log"; echo "the server never answered"; exit 1; }

# The two accounts and the eight items, through andvari-cli's own commands; then a new device of each account signs in,
# and the test account's must find every item. Each sign-in or enrolment is a key derivation. The tool's own
# temporary folders (device homes, recovery kits) are made in the private folder.
bounded 600 "the seed" "$WORK/seed.log" "$WORK/seed.log" \
  java -Djava.io.tmpdir="$PRIVATE" -jar "$SEED_JAR" seed "$UITEST_SERVER_ORIGIN" "$PRIVATE/setup.json" \
    "$UITEST_EMAIL" "$PRIVATE/account" "$UITEST_SITE_ORIGIN" "$UITEST_HTTP_ORIGIN" "$UITEST_THROWAWAY_EMAIL" "$PRIVATE/throwaway"
cat "$WORK/seed.log"
bounded 300 "the check of the test account's items" "$WORK/verify.log" "$WORK/verify.log" \
  java -Djava.io.tmpdir="$PRIVATE" -jar "$SEED_JAR" verify "$UITEST_SERVER_ORIGIN" "$UITEST_EMAIL" "$PRIVATE/account" \
    "UITest Site" "UITest Site second" "UITest Plain HTTP" "Example Mail" "No Address" "UITest Note" "UITest Card" \
    "UITest Website With A Name"
bounded 300 "the sign-in of the throwaway account" "$WORK/verify-throwaway.log" "$WORK/verify-throwaway.log" \
  java -Djava.io.tmpdir="$PRIVATE" -jar "$SEED_JAR" sign-in "$UITEST_SERVER_ORIGIN" "$UITEST_THROWAWAY_EMAIL" "$PRIVATE/throwaway"
cat "$WORK/verify.log" "$WORK/verify-throwaway.log"

# The site's certificate: a CA and a leaf made here, never stored. The simulator is told to trust ca.pem.
openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj "/CN=andvari uitest CA" \
  -addext "basicConstraints=critical,CA:TRUE" -addext "keyUsage=critical,keyCertSign,cRLSign" \
  -keyout "$WORK/ca.key" -out "$WORK/ca.pem" 2> /dev/null
openssl req -newkey rsa:2048 -nodes -subj "/CN=$UITEST_SITE_HOST" -keyout "$WORK/site.key" -out "$WORK/site.csr" 2> /dev/null
printf 'subjectAltName=DNS:%s,DNS:'"$UITEST_OTHER_HOST"',DNS:'"$UITEST_PROVIDER_HOST"'\nbasicConstraints=CA:FALSE\nkeyUsage=digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\n' "$UITEST_SITE_HOST" > "$WORK/site.ext"
openssl x509 -req -in "$WORK/site.csr" -CA "$WORK/ca.pem" -CAkey "$WORK/ca.key" -CAcreateserial -days 2 \
  -extfile "$WORK/site.ext" -out "$WORK/site.pem" 2> /dev/null

# The pages: the suite's own, and the extension's manual test pages under /test-pages/.
rm -rf "$WORK/site"
mkdir -p "$WORK/site/test-pages"
cp -R "$HERE/site/." "$WORK/site/"
cp "$REPO"/extension/test-pages/*.html "$WORK/site/test-pages/"
UITEST_SEED_JAR="$SEED_JAR" nohup python3 "$HERE/serve-site.py" "$WORK/site" "$UITEST_SITE_PORT" "$UITEST_HTTP_PORT" "$WORK/site.pem" "$WORK/site.key" > "$WORK/site.log" 2>&1 &
echo $! > "$WORK/site.pid"
for _ in $(seq 1 30); do
  curl -fsS -o /dev/null "http://127.0.0.1:$UITEST_HTTP_PORT/index.html" 2> /dev/null \
    && curl -fsSk -o /dev/null "https://127.0.0.1:$UITEST_SITE_PORT/index.html" 2> /dev/null && break
  kill -0 "$(cat "$WORK/site.pid")" 2> /dev/null || { cat "$WORK/site.log"; echo "the test site exited"; exit 1; }
  sleep 1
done
curl -fsSk -o /dev/null "https://127.0.0.1:$UITEST_SITE_PORT/index.html" || { cat "$WORK/site.log"; echo "the test site never answered"; exit 1; }
echo "backend up: $UITEST_SERVER_ORIGIN, $UITEST_SITE_ORIGIN, $UITEST_HTTP_ORIGIN"
