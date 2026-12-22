#!/usr/bin/env python3
"""strips.py place|read <strips.json>: the Fold walk's fill evidence by border colour.
Reads ONE raw screencap frame from stdin (adb exec-out "screencap -d <display> 2>/dev/null", no -p), keeps it
in memory only, and prints only rectangles and a count (place) or, per strip, its mean R G B and a colour word, then
one verdict line (read). Never prints or stores pixel data. Any exception prints only "error".

RAW frame: little-endian uint32 width, height, format (1 = RGBA_8888; 2 = RGBX_8888 reads the same), on newer Android
a 4th uint32 (dataspace), then width*height*4 bytes. The header size (12 or 16) is told from the total length.
stdin is read up to 16+8192*8192*4+1 bytes; a longer stream is an error.

place: from a frame of the EMPTY page (field focused, keyboard or suggestions up, before any fill). Finds the grey
  state borders (#808080, each channel give or take 28), keeps only boxes whose four bands are one solid ring of one
  thickness around a hole, tells the control box by its square shape, names the fields in reading order (login 1+1,
  card 1+3+1 rows) and picks strips wholly inside the bands, outside the text boxes:
    a field:   its TOP band, margin tt//4 from each band edge, the middle of its width (at most 120 px);
    control:   the control box's TOP band, margin max(1, tt//4 - 2), SMALLER than every field's, so the page cannot
               move far enough to take a field strip out of its band without first taking this one out of its own;
    control-x: the control box's LEFT band, margin tl//4, between the corners; control-r: its RIGHT band, mirrored.
               Both are taller than a band is thick and stand in columns where no field has an upright band, so a
               sideways move, a move onto another band, or a move that lays the control box's corner on a field's
               corner (the right band then falls in that field's hole) shows too.
  Writes strips.json: names and rectangles only ("frame" is the frame's own rectangle). Refuses (exit 5) unless every
  box is found and every strip is wholly grey.
read: the three control strips FIRST, pixel by pixel: unless every pixel of all three is grey, it prints only their
  lines and "verdict: control changed: re-place from an empty frame" (exit 3), no field line. Otherwise each field's
  line, its mean R G B and grey|green|other, then "verdict: control grey; <field> empty|filled|unclear; ...".
Exit: 0 done; 2 unreadable frame, strips file, arguments or error; 3 control changed or frame size changed
(re-place); 4 control grey but a field unclear; 5 place refused.
"""
import json
import os
import re
import sys

LOGIN = ["username", "password"]
CARD = ["cc-name", "cc-exp-month", "cc-exp-year", "cc-csc", "cc-number"]
CONTROLS = ["control", "control-x", "control-r"]
LAYOUTS = {(1, 1): ("login", LOGIN), (1, 3, 1): ("card", CARD)}
GREY_LO, GREY_HI = 100, 156
TBL = bytes(1 if GREY_LO <= v <= GREY_HI else 0 for v in range(256))
RUN = re.compile(rb"\x01{4,}")
MIN_BAND = 6
CAP = 16 + 8192 * 8192 * 4 + 1
AGAIN = "re-place from a frame of the EMPTY page, field focused, every box in view"


def frame(data):
    """(width, height, pixel bytes), or None when the bytes are not one RAW frame."""
    if len(data) < 16:
        return None
    w = int.from_bytes(data[0:4], "little")
    h = int.from_bytes(data[4:8], "little")
    fmt = int.from_bytes(data[8:12], "little")
    if not (0 < w <= 8192 and 0 < h <= 8192) or fmt not in (1, 2):
        return None
    body = w * h * 4
    if len(data) == 16 + body:
        return w, h, data[16:]
    if len(data) == 12 + body:
        return w, h, data[12:]
    return None


def colour(r, g, b):
    if max(r, g, b) - min(r, g, b) <= 24 and GREY_LO <= (r + g + b) / 3 <= GREY_HI:
        return "grey"
    if g >= 100 and g - max(r, b) >= 50:
        return "green"
    return "other"


def grey_mask(px, w, h):
    """One byte per pixel: 1 where R, G and B are all within GREY_LO..GREY_HI."""
    m = (int.from_bytes(px[0::4].translate(TBL), "big")
         & int.from_bytes(px[1::4].translate(TBL), "big")
         & int.from_bytes(px[2::4].translate(TBL), "big"))
    return m.to_bytes(w * h, "big")


