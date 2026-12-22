#!/bin/bash
# fake adb: -s S shell <cmd> | -s S pull <remote> <local>; the fixture named by $T/current
T=$(dirname "$0")
[ "$1" = -s ] && shift 2
case "$1" in pull) cp -- "$T/fx/$(cat "$T/current")" "$3";; shell) :;; esac
exit 0
