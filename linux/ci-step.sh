#!/usr/bin/env bash
# CI helper: run a command, keep its full output in the log, and if it fails, also report its
# last lines as a GitHub error annotation (readable from the checks API, unlike the raw log).
#   linux/ci-step.sh "<step name>" command args...
name=$1; shift
log=$(mktemp)
"$@" 2>&1 | tee "$log"
status=${PIPESTATUS[0]}
if [[ $status -ne 0 ]]; then
  tail_text=$(grep -v '^\s*$' "$log" | tail -n 40 | cut -c1-300 | sed -e 's/%/%25/g' | awk '{printf "%s%%0A", $0}')
  echo "::error title=${name} failed (exit ${status})::${tail_text}"
fi
rm -f "$log"
exit $status
