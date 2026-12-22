#!/bin/bash
# run-tests.sh <chipfind.sh to test>: a test copy with only adb and RUN swapped for this rig, ANDVARI_FOLD_VALUES set to fake-values.sh; 7 cases
T=$(cd "$(dirname "$0")" && pwd); SRC=$1; C=$T/chipfind-under-test.sh
sed -e "s#^RUN=.*#RUN=$T/run#" -e "s#/usr/bin/adb#$T/fake-adb.sh#g" "$SRC" > "$C"
export ANDVARI_FOLD_VALUES=$T/fake-values.sh
echo "under test: $(sha256sum < "$SRC" | cut -c1-16); swapped lines: $(diff "$SRC" "$C" | grep -c '^>')"
pass=0 fail=0
t() { # t <fixture> <want exit> <want text in output>
  echo "$1" > "$T/current"; o=$(bash "$C" labels "Unlock andvari" 2>&1); rc=$?
  left=$(ls "$T/run/evidence" | grep -c .)
  if [ "$rc" = "$2" ] && printf '%s' "$o" | grep -q -F -- "$3" && [ "$left" = 0 ]; then pass=$((pass+1)); r=PASS; else fail=$((fail+1)); r=FAIL; fi
  echo "$r $1: exit $rc (want $2), left $left; $(printf '%s' "$o" | tr '\n' '|' | cut -c1-150)"
}
t ft-pw.xml 0 'Unlock andvari: bounds="[671,1390][927,1443]"'
t dev-pw.xml 2 'not the fill-target'
t ft-pw-value.xml 2 'test value'
t no-pw.xml 0 'password nodes 0'
t mark-outside.xml 2 'password marks'
t ft-and-other-pw.xml 2 'not the fill-target'
t ft-two-pw-multiline.xml 0 'password nodes 2'
echo "chipfind tests: $pass passed, $fail failed"
rm -f "$C"
