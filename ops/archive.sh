#!/usr/bin/env bash
# SQL on stdin or stdout only. Callers must use pipefail and a new target DB.
set -euo pipefail
umask 077
case "$1" in
  seal) age -r "$2" ;;
  open)
    test -s "$3"
    age -d -i "$2" "$3" >/dev/null
    age -d -i "$2" "$3"
    ;;
  *) exit 2 ;;
esac
