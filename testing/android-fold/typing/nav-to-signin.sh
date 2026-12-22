#!/bin/bash
# nav-to-signin.sh <port> <admin key words>: from andvari dev's first screen to the sign-in screen of the test server at
# http://127.0.0.1:<port>: "Use your own server", the address, Connect, the card's admin key checked (count-only) against
# the expected words, Connect, Sign in. Prints no text of the sign-in screen itself.
set -u
RUN=${ANDVARI_FOLD_RUN:?set ANDVARI_FOLD_RUN to the run folder}
F=$RUN/fold.sh
port=${1:?port}; key=${2:?admin key words}
stop() { echo "STOP: $*"; exit 1; }
bash "$F" tap "Use your own server" || stop "no 'Use your own server'"
sleep 2
x=$(ls -t "$RUN"/evidence/tap-*.xml | head -n 1)
f=$(bash "$F" fields | head -n 1)
set -- $(printf '%s' "$f" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p')
[ $# -eq 4 ] || stop "no server address field"
bash "$F" tapxy $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 )); sleep 1
bash "$F" type "http://127.0.0.1:$port"; sleep 1
bash "$F" tap "Connect" || stop "no Connect"
sleep 4
bash "$F" dump "nav-card-$port" 0 >/dev/null
c=$(grep -c -F "$key" "$RUN/evidence/nav-card-$port.xml")
[ "$c" -ge 1 ] || stop "the card's admin key is not the expected one (count $c): not accepting it"
echo "card admin key = expected ($key)"
bash "$F" tap "Connect" || stop "no Connect on the card"
sleep 4
bash "$F" tap "Sign in" || stop "no Sign in on the server screen"
sleep 3
echo "on the sign-in screen of 127.0.0.1:$port (not printed)"
