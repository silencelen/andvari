#!/usr/bin/env python3
"""aliases.py <strips.json> <login|card>: for the walk's offline tests. Lists every page translation
(dx, dy) under which control and control-x both sample only grey PAGE pixels (the bands of the boxes as mkframes.py
draws them, every field EMPTY: the worst case) while some field strip leaves its own top band. A rectangle lies wholly
in the grey only inside one band rectangle, and control-x (taller than a band is thick) only inside an upright band,
so the translations come from each box's upright bands: the search is complete, not sampled. Prints
"aliases2 <n>" (they fool control and control-x), "aliases3 <m>" (they fool control-r too: must be 0), then, per
family (the box whose upright band holds control-x), up to five members under which both controls sample only that
box's and the control box's bands, so a frame with that box EMPTY and every other field filled fools the two:
"sample <dx> <dy> <box>"."""
import json
import sys

T = 35
CTL = ("control", 295, 290, 424, 419)
BOXES = {"login": [("username", 30, 480, 689, 609), ("password", 30, 670, 689, 799)],
         "card": [("cc-name", 30, 480, 689, 609), ("cc-exp-month", 30, 670, 236, 799),
                  ("cc-exp-year", 257, 670, 463, 799), ("cc-csc", 484, 670, 689, 799),
                  ("cc-number", 30, 860, 689, 989)]}


def bands(x0, y0, x1, y1):
    return [(x0, y0, x1, y0 + T - 1), (x0, y1 - T + 1, x1, y1), (x0, y0, x0 + T - 1, y1), (x1 - T + 1, y0, x1, y1)]


def inside(r, dx, dy, among):
    x0, y0, x1, y1 = r[0] - dx, r[1] - dy, r[0] + r[2] - 1 - dx, r[1] + r[3] - 1 - dy
    return any(a <= x0 and x1 <= c and b <= y0 and y1 <= d for a, b, c, d in among)


def main(argv):
    with open(argv[1], encoding="utf-8") as f:
        rects = {s["name"]: s["rect"] for s in json.load(f)["strips"]}
    boxes = BOXES[argv[2]]
    allb = [CTL] + boxes
    own = {name: bands(*box) for name, *box in allb}
    grey = [b for bs in own.values() for b in bs]
    ctl, cx, cr = rects["control"], rects["control-x"], rects["control-r"]
    fam, n2, n3, seen = {}, 0, 0, set()
    for name, *_box in allb:
        for a, b, c, d in own[name][2:]:
            for dx in range(cx[0] + cx[2] - 1 - c, cx[0] - a + 1):
                for dy in range(cx[1] + cx[3] - 1 - d, cx[1] - b + 1):
                    if (dx, dy) in seen:
                        continue
                    seen.add((dx, dy))
                    if not (inside(ctl, dx, dy, grey) and inside(cx, dx, dy, grey)):
                        continue
                    if all(inside(rects[f], dx, dy, own[f][:1]) for f, *_r in boxes):
                        continue
                    n2 += 1
                    n3 += inside(cr, dx, dy, grey)
                    held = own["control"] + own[name]
                    if inside(ctl, dx, dy, held) and inside(cx, dx, dy, held):
                        fam.setdefault(name, []).append((dx, dy))
    print(f"aliases2 {n2}")
    print(f"aliases3 {n3}")
    for name, members in fam.items():
        members.sort()
        picks = {min(members, key=lambda m: m[0] + m[1]), max(members, key=lambda m: m[0] + m[1]),
                 min(members, key=lambda m: m[0] - m[1]), max(members, key=lambda m: m[0] - m[1]),
                 members[len(members) // 2]}
        for dx, dy in sorted(picks):
            print(f"sample {dx} {dy} {name}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
