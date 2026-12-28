#!/usr/bin/env python3
"""scrub.py <file>...: test values arrive on stdin, one per line (never in argv). Each occurrence in each named file
becomes "<test value>". Prints only file names and counts, never a value. Run with python3 -I."""
import sys

vals = [line.rstrip("\n") for line in sys.stdin if line.strip()]
if not vals:
    print("scrub: no values on stdin; nothing done")
    sys.exit(1)
for path in sys.argv[1:]:
    with open(path, "r", encoding="utf-8", errors="surrogateescape") as f:
        text = f.read()
    n = sum(text.count(v) for v in vals)
    if n:
        for v in vals:
            text = text.replace(v, "<test value>")
        with open(path, "w", encoding="utf-8", errors="surrogateescape") as f:
            f.write(text)
    print(f"{path.rsplit('/', 1)[-1]}: {n} replaced")