def components(mask, w, h):
    """4-connected grey regions built from row runs of at least 4 px: [x0, y0, x1, y1, pixel count]."""
    runs, parent = [], []

    def find(i):
        while parent[i] != i:
            parent[i] = parent[parent[i]]
            i = parent[i]
        return i

    prev = []
    for y in range(h):
        cur, j, base = [], 0, y * w
        for mt in RUN.finditer(mask, base, base + w):
            x0, x1 = mt.start() - base, mt.end() - 1 - base
            i = len(runs)
            runs.append((y, x0, x1))
            parent.append(i)
            while j < len(prev) and runs[prev[j]][2] < x0:
                j += 1
            k = j
            while k < len(prev) and runs[prev[k]][1] <= x1:
                a, b = find(prev[k]), find(i)
                if a != b:
                    parent[b] = a
                k += 1
            cur.append(i)
        prev = cur
    comps = {}
    for i, (y, x0, x1) in enumerate(runs):
        c = comps.setdefault(find(i), [x0, y, x1, y, 0])
        c[0], c[2], c[3] = min(c[0], x0), max(c[2], x1), max(c[3], y)
        c[4] += x1 - x0 + 1
    return list(comps.values())


def ring(c, mask, w):
    """The box when the region is one solid rectangular ring of one band thickness around a hole, else None."""
    x0, y0, x1, y1, count = c
    bw, bh = x1 - x0 + 1, y1 - y0 + 1
    ym, xm = (y0 + y1) // 2, (x0 + x1) // 2

    def along(x, y, dx, dy):
        k = 0
        while x0 <= x <= x1 and y0 <= y <= y1 and mask[y * w + x]:
            k, x, y = k + 1, x + dx, y + dy
        return k

    tl, tr, tt, tb = along(x0, ym, 1, 0), along(x1, ym, -1, 0), along(xm, y0, 0, 1), along(xm, y1, 0, -1)
    ts = (tl, tr, tt, tb)
    if min(ts) < MIN_BAND or max(ts) - min(ts) > max(3, min(ts) // 4):
        return None
    if tl + tr > bw - 4 or tt + tb > bh - 4:
        return None
    area = bw * bh - (bw - tl - tr) * (bh - tt - tb)
    if abs(count - area) > 0.06 * area:
        return None
    return {"x0": x0, "y0": y0, "x1": x1, "y1": y1, "w": bw, "h": bh, "t": min(ts),
            "tl": tl, "tr": tr, "tt": tt, "tb": tb}


def rows_of(boxes):
    rows = []
    for r in sorted(boxes, key=lambda r: (r["y0"], r["x0"])):
        if rows and abs(r["y0"] - rows[-1][0]["y0"]) <= r["t"]:
            rows[-1].append(r)
        else:
            rows.append([r])
    for row in rows:
        row.sort(key=lambda r: r["x0"])
    return rows


def top_strip(r, q):
    sw = min(max(r["w"] // 4, MIN_BAND), 120)
    return [r["x0"] + (r["w"] - sw) // 2, r["y0"] + q, sw, r["tt"] - 2 * q]


def field_strip(r):
    return top_strip(r, r["tt"] // 4)


def control_strip(r):
    return top_strip(r, max(1, r["tt"] // 4 - 2))


def column_strip(r):
    q = r["tl"] // 4
    return [r["x0"] + q, r["y0"] + r["tt"], r["tl"] - 2 * q, r["h"] - r["tt"] - r["tb"]]


def right_strip(r):
    q = r["tr"] // 4
    return [r["x1"] - r["tr"] + 1 + q, r["y0"] + r["tt"], r["tr"] - 2 * q, r["h"] - r["tt"] - r["tb"]]


def all_grey(mask, w, rect):
    x, y, sw, sh = rect
    return all(mask[yy * w + x:yy * w + x + sw].count(1) == sw for yy in range(y, y + sh))


def refuse(why):
    print(why)
    return 5


def place(path, px, w, h):
    mask = grey_mask(px, w, h)
    big = [c for c in components(mask, w, h)
           if c[2] - c[0] + 1 >= 3 * MIN_BAND and c[3] - c[1] + 1 >= 3 * MIN_BAND]
    boxes = [r for r in (ring(c, mask, w) for c in big) if r]
    if not boxes:
        return refuse("found 0 grey boxes: " + AGAIN)
    ts = [r["t"] for r in boxes]
    if max(ts) - min(ts) > max(3, min(ts) // 4):
        return refuse(f"found {len(boxes)} grey boxes with unlike bands: " + AGAIN)
    square = [r for r in boxes if 0.75 <= r["w"] / r["h"] <= 1.33]
    fields = [r for r in boxes if not 0.75 <= r["w"] / r["h"] <= 1.33]
    rows = rows_of(fields)
    sig = tuple(len(row) for row in rows)
    if len(square) != 1 or sig not in LAYOUTS:
        shape = "+".join(str(n) for n in sig) or "0"
        return refuse(f"found {len(square)} control boxes and {len(fields)} fields in rows {shape} "
                      f"(want 1, and 1+1 login or 1+3+1 card): " + AGAIN)
    kind, names = LAYOUTS[sig]
    ctl = square[0]
    cs, xs, rs = control_strip(ctl), column_strip(ctl), right_strip(ctl)
    if cs[1] - ctl["y0"] >= min(r["tt"] // 4 for r in fields) or cs[2] < 2 or cs[3] < 2:
        return refuse("the bands are too thin for a control margin smaller than the fields': fix the page")
    for s in (xs, rs):
        if s[3] < ctl["tt"] + 2 or s[2] < 2:
            return refuse("the control box is too small for its column strips: fix the page")
        for r in fields:
            for b0, b1 in ((r["x0"], r["x0"] + r["tl"] - 1), (r["x1"] - r["tr"] + 1, r["x1"])):
                if s[0] <= b1 and b0 <= s[0] + s[2] - 1:
                    return refuse("a control strip shares a column with a field's upright band: fix the page")
    strips = [{"name": n, "rect": field_strip(r)} for n, r in zip(names, [r for row in rows for r in row])]
    strips += [{"name": "control", "rect": cs}, {"name": "control-x", "rect": xs}, {"name": "control-r", "rect": rs}]
    if not all(all_grey(mask, w, s["rect"]) for s in strips):
        return refuse("a strip is not wholly grey: " + AGAIN)
    tmp = os.path.join(os.path.dirname(os.path.abspath(path)), f".strips-{os.getpid()}.tmp")
    try:
        fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, "w") as f:
            f.write(json.dumps({"frame": [0, 0, w, h], "strips": strips}) + "\n")
        os.replace(tmp, path)
    except OSError:
        print("cannot write the strips file")
        return 2
    for s in strips:
        x, y, sw, sh = s["rect"]
        print(f"{s['name']} x={x} y={y} w={sw} h={sh}")
    print(f"count {len(strips)} ({kind})")
    return 0


def load(path):
    try:
        with open(path, encoding="utf-8") as f:
            doc = json.load(f)
    except (OSError, ValueError):
        return None
    if not isinstance(doc, dict) or set(doc) != {"frame", "strips"}:
        return None
    fr, ss = doc["frame"], doc["strips"]
    if not (isinstance(fr, list) and len(fr) == 4 and all(type(v) is int for v in fr) and fr[:2] == [0, 0]):
        return None
    if not isinstance(ss, list) or not all(isinstance(s, dict) and set(s) == {"name", "rect"} for s in ss):
        return None
    if [s["name"] for s in ss] not in (LOGIN + CONTROLS, CARD + CONTROLS):
        return None
    for s in ss:
        r = s["rect"]
        if not (isinstance(r, list) and len(r) == 4 and all(type(v) is int for v in r)):
            return None
        x, y, sw, sh = r
        if x < 0 or y < 0 or sw < 1 or sh < 1 or x + sw > fr[2] or y + sh > fr[3]:
            return None
    return doc


def mean(px, w, rect):
    x, y, sw, sh = rect
    rs = gs = bs = 0
    for yy in range(y, y + sh):
        row = px[(yy * w + x) * 4:(yy * w + x + sw) * 4]
        rs, gs, bs = rs + sum(row[0::4]), gs + sum(row[1::4]), bs + sum(row[2::4])
    n = sw * sh
    return rs / n, gs / n, bs / n


def every_pixel_grey(px, w, rect):
    x, y, sw, sh = rect
    for yy in range(y, y + sh):
        row = px[(yy * w + x) * 4:(yy * w + x + sw) * 4]
        if any(row[c::4].translate(TBL).count(1) != sw for c in (0, 1, 2)):
            return False
    return True


def read(path, px, w, h):
    doc = load(path)
    if doc is None:
        print("unreadable strips file: place first")
        return 2
    if doc["frame"][2:] != [w, h]:
        print("verdict: frame size changed: re-place from an empty frame")
        return 3
    n = len(CONTROLS)
    steady = True
    for s in doc["strips"][-n:]:
        r, g, b = mean(px, w, s["rect"])
        whole = every_pixel_grey(px, w, s["rect"])
        steady = steady and whole
        word = "grey" if whole else ("green" if colour(r, g, b) == "green" else "other")
        print(f"{s['name']} {round(r)} {round(g)} {round(b)} {word}")
    if not steady:
        print("verdict: control changed: re-place from an empty frame")
        return 3
    said = []
    for s in doc["strips"][:-n]:
        r, g, b = mean(px, w, s["rect"])
        word = colour(r, g, b)
        print(f"{s['name']} {round(r)} {round(g)} {round(b)} {word}")
        said.append((s["name"], {"grey": "empty", "green": "filled"}.get(word, "unclear")))
    print("verdict: control grey; " + "; ".join(f"{n} {v}" for n, v in said))
    return 4 if any(v == "unclear" for _, v in said) else 0


def main(argv):
    try:
        if len(argv) != 3 or argv[1] not in ("place", "read") or not argv[2].endswith(".json"):
            print("usage: strips.py place|read <strips.json>  (one RAW frame on stdin)")
            return 2
        data = sys.stdin.buffer.read(CAP)
        if len(data) >= CAP:
            raise ValueError
        fr = frame(data)
        data = b""
        if fr is None:
            print("unreadable frame")
            return 2
        w, h, px = fr
        return place(argv[2], px, w, h) if argv[1] == "place" else read(argv[2], px, w, h)
    except BaseException:
        print("error")
        return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
