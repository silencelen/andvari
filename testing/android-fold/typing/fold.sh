#!/bin/bash
# fold.sh: helpers for the Fold walk. Every adb call names the Fold's serial (S=<ip:port> in run.env).
# Reads: screen text (uiautomator; the phone's copy is deleted after the pull), screencaps of browser and phone settings
# screens, settings values, package flags, logcat for andvari dev's own uid, the events/system/crash lines that name
# andvari dev exactly (the phone filters per message, this host per line; a line naming the release app is never kept), and
# andvari dev's pid (pidof). Sends input: tap, tapxy, type and key send taps, plain text and key events to the phone.
# This script installs and removes nothing.
set -u
RUN=${ANDVARI_FOLD_RUN:?set ANDVARI_FOLD_RUN to the run folder}
EV=$RUN/evidence
DEV=com.andvaripass.app.dev
LIST='FATAL EXCEPTION|ClassNotFoundException|NoClassDefFoundError|NoSuchMethodError|NoSuchFieldError|UnsatisfiedLinkError|AbstractMethodError|SerializationException|Fatal signal|ANR in|am_anr|am_crash|am_proc_died|am_kill|has died'
# andvari dev or one of its own processes (com.andvaripass.app.dev:remote): the name, then a character that cannot continue a
# package name, or the end. Never the release app com.andvaripass.app, never com.andvaripass.app.devX. logcat -e (ECMAScript, on the
# phone) and grep -E (POSIX ERE, here) read it the same way.
RX='com\.andvaripass\.app\.dev([^A-Za-z0-9_.]|$)'
# The release app: com.andvaripass.app itself, then a character that cannot continue a package name, or the end (so not
# com.andvaripass.app.dev, and not a class name such as com.andvaripass.app.MainActivity). Used ONLY with grep -v, to drop
# lines: logstart and syslogstart never store, and deathcheck and crashscan never count, a line that names the release app.
OWN='com\.andvaripass\.app([^A-Za-z0-9_.]|$)'
[ -f "$RUN/run.env" ] && . "$RUN/run.env"
need_s() { [ -n "${S:-}" ] || { echo "no serial: put S=<ip:port> in $RUN/run.env"; exit 1; }; }
# The adb whose server holds the Fold's pairing (Debian's /usr/bin/adb; never kill-server).
ADB=/usr/bin/adb
# fd 8 (deathlock's lock) is closed for adb: an adb server it might start would otherwise hold the lock for good
A() { "$ADB" -s "$S" "$@" 8>&-; }
# pidok <value>: the one shape andvari dev's pid value has wherever it is printed or written to the mark: pid(s) joined by
# +, or none (anything else is printed and written as "unknown")
pidok() { local LC_ALL=C re='^((0|[1-9][0-9]{0,8})(\+(0|[1-9][0-9]{0,8}))*|none)$'; [[ ${1:-} =~ $re ]]; }
# andvari dev's pid(s), joined by +; "none" when pidof (exact process name, so never the release app) finds none; "unknown"
# when adb gives no answer at all, or an answer of any other shape (pidok)
devpid() { local p; p=$(A shell "pidof $DEV || echo none" 2>/dev/null | tr -d '\r' | tr ' ' '+'); pidok "$p" || p=unknown; echo "$p"; }
# tagok <kind> <tag>: a capture tag is [A-Za-z0-9_-]+ and single-use: refused while that capture runs (its pid file is ours:
# pidrd, capours) or once its file holds a line (so after an adb drop: close the dead capture with logstop/syslogstop and
# start a NEW tag; the window in which the old one died FAILs, the new tag is late in its first window (FAIL; ALL its lines
# count there, since its first lines are the phone's buffered history, which holds the events of the gap), and from the
# window after that windows can be clean)
tagok() {
  local LC_ALL=C re='^[A-Za-z0-9_-]+$'
  [[ ${2:-} =~ $re ]] || { echo "refused: a tag is [A-Za-z0-9_-]+"; return 1; }
  if pidrd "$1" "$2" && capours "$PP" "$PS"; then echo "refused: $1 capture $2 still runs"; return 1; fi
  if [ -s "$EV/$1-$2.txt" ]; then echo "refused: evidence/$1-$2.txt holds lines (a tag is single-use)"; return 1; fi
}
# pidrd <kind> <tag>: PP and PS, the pid and the start time in that capture's pid file, which logstart/syslogstart write as
# the one line "<pid> <starttime>"; 1 (PP and PS empty) when the file is missing, not a regular file or of any other shape:
# such a pid file is NOT ours (its pid is never killed and the capture is not live; capstop still closes it)
pidrd() {
  local LC_ALL=C l x re='^([1-9][0-9]{0,8}) (0|[1-9][0-9]{0,19})$'
  PP=; PS=
  [ -f "$RUN/$1-$2.pid" ] || return 1
  { IFS= read -r l && ! IFS= read -r x && [ -z "$x" ]; } 2>/dev/null < "$RUN/$1-$2.pid" && [[ $l =~ $re ]] || return 1
  PP=${BASH_REMATCH[1]}; PS=${BASH_REMATCH[2]}
}
# stt <pid>: ST, that process's start time, field 22 of /proc/<pid>/stat (clock ticks since boot), counted after the LAST
# ')' of the line (field 2, the command name, may hold spaces and parentheses); 1 (ST empty) when it cannot be read
stt() {
  local LC_ALL=C s f rp='^[1-9][0-9]{0,8}$' re='^(0|[1-9][0-9]{0,19})$'
  ST=
  [[ ${1:-} =~ $rp ]] && { IFS= read -r s; } 2>/dev/null < "/proc/$1/stat" && [[ $s == *')'* ]] || return 1
  read -r -a f <<< "${s##*\)}"
  [[ ${f[19]:-} =~ $re ]] || return 1
  ST=${f[19]}
}
# pidwr <kind> <tag> <pid>: writes that capture's pid file, "<pid> <starttime>", the start time read right after the start
# (stt); when it cannot be read (the capture already ended) "<pid> -", a shape that is never ours (not live, never killed;
# logstop/syslogstop closes it), and 1
pidwr() {
  if stt "$3"; then echo "$3 $ST" > "$RUN/$1-$2.pid"; return; fi
  echo "$3 -" > "$RUN/$1-$2.pid"
  echo "$1 capture $2 ended at once (no start time): not live; close it with logstop/syslogstop"; return 1
}
# capours <pid> <starttime> (pidrd's PP and PS): that pid is still the capture we started: alive, its start time now (stt)
# EQUAL to the one its pid file holds, and its command line names logcat (the adb logcat process). A pid that fails this may
# have been reused by another process: never kill it.
capours() {
  local LC_ALL=C re='^(0|[1-9][0-9]{0,19})$'
  [[ ${2:-} =~ $re ]] && stt "${1:-}" && [ "$ST" = "${2:-}" ] && [ -r "/proc/$1/cmdline" ] || return 1
  case " $(tr '\0' ' ' 2>/dev/null < "/proc/$1/cmdline") " in *" logcat "*) return 0 ;; esac
  return 1
}
# caplive <kind> <tag> <pid>: that capture runs: its pid file is ours (pidrd) and still holds <pid> (the mark's pid alone),
# capours, and its greps run: a logcat capture's grep (its child), a syslog capture's two greps (its child and grandchild)
caplive() {
  local c g n=0
  pidrd "$1" "$2" && [ "$PP" = "${3:-}" ] && capours "$PP" "$PS" || return 1
  for c in $(ps -o pid= --ppid "$PP"); do
    [ "$(ps -o comm= -p "$c")" = grep ] && n=$((n + 1))
    [ "$1" = logcat ] && continue
    for g in $(ps -o pid= --ppid "$c"); do [ "$(ps -o comm= -p "$g")" = grep ] && n=$((n + 1)); done
  done
  if [ "$1" = logcat ]; then [ "$n" -ge 1 ]; else [ "$n" -ge 2 ]; fi
}
# started: the walk has started: death.mark or death.log exists (as anything, a symlink too); deathmark makes death.log
started() { [ -e "$RUN/death.mark" ] || [ -L "$RUN/death.mark" ] || [ -e "$RUN/death.log" ] || [ -L "$RUN/death.log" ]; }
# capstop <kind> <tag>: CLOSES that capture: kills its pid only while its pid file is ours (pidrd) and capours holds, then
# removes its pid file in every case (one of any other shape too). Once the walk has started (started) it refuses a tag
# that is not in the current death.mark (readmark): a capture that no deathcheck has seen could be opened and closed
# between two checks, and no window would count its lines. So a capture closes only inside a window that holds it: the
# check that ends that window counts its lines up to the close and FAILs (capture-closed), and the next mark leaves it
# out (a capture file with no pid file is closed).
capstop() {
  local LC_ALL=C w re='^[A-Za-z0-9_-]+$'
  [[ $2 =~ $re ]] || { echo "refused: a tag is [A-Za-z0-9_-]+"; return 1; }
  [ -f "$RUN/$1-$2.pid" ] || { echo "$1 $2: no pid file (not open)"; return 1; }
  if started; then
    local -A MK=(); local WPID=
    readmark && [ -n "${MK[$1:$2]+x}" ] || { echo "refused: no deathcheck has seen $1 $2 yet: run deathcheck first"; return 1; }
  fi
  if pidrd "$1" "$2" && capours "$PP" "$PS" && kill "$PP" 2>/dev/null; then w="stopped $1 pid $PP"; else w="$1 $2 was not running: closed"; fi
  rm -f "$RUN/$1-$2.pid" || { echo "$w; its pid file was not removed: still open"; return 1; }
  echo "$w"
}
# The death window state, $RUN/death.mark (mode 600), one field per line and nothing else: pid=<pid[+pid]|none|unknown>
# once, then cap=<logcat|syslog>:<tag>:<capture pid alone, 0 when its pid file is not ours (pidrd)>:<line count> once per
# OPEN capture file (one with a pid file; a capture file without one is closed and left out). Every number is 0 or has no
# leading zero.
snapmark() { # the mark as things stand now; a capture file whose tag has another shape gives "cap=bad", which never parses
  local LC_ALL=C f b p re='^(logcat|syslog)-[A-Za-z0-9_-]+$'
  echo "pid=$(devpid)"
  for f in "$EV"/logcat-*.txt "$EV"/syslog-*.txt; do
    [ -f "$f" ] || continue
    b=${f##*/}; b=${b%.txt}
    [[ $b =~ $re ]] || { echo "cap=bad"; continue; }
    [ -f "$RUN/$b.pid" ] || continue                                  # closed (logstop/syslogstop): left out
    pidrd "${b%%-*}" "${b#*-}" && p=$PP || p=0                         # a pid file that is not ours: 0 (never live)
    echo "cap=${b%%-*}:${b#*-}:$p:$(wc -l < "$f")"
  done
}
readmark() { # fills WPID and MK[kind:tag]="pid count" from $RUN/death.mark; 1 when it is missing or any line is off the shapes
  local LC_ALL=C l np=0 rp='^pid=((0|[1-9][0-9]{0,8})(\+(0|[1-9][0-9]{0,8}))*|none|unknown)$'
  local rc='^cap=(logcat|syslog):([A-Za-z0-9_-]+):(0|[1-9][0-9]{0,8}):(0|[1-9][0-9]{0,8})$'
  [ -f "$RUN/death.mark" ] || return 1
  while IFS= read -r l || [ -n "$l" ]; do
    if [[ $l =~ $rp ]]; then np=$((np + 1)); WPID=${l#pid=}
    elif [[ $l =~ $rc ]]; then
      [ -z "${MK[${BASH_REMATCH[1]}:${BASH_REMATCH[2]}]+x}" ] || return 1
      MK[${BASH_REMATCH[1]}:${BASH_REMATCH[2]}]="${BASH_REMATCH[3]} ${BASH_REMATCH[4]}"
    else return 1; fi
  done < "$RUN/death.mark"
  [ "$np" = 1 ]
}
marktemp() { # marktemp <text>: the next mark in $RUN/.death.mark.<pid>, mode 600 (writemark and deathcheck move it in)
  local t="$RUN/.death.mark.$$"
  ( umask 077; printf '%s\n' "$1" > "$t" ) && chmod 600 "$t"
}
writemark() { # writemark <text>: $RUN/death.mark, mode 600, through a temp file and one mv (never half written)
  marktemp "$1" && mv -f "$RUN/.death.mark.$$" "$RUN/death.mark"
}
# logcount: the number of counts lines in $RUN/death.log, 0 when it does not exist; 1 (nothing printed) when it is a
# symlink, not a regular file or cannot be read (deathcheck then appends nothing to it: log-not-written)
logcount() {
  local LC_ALL=C c= f=$RUN/death.log re='^(0|[1-9][0-9]*)$'
  if [ ! -e "$f" ] && [ ! -L "$f" ]; then echo 0; return; fi
  [ ! -L "$f" ] && [ -f "$f" ] && c=$(grep -a -c -F -e ' deathcheck counts: ' "$f" 2>/dev/null)
  [[ $c =~ $re ]] && echo "$c"
}
# logadd <lines>: appends <lines> to $RUN/death.log in one append, all of it or nothing: never through a symlink or into
# anything but a regular file; an existing death.log is set to mode 600 BEFORE the append (a new one is made 600); an
# append that fails is cut back to the old size. 1 when nothing was added.
logadd() {
  local f=$RUN/death.log z=0
  [ ! -L "$f" ] || return 1
  if [ -e "$f" ]; then { [ -f "$f" ] && chmod 600 "$f" && z=$(stat -c %s "$f"); } 2>/dev/null || return 1; fi
  ( umask 077; printf '%s\n' "$1" >> "$f" ) 2>/dev/null && return
  [ ! -L "$f" ] && [ -f "$f" ] && truncate -s "$z" "$f" 2>/dev/null
  return 1
}
# deathlock <command>: one deathmark or deathcheck at a time in a run (two at once could share a check number, and one's
# cut-back could remove the other's lines). An exclusive lock on $RUN/.death.lock (an empty file; never through a
# symlink), held on fd 8 until this process ends; a second one is refused at once (exit 1) before it reads or writes
# anything else.
deathlock() {
  local f=$RUN/.death.lock
  [ ! -L "$f" ] && { [ ! -e "$f" ] || [ -f "$f" ]; } \
    || { echo "$1: refused: $f is not a regular file"; exit 1; }
  { ( umask 077; : >> "$f" ) && exec 8>> "$f"; } 2>/dev/null \
    || { echo "$1: refused: the lock file $f cannot be made or opened"; exit 1; }
  flock -n 8 || { echo "$1: refused: another deathmark or deathcheck is running in this run: one at a time"; exit 1; }
}
# Only this shell holds fd 8: the mark read (snapmark, the one road to adb here) runs in a subshell that closes fd 8 first,
# so nothing it starts keeps the lock if the command is killed while adb hangs.
cmd=${1:-}
[ $# -gt 0 ] && shift
case "$cmd" in
  dump)      # dump <name> [lines]: the screen's text and descriptions; the xml stays in evidence/
    need_s; n=$1
    A shell uiautomator dump "/data/local/tmp/$n.xml" >/dev/null 2>&1
    A pull "/data/local/tmp/$n.xml" "$EV/$n.xml" >/dev/null 2>&1
    A shell rm -f "/data/local/tmp/$n.xml"
    [ -s "$EV/$n.xml" ] || { echo "no dump"; exit 1; }
    grep -o -E '(text|content-desc)="[^"]+"' "$EV/$n.xml" | sed -E 's/^(text|content-desc)="//; s/"$//' | head -n "${2:-60}" ;;
  shot)      # shot <name>: a screencap; browser and phone-settings screens only (andvari's own are FLAG_SECURE, black)
    need_s; A exec-out screencap -p > "$EV/$1.png"; ls -la "$EV/$1.png" | cut -c1-120 ;;
  settings)  # the autofill service and the credential (passkey) providers
    need_s
    for k in autofill_service credential_service credential_service_primary; do
      printf '%s=%s\n' "$k" "$(A shell settings get secure "$k" | tr -d '\r')"
    done ;;
  pkgs)      # andvari packages with their uids; andvari dev's version and flags
    need_s
    A shell pm list packages -U --user 0 | tr -d '\r' | grep -i andvari
    A shell dumpsys package "$DEV" | tr -d '\r' | grep -E 'versionCode=|versionName=|pkgFlags=|userId=' | head -n 8 ;;
  logstart)  # logstart <tag> [filterspec...]: logcat of andvari dev's uid (main, system, crash) to evidence/logcat-<tag>.txt,
             # in the background; a filterspec such as AndvariAskKey:S keeps that tag OUT of the file (by design:
             # the ask key's lines are captured only by their own screened read, never by the general capture). On this host a
             # grep (adb's child; caplive checks it) drops every line that names the release app (OWN) before it is stored.
    need_s; tagok logcat "$1" || exit 1
    uid=$(A shell pm list packages -U --user 0 "$DEV" | tr -d '\r' | sed -n 's/.*uid:\([0-9]*\).*/\1/p' | head -n 1)
    [ -n "$uid" ] || { echo "andvari dev is not installed"; exit 1; }
    f=$EV/logcat-$1.txt; : > "$f"
    nohup "$ADB" -s "$S" logcat -b main,system,crash --uid="$uid" "${@:2}" < /dev/null \
      > >(LC_ALL=C nohup grep -a --line-buffered -v -E "$OWN" >> "$f" 2>&1) 2>&1 &
    p=$!; pidwr logcat "$1" "$p" || exit 1                             # "<pid> <starttime>", read right after the start
    echo "logcat pid $p, uid $uid -> $EV/logcat-$1.txt" ;;
  logstop)   # logstop <tag>: CLOSES that one logcat capture (capstop): kills it only while it is still ours; drops its pid file
    capstop logcat "${1:-}" || exit 1 ;;
  syslogstart) # syslogstart <tag>: the events, system and crash lines that name andvari dev (RX) to evidence/syslog-<tag>.txt,
               # in the background: ANRs, kills and deaths that system_server logs under its own uid, which logstart's --uid
               # drops. logcat -e runs RX ON THE PHONE over each message; on this host one grep keeps only the LINES that name
               # andvari dev (a kept message can run over several lines: an ANR report's cpu list names other processes) and a
               # second drops every line that names the release app (OWN). adb's and the greps' own errors go to the file too.
               # A tag is [A-Za-z0-9_-]+ and single-use.
    need_s; tagok syslog "$1" || exit 1
    f=$EV/syslog-$1.txt; : > "$f"
    nohup "$ADB" -s "$S" logcat -b events,system,crash -e "$RX" 2>> "$f" < /dev/null \
      > >(LC_ALL=C nohup grep -a --line-buffered -E "$RX" 2>> "$f" > >(LC_ALL=C nohup grep -a --line-buffered -v -E "$OWN" >> "$f" 2>&1)) &
    p=$!; pidwr syslog "$1" "$p" || exit 1                             # "<pid> <starttime>", read right after the start
    echo "syslog pid $p -> $f" ;;
  syslogstop)  # syslogstop <tag>: CLOSES that one syslog capture (capstop; its greps end with it)
    capstop syslog "${1:-}" || exit 1 ;;
  crashscan) # the crash list (LIST) over every logcat file of this run and every syslog file's lines that name andvari
             # dev, never a line that names the release app: per file, how many lines hold each kind. Counts and fixed words only.
    IFS='|' read -r -a kinds <<< "$LIST"; tot=0
    for f in "$EV"/logcat-*.txt "$EV"/syslog-*.txt; do
      [ -f "$f" ] || continue
      case "${f##*/}" in syslog-*) body=$(LC_ALL=C grep -a -E "$RX" "$f" | LC_ALL=C grep -a -v -E "$OWN") ;; *) body=$(LC_ALL=C grep -a -v -E "$OWN" "$f") ;; esac
      out=; for k in "${kinds[@]}"; do c=$(printf '%s\n' "$body" | grep -a -c -F -e "$k"); [ "$c" -gt 0 ] && out="$out, $k $c"; done
      tot=$((tot + $(printf '%s\n' "$body" | grep -a -c -E "$LIST")))
      [ -n "$out" ] || out=", none"; echo "crashscan ${f##*/}: ${out#, }"
    done
    echo "crashscan hits: $tot" ;;
  deathmark) # deathmark: opens the FIRST death window: writes $RUN/death.mark (andvari dev's pid; each open capture's tag, pid
             # and line count). Refused once the walk has started: while death.mark exists (each deathcheck ends one window and
             # opens the next) and once death.log exists (death.mark lost: deathcheck opens a fresh window, while a mark taken
             # here would start at each capture's current line count and the lines since the last window would count in no
             # window). Refused too unless every open capture runs and at least one is a syslog capture and one a logcat
             # capture (a closed capture, whose pid file logstop or syslogstop removed, is left out). It makes death.log
             # (empty, mode 600) BEFORE the mark, so from here on the walk has started. Take it once both capture files have
             # stopped growing (each first dumps the phone's buffered history). One at a time (deathlock).
    need_s; deathlock deathmark
    [ -e "$RUN/death.mark" ] && { echo "deathmark: refused: a window is open: deathcheck ends it"; exit 1; }
    { [ -e "$RUN/death.log" ] || [ -L "$RUN/death.log" ]; } && { echo "deathmark: refused: death.log exists: run deathcheck: it opens a fresh window"; exit 1; }
    m=$(exec 8>&-; snapmark); ns=0; nl=0; nb=0
    while IFS=: read -r k t p n; do
      case "$k" in
        cap=bad) nb=$((nb + 1)) ;;
        cap=syslog) ns=$((ns + 1)); caplive syslog "$t" "$p" || nb=$((nb + 1)) ;;
        cap=logcat) nl=$((nl + 1)); caplive logcat "$t" "$p" || nb=$((nb + 1)) ;;
      esac
    done <<< "$m"
    [ "$ns" -gt 0 ] && [ "$nl" -gt 0 ] && [ "$nb" = 0 ] || { echo "deathmark: refused: syslog captures $ns, logcat captures $nl, captures not live or badly named $nb"; exit 1; }
    ( set -C; umask 077; : > "$RUN/death.log" ) 2>/dev/null || { echo "deathmark: refused: $RUN/death.log not made"; exit 1; }
    writemark "$m" || { echo "deathmark: $RUN/death.mark not written (death.log made): run deathcheck: it opens a fresh window"; exit 1; }
    echo "deathmark: window opened: syslog captures $ns, logcat captures $nl" ;;
  deathcheck) # deathcheck [--restart-expected]: ends the window that $RUN/death.mark opened and opens the next at the same
              # moment, so windows tile: whatever the verdict, the next mark is moved in once the verdict is in death.log
              # (Order, below). Per kind, the crash, ANR and death lines in the window, andvari dev's pid at both ends, each
              # capture's integrity: counts and fixed words only. No line that names the release app counts; a syslog line,
              # and a system-side kind anywhere, only when it names dev. Refused (nothing written but the empty lock file) before the walk has started
              # (started): only deathmark opens the first window.
              # FAIL (1): FATAL EXCEPTION, Fatal signal, ANR in, am_anr, am_crash; no window start (death.mark missing or off
              # its shapes: then every capture file, closed ones too, counts from its first line, and a fresh window opens);
              # no syslog capture or no logcat capture in the window; a capture not live (a pid file that is not
              # ours reads as not live), closed (its lines up to the close still count), restarted, late (a new tag, in its
              # first window, where ALL its lines count: its buffered history holds the events of the gap), shrunk or badly
              # named; death.log not written (also when it is a symlink or not a regular file, or its mode cannot be set);
              # the next mark not written.
              # Otherwise --restart-expected (a step that relaunches the app on purpose): READ (2), never clean. Otherwise FAIL
              # (1) on am_proc_died, am_kill, has died or a pid changed/gone/unknown; NOTE (3) when andvari dev was not running
              # at the window start (running now, or at neither end); else clean (0).
              # Check number n: 1 + the counts lines already in death.log (logcount), so every check that reaches death.log
              # has its own; printed as n=<n> at the start of both lines (n=- when death.log is a symlink, not a regular file
              # or unreadable). One at a time: deathmark and deathcheck take the run's lock (deathlock), and a second one
              # is refused at once (exit 1; nothing written but the empty lock file), so two checks never share an n.
              # Order: the counts line and the verdict line, each after a UTC stamp and n=<n>, are appended to $RUN/death.log
              # in one append (logadd: mode 600 set BEFORE it; a failed append is cut back) FIRST, then the next mark is moved
              # in, then both are printed. When death.log is a symlink or not a regular file, or its mode or the append fails,
              # nothing is appended, the verdict is FAIL (log-not-written, printed only) and the mark stays; a kill between the
              # append and the move also leaves the old mark: either way the next check covers this window again (its lines
              # count twice, none is missed; after log-not-written it also gets the same n). When the move fails, a follow-up
              # verdict line with the same n (next-mark-not-written) is appended and printed: for one n, the LAST verdict line
              # in death.log is the one that counts. When that follow-up cannot be appended, the verdict already in death.log
              # is printed, then a note line: death.log holds exactly the verdict printed, or nothing for that check.
    need_s; rexp=0
    for a in "$@"; do case "$a" in --restart-expected) rexp=1 ;; *) echo "usage: deathcheck [--restart-expected]"; exit 1 ;; esac; done
    deathlock deathcheck
    started || { echo "deathcheck: refused: the walk has not started: deathmark opens the first window"; exit 1; }
    declare -A MK=(); WPID=unknown; hard=; soft=; nowin=
    readmark || { nowin=1; MK=(); WPID=unknown; hard=" no-window-start"; }
    next=$(exec 8>&-; snapmark); now=$(sed -n 's/^pid=//p' <<< "$next")   # this moment: the end of this window, the start of the next
    pidok "$now" || now=unknown                                # (devpid already gave pidok's shapes or unknown)
    ns=0; nl=0; for key in "${!MK[@]}"; do case "$key" in syslog:*) ns=$((ns + 1)) ;; *) nl=$((nl + 1)) ;; esac; done
    [ -n "$nowin" ] || [ "$ns" -gt 0 ] || hard="$hard no-syslog-capture"
    [ -n "$nowin" ] || [ "$nl" -gt 0 ] || hard="$hard no-logcat-capture"
    segadd() { # segadd <kind> <tag> <from> <to>: that file's lines <from>+1 to <to> (mark values, read as base 10), joined to new
      local s; s=$(sed -n "$((10#$3 + 1)),$((10#$4))p" "$EV/$1-$2.txt" | LC_ALL=C grep -a -v -E "$OWN")
      [ "$1" = syslog ] && s=$(printf '%s\n' "$s" | LC_ALL=C grep -a -E "$RX")
      new="$new"$'\n'"$s"
    }
    new=; dead=0; closed=0; rest=0; late=0; shr=0
    while IFS=: read -r k t p n; do
      case "$k" in cap=bad) hard="$hard bad-tag-file"; continue ;; cap=logcat|cap=syslog) k=${k#cap=} ;; *) continue ;; esac
      if [ -n "$nowin" ]; then b=0                                     # no window start: all of it is new
      elif [ -z "${MK[$k:$t]+x}" ]; then late=$((late + 1)); b=0       # late (not in the mark): ALL its lines count here,
                                                                        # its buffered history holds the events of the gap
      else
        read -r mp b <<< "${MK[$k:$t]}"; unset "MK[$k:$t]"
        [ "$n" -ge "$b" ] || { shr=$((shr + 1)); b=0; }               # shrank: all of it is new
        if [ "$p" != "$mp" ]; then if [ "$p" = 0 ]; then dead=$((dead + 1)); else rest=$((rest + 1)); fi
        elif ! caplive "$k" "$t" "$p"; then dead=$((dead + 1)); fi
      fi
      [ "$n" -gt "$b" ] || continue
      segadd "$k" "$t" "$b" "$n"
    done <<< "$next"
    for key in "${!MK[@]}"; do                                         # in the mark, but not open now
      k=${key%%:*}; t=${key#*:}; read -r mp b <<< "${MK[$key]}"
      [ -f "$EV/$k-$t.txt" ] || { dead=$((dead + 1)); continue; }     # no file now
      closed=$((closed + 1)); n=$(wc -l < "$EV/$k-$t.txt")            # closed in this window: its lines up to now count here
      [ "$n" -ge "$b" ] || { shr=$((shr + 1)); b=0; }                 # shrank: all of it is new
      [ "$n" -gt "$b" ] && segadd "$k" "$t" "$b" "$n"
    done
    if [ -n "$nowin" ]; then                                           # no window start: a capture closed since the lost mark
      tre='^[A-Za-z0-9_-]+$'                                           # counts too, from its first line (open ones did, above)
      for f in "$EV"/logcat-*.txt "$EV"/syslog-*.txt; do
        b=${f##*/}; b=${b%.txt}; k=${b%%-*}; t=${b#*-}
        [ -f "$f" ] && [ ! -f "$RUN/$b.pid" ] && [[ $t =~ $tre ]] || continue
        n=$(wc -l < "$f"); [ "$n" -gt 0 ] && segadd "$k" "$t" 0 "$n"
      done
    fi
    named=$(printf '%s\n' "$new" | LC_ALL=C grep -a -E "$RX" | LC_ALL=C grep -a -v -E "$OWN")
    cnt() { printf '%s\n' "$1" | LC_ALL=C grep -a -c "${@:2}"; }
    c1=$(cnt "$new" -F 'FATAL EXCEPTION'); c2=$(cnt "$new" -F 'Fatal signal'); c3=$(cnt "$named" -E "ANR in $RX")
    c4=$(cnt "$named" -w -F am_anr); c5=$(cnt "$named" -w -F am_crash); c6=$(cnt "$named" -w -F am_proc_died)
    c7=$(cnt "$named" -w -F am_kill); c8=$(cnt "$named" -F 'has died')
    if [ "$WPID" = unknown ] || [ "$now" = unknown ]; then pf=unknown
    elif [ "$WPID" = none ] && [ "$now" = none ]; then pf=not-running
    elif [ "$WPID" = "$now" ]; then pf=same
    elif [ "$WPID" = none ]; then pf=none-before
    elif [ "$now" = none ]; then pf=gone
    else pf=changed; fi
    note=
    case "$pf" in
      same) ;;
      not-running) note="not running at either end" ;;
      none-before) note="none-before: not running at the window start, running now as $now" ;;
      *) soft="$soft pid-$pf" ;;
    esac
    [ "$dead" -gt 0 ] && hard="$hard capture-not-live"; [ "$closed" -gt 0 ] && hard="$hard capture-closed"
    [ "$rest" -gt 0 ] && hard="$hard capture-restarted"
    [ "$late" -gt 0 ] && hard="$hard late-capture"; [ "$shr" -gt 0 ] && hard="$hard capture-shrank"
    [ "$c1" -gt 0 ] && hard="$hard FATAL-EXCEPTION"; [ "$c2" -gt 0 ] && hard="$hard Fatal-signal"; [ "$c3" -gt 0 ] && hard="$hard ANR-in"
    [ "$c4" -gt 0 ] && hard="$hard am_anr"; [ "$c5" -gt 0 ] && hard="$hard am_crash"
    [ "$c6" -gt 0 ] && soft="$soft am_proc_died"; [ "$c7" -gt 0 ] && soft="$soft am_kill"; [ "$c8" -gt 0 ] && soft="$soft has-died"
    verdict() { # v, the verdict line, and rc, the exit, from hard, rexp, soft and note
      if [ -n "$hard" ]; then all="$hard$soft"; v="deathcheck: FAIL (${all# })"; rc=1
      elif [ "$rexp" = 1 ]; then v="deathcheck: READ (restart expected: classify each death/kill line from the capture as an app fault or a system kill of an idle cached process)"; rc=2
      elif [ -n "$soft" ]; then v="deathcheck: FAIL (${soft# })"; rc=1
      elif [ -n "$note" ]; then v="deathcheck: NOTE ($note)"; rc=3
      else v="deathcheck: clean"; rc=0; fi
    }
    out="deathcheck counts: FATAL EXCEPTION $c1, Fatal signal $c2, ANR in $c3, am_anr $c4, am_crash $c5, am_proc_died $c6, am_kill $c7, has died $c8; pid $pf ($WPID -> $now); captures in the window: syslog $ns, logcat $nl; not live $dead, closed $closed, restarted $rest, late $late, shrank $shr"
    mt=1; marktemp "$next" || { mt=0; hard="$hard next-mark-not-written"; }
    verdict; ts=$(date -u +%Y-%m-%dT%H:%M:%SZ); nn=
    if lc=$(logcount); then num=$((lc + 1)); else num=-; fi           # the check number; "-": death.log cannot be counted
    # death.log a symlink, or there but not a regular file, or its mode or the append failing: nothing appended; FAIL
    # (log-not-written, printed only), the mark stays
    if [ "$num" != - ] && logadd "$ts n=$num $out"$'\n'"$ts n=$num $v"; then
      pv=$v; prc=$rc                                                   # death.log holds this verdict
      if [ "$mt" = 1 ] && ! mv -f "$RUN/.death.mark.$$" "$RUN/death.mark"; then   # the old mark stays: the next check covers this window again
        hard="$hard next-mark-not-written"; verdict
        if logadd "$ts n=$num $v"; then pv=$v; prc=$rc                 # the follow-up: for one n, the last verdict line counts
        else nn="n=$num note: next mark not moved in, and that FAIL not in death.log: the next check covers this window again"; fi
      fi
    else hard="$hard log-not-written"; verdict; pv=$v; prc=$rc; fi    # the mark is not moved: the next check covers this window again
    rm -f "$RUN/.death.mark.$$"                                        # (a kill before the mv leaves it behind, with the old mark)
    echo "n=$num $out"; echo "n=$num $pv"; [ -z "$nn" ] || echo "$nn"; exit "$prc" ;;
  tap)       # tap <text> [nth]: taps the centre of the nth (default 1st) node whose text or content-desc is exactly <text>
    need_s; t=$1; k=${2:-1}; n=tap-$(date +%H%M%S)
    A shell uiautomator dump "/data/local/tmp/$n.xml" >/dev/null 2>&1
    A pull "/data/local/tmp/$n.xml" "$EV/$n.xml" >/dev/null 2>&1
    A shell rm -f "/data/local/tmp/$n.xml"
    line=$(grep -o -E '<node [^>]*>' "$EV/$n.xml" | grep -F -e "text=\"$t\"" -e "content-desc=\"$t\"" | sed -n "${k}p")
    [ -n "$line" ] || { echo "no node with text '$t' (dump $n.xml)"; exit 1; }
    b=$(printf '%s' "$line" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p')
    set -- $b
    [ $# -eq 4 ] || { echo "no bounds for '$t'"; exit 1; }
    cx=$(( ($1 + $3) / 2 )); cy=$(( ($2 + $4) / 2 ))
    A shell input tap "$cx" "$cy"; echo "tapped '$t' at $cx,$cy" ;;
  tapxy)     # tapxy <x> <y>
    need_s; A shell input tap "$1" "$2"; echo "tapped $1,$2" ;;
  type)      # type <plain text>: NOT for secrets (it is an argument here); spaces become %s
    need_s; v=$(printf '%s' "$1" | sed 's/ /%s/g'); A shell input text "'$v'"; echo "typed ${#1} characters" ;;
  key)       # key <keycode name>, e.g. BACK, ENTER, TAB
    need_s; A shell input keyevent "KEYCODE_$1"; echo "key $1" ;;
  fields)    # fields: the editable fields on screen (class EditText): hint/text, resource-id, bounds
    need_s; n=fields-$(date +%H%M%S)
    A shell uiautomator dump "/data/local/tmp/$n.xml" >/dev/null 2>&1
    A pull "/data/local/tmp/$n.xml" "$EV/$n.xml" >/dev/null 2>&1
    A shell rm -f "/data/local/tmp/$n.xml"
    grep -o -E '<node [^>]*>' "$EV/$n.xml" | grep -E 'class="android.widget.EditText"|editable="true"' \
      | sed -E 's/.*(text="[^"]*").*(resource-id="[^"]*").*(class="[^"]*").*(bounds="[^"]*").*/\1 \2 \3 \4/' | head -n 8 ;;
  *) echo "usage: fold.sh dump <name> [lines] | shot <name> | settings | pkgs | logstart <tag> | logstop <tag> | syslogstart <tag> | syslogstop <tag> | crashscan | deathmark | deathcheck [--restart-expected] | tap <text> [nth] | tapxy <x> <y> | type <text> | key <NAME> | fields"; exit 1 ;;
esac
