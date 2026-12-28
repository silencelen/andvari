#!/bin/bash
# fake-ssh-2c.sh: the 2c tests' stand-in for /usr/bin/ssh, reached only through WALK1_2C_TEST_SSH from
# tests/work/2c/bin. No test in this folder calls it: delete-apk-walk1.sh's test guard only checks that the tests
# name it. Connects nowhere. It appends its argv to work/2c/ssh.log and answers only
# `-F <work/2c/ssh.conf> test-host 'sudo -n bash -s'`: its stdin run by /bin/bash -s, its stdout and stderr passed
# through. Anything else: exit 98.
#   FAKE_SSH_2C down (exit 255, nothing run) | inject (then a canary line on stdout) | injecterr (a canary on stderr)
set -u
H=$(cd "$(/usr/bin/dirname "$0")" && pwd -P)
WK=$H/work/2c
printf '%s\n' "$*" >> "$WK/ssh.log"
{ [ $# -eq 4 ] && [ "$1" = -F ] && [ "$2" = "$WK/ssh.conf" ] && [ "$3" = test-host ] && [ "$4" = 'sudo -n bash -s' ]; } \
  || { echo "fake-ssh-2c: unexpected command (CANARY-SSH)" >&2; exit 98; }
if [ "${FAKE_SSH_2C:-ok}" = down ]; then echo "ssh: connect to host 192.0.2.66 port 22: No route to host (CANARY-SSH)" >&2; exit 255; fi
/bin/bash -s; rc=$?
case ${FAKE_SSH_2C:-ok} in
  inject) echo "body: CANARY-INJECTED placeholder-not-a-value line" ;;
  injecterr) echo "open-body: CANARY-INJECTED placeholder-not-a-value line" >&2 ;;
esac
exit $rc
