#!/usr/bin/env bash
# CI helper: build with Josh's newest companion code. Replaces everything except linux/ and
# .github/ with the upstream repository's main branch (the Android app, its OpenMW patches and
# pinned OpenMW version, the companion's Lua and Kotlin), so a scheduled build picks up his
# updates without anyone syncing the fork.
#   linux/ci-use-upstream.sh [repo] [branch]
set -euo pipefail
REPO=${1:-Josh-Daniels/OpenMW-DS}
BRANCH=${2:-main}
git fetch -q --depth 1 "https://github.com/$REPO" "$BRANCH"
UP=$(git rev-parse FETCH_HEAD)
git -c advice.detachedHead=false checkout FETCH_HEAD -- . ':(exclude)linux' ':(exclude).github'
echo "ci-use-upstream: companion code from $REPO@$BRANCH (${UP:0:10})"
echo "upstream_commit=$UP" >> "${GITHUB_OUTPUT:-/dev/null}"
echo "$UP" > linux/.upstream-commit
