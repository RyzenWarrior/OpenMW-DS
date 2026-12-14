#!/usr/bin/env bash
# CI helper: run a command, keep its full output in the log, and if it fails, also report the
# useful part as GitHub error annotations (readable from the checks API, unlike the raw log).
# Compiler errors (Kotlin "e: ..." lines, C/C++ "error:" lines) are reported first, in chunks;
# otherwise the last 40 lines.
#   linux/ci-step.sh "<step name>" command args...
name=$1; shift
log=$(mktemp)
"$@" 2>&1 | tee "$log"
status=${PIPESTATUS[0]}
encode() { cut -c1-400 | sed -e 's/%/%25/g' | awk '{printf "%s%%0A", $0}'; }
if [[ $status -ne 0 ]]; then
  errs=$(mktemp)
  grep -E '^e: |error:|FAILED|What went wrong' "$log" | grep -v '^\s*$' | awk '!seen[$0]++' | head -n 120 > "$errs"
  if [[ -s "$errs" ]]; then
    split -l 30 "$errs" "$errs.part."
    n=0
    for part in "$errs".part.*; do
      n=$((n + 1))
      echo "::error title=${name} failed (exit ${status}), errors part ${n}::$(encode < "$part")"
    done
    rm -f "$errs".part.*
  fi
  echo "::error title=${name} failed (exit ${status}), last lines::$(grep -v '^\s*$' "$log" | tail -n 40 | encode)"
  rm -f "$errs"
fi
rm -f "$log"
exit $status
