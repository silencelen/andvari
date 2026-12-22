#!/bin/bash -p
# install-walk1.sh [YYYY-MM-DD]: the two test apps onto the Fold, each a sha-pinned sideload: the dev APK named by
# ANDVARI_FOLD_APK (pinned by ANDVARI_FOLD_APK_SHA256), then the fill-target APK named by ANDVARI_FOLD_FILLTARGET_APK
# (pinned by ANDVARI_FOLD_FILLTARGET_SHA256).
# For each APK: a private copy in the run folder, its sha256 must equal the full pin (else REFUSED, nothing more
# installed); `adb install` of that copy (no flags); the copy removed by its literal path; then the count-only package
# read (uninstall-walk1.sh's, numbers only) must show the package exactly once. Your andvari (com.andvaripass.app) is
# never named in a write and must be listed exactly once before and after. Prints fixed words, sums and counts only;
# every line also goes into RESULT.md under "## Install". Run it DIRECTLY once the run folder is made, under a 400000 ms
# timeout. Exit: 0 both installed; 1 not confirmed; 2 usage or no run folder; 3 refused; 4 a read did not finish.
set -u
umask 077
case $- in *p*) ;; *) echo "error: run it directly (./install-walk1.sh)"; exit 2 ;; esac
ME=$(cd "$(/usr/bin/dirname "$0")" && pwd -P)/${0##*/} || exit 2
cd / || exit 2
SED=/usr/bin/sed TR=/usr/bin/tr TAIL=/usr/bin/tail SHA=/usr/bin/sha256sum TO=/usr/bin/timeout
HEAD1='# Fold walk: run record'
[ $# -le 1 ] || { echo "usage: install-walk1.sh [YYYY-MM-DD]"; exit 2; }
DAY=${1:-$(/usr/bin/date +%F)}
[[ $DAY =~ ^20[0-9]{2}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])$ ]] || { echo "usage: install-walk1.sh [YYYY-MM-DD]"; exit 2; }
BASE=${ANDVARI_FOLD_BASE:-} APK=${ANDVARI_FOLD_APK:-} APKSUM=${ANDVARI_FOLD_APK_SHA256:-}
FT=${ANDVARI_FOLD_FILLTARGET_APK:-} FTSUM=${ANDVARI_FOLD_FILLTARGET_SHA256:-}
{ [ -n "$BASE" ] && [ -n "$APK" ] && [ -n "$APKSUM" ] && [ -n "$FT" ] && [ -n "$FTSUM" ]; } || { echo "error: set ANDVARI_FOLD_BASE, ANDVARI_FOLD_APK, ANDVARI_FOLD_APK_SHA256, ANDVARI_FOLD_FILLTARGET_APK and ANDVARI_FOLD_FILLTARGET_SHA256"; exit 2; }
RUN=$BASE/run-$DAY REC=$BASE/run-$DAY/RESULT.md
{ [ -d "$RUN" ] && [ ! -L "$RUN" ] && [ ! -L "$REC" ] && [ "$("$SED" -n 1p "$REC" 2>/dev/null)" = "$HEAD1" ]; } \
  || { echo "error: no run folder with a run record for that day (a plain RESULT.md whose first line is # Fold walk: run record)"; exit 2; }
S=$("$SED" -n -E 's/^S=([A-Za-z0-9._:-]{1,64})$/\1/p' "$RUN/run.env" 2>/dev/null)
[ -n "$S" ] && [ "$(printf '%s\n' "$S" | /usr/bin/grep -c .)" = 1 ] || { echo "error: run.env"; exit 2; }
say() { local l; l="[install $(/usr/bin/date +%H:%M:%S)] $*"; printf '%s\n' "$l"; printf -- '- %s\n' "$l" >> "$REC"; return 0; }
printf '\n## Install (install-walk1.sh sha256 %s, %s)\n\n' "$("$SHA" < "$ME" | /usr/bin/cut -c1-64)" "$(/usr/bin/date '+%F %T %Z')" >> "$REC"
A() { "$TO" -k 5 "$1" /usr/bin/adb -s "$S" "${@:2}" </dev/null 2>/dev/null; }
PMC='if l=$(pm list packages --user 0 2>/dev/null); then for p in com.andvaripass.app.dev org.example.filltarget com.andvaripass.app; do printf "%s\n" "$l" | grep -c -x -F "package:$p"; done; else echo walk1-fail; fi; echo walk1-end'
C=()
counts() {   # C = (andvari dev, fill target, your andvari), numbers only
  local o l
  C=()
  o=$(A 60 shell "$PMC" | "$TR" -d '\r')
  [ "$(printf '%s\n' "$o" | "$TAIL" -n 1)" = walk1-end ] || return 1
  while IFS= read -r l; do [[ $l =~ ^[0-9]{1,3}$ ]] || return 1; C+=("$l"); done < <(printf '%s\n' "$o" | "$SED" '$d')
  [ "${#C[@]}" -eq 3 ]
}
counts || { say "STOP: the package read did not finish (nothing installed)"; exit 4; }
say "before: andvari dev ${C[0]}, fill target ${C[1]}, your andvari ${C[2]}"
[ "${C[0]}" = 0 ] && [ "${C[1]}" = 0 ] && [ "${C[2]}" = 1 ] || { say "REFUSED: not the expected starting packages (0, 0, 1): nothing installed"; exit 3; }
inst() {   # inst <source apk> <full pin> <copy name> <index in C> <name>
  local cp=$RUN/$3 got o
  [ ! -e "$cp" ] || { say "REFUSED: $3 already in the run folder"; exit 3; }
  /usr/bin/cp -- "$1" "$cp" 2>/dev/null || { say "REFUSED: $5: the copy failed"; exit 3; }
  got=$("$SHA" < "$cp" | /usr/bin/cut -c1-64)
  say "$5: copy sha256 $got"
  if [ "$got" != "$2" ]; then
    /usr/bin/rm -f -- "$cp"
    say "REFUSED: $5: the sum is not the pin (nothing installed from it)"; exit 3
  fi
  o=$(A 240 install "$cp" | "$TR" -d '\r' | "$TAIL" -n 1)
  /usr/bin/rm -f -- "$cp"
  [ ! -e "$cp" ] || say "NOTE: $3 could not be removed from the run folder"
  case $o in
    Success) say "$5: adb install Success" ;;
    Failure\ \[[A-Z_]*\]*) say "$5: adb install ${o%%]*}]" ;;
    *) say "$5: adb install not confirmed (output not shown)" ;;
  esac
  counts || { say "STOP: the package read after $5 did not finish"; exit 4; }
  say "after $5: andvari dev ${C[0]}, fill target ${C[1]}, your andvari ${C[2]}"
  [ "${C[$4]}" = 1 ] && [ "${C[2]}" = 1 ] || { say "NOT CONFIRMED: $5 not listed exactly once (or your andvari not once)"; exit 1; }
}
inst "$APK" "$APKSUM" dev.apk 0 "andvari dev"
inst "$FT" "$FTSUM" filltarget.apk 1 "the fill-target app"
say "both test apps installed; your andvari listed once"
exit 0
