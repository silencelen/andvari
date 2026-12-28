#!/usr/bin/env python3
"""bright.py <w> <h>: the Fold walk's brightness check. Reads raw 8-bit gray
frames of w*h bytes from stdin (ffmpeg's in-memory decode of adb exec-out screenrecord) and prints one line per frame:
its index and its mean brightness 0-255. Only numbers; nothing stored. andvari's windows are FLAG_SECURE and record
black, so a flash shows as a dark frame between the pick and the fill. Any exception prints only "error".
Exit: 0 frames read; 1 none; 2 usage or error."""
import sys


def main(argv):
    try:
        try:
            if len(argv) != 3:
                raise ValueError
            w, h = int(argv[1]), int(argv[2])
            if not (1 <= w <= 256 and 1 <= h <= 256):
                raise ValueError
        except ValueError:
            print("usage: bright.py <w 1-256> <h 1-256>  (raw gray frames on stdin)")
            return 2
        n, i, inp = w * h, 0, sys.stdin.buffer
        while True:
            b = inp.read(n)
            if len(b) < n:
                break
            print(f"{i} {sum(b) / n:.1f}", flush=True)
            i += 1
        return 0 if i else 1
    except BaseException:
        print("error")
        return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
