#!/usr/bin/env python3
"""Widen the companion's `#ifdef __ANDROID__` guards to also cover OPENMW_DS_LINUX.

usage: widen_guards.py <git-source-dir> <base-commit>

Runs AFTER the companion patches are applied (as written - rewriting them first would break
later patches that use those lines as context). Only lines the patches ADDED since
<base-commit> are touched, so OpenMW's own Android code keeps its plain __ANDROID__ checks.

    #ifdef __ANDROID__   ->  #if defined(__ANDROID__) || defined(OPENMW_DS_LINUX)
    #ifndef __ANDROID__  ->  #if !defined(__ANDROID__) && !defined(OPENMW_DS_LINUX)
"""
import re
import subprocess
import sys

IFDEF = re.compile(r"^(\s*)#\s*ifdef\s+__ANDROID__\s*$")
IFNDEF = re.compile(r"^(\s*)#\s*ifndef\s+__ANDROID__\s*$")
HUNK = re.compile(r"^@@ -\d+(?:,\d+)? \+(\d+)(?:,(\d+))? @@")


def main():
    src, base = sys.argv[1], sys.argv[2]
    diff = subprocess.run(
        ["git", "-C", src, "diff", "-U0", "--no-color", base, "--", ".", ":!apps/openmw/androidmain.cpp"],
        check=True, capture_output=True, text=True, errors="surrogateescape",
    ).stdout

    added = {}  # file -> set of 1-based line numbers added by the patches
    current = None
    for line in diff.splitlines():
        if line.startswith("+++ "):
            current = line[6:] if line.startswith("+++ b/") else None
        elif line.startswith("@@") and current:
            m = HUNK.match(line)
            start, count = int(m.group(1)), int(m.group(2) or 1)
            added.setdefault(current, set()).update(range(start, start + count))

    changed = 0
    for path, lines in sorted(added.items()):
        full = "%s/%s" % (src, path)
        with open(full, encoding="utf-8", errors="surrogateescape", newline="") as f:
            text = f.read().split("\n")
        dirty = False
        for n in lines:
            i = n - 1
            if i >= len(text):
                continue
            raw = text[i]
            cr = raw.endswith("\r")
            body = raw[:-1] if cr else raw
            m = IFDEF.match(body)
            if m:
                body = m.group(1) + "#if defined(__ANDROID__) || defined(OPENMW_DS_LINUX)"
            else:
                m = IFNDEF.match(body)
                if m:
                    body = m.group(1) + "#if !defined(__ANDROID__) && !defined(OPENMW_DS_LINUX)"
            if m:
                text[i] = body + ("\r" if cr else "")
                dirty = True
                changed += 1
        if dirty:
            with open(full, "w", encoding="utf-8", errors="surrogateescape", newline="") as f:
                f.write("\n".join(text))
    print("widen_guards: %d companion guard(s) now also cover Linux" % changed)


if __name__ == "__main__":
    main()
