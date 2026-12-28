#!/usr/bin/env python3
"""mkframes.py <case>: ONE synthetic RAW screencap frame on stdout, for the walk's offline tests (no phone). The page
is drawn as pages/login.html or pages/card.html lay out at 2.5 device px per CSS px: 14 CSS px bands = 35 px, 52 CSS px
boxes = 130 px, the square control box centred above the fields, a blue focus outline and a caret in the focused box,
label letters, a button, grey distractors the placer must ignore (a thin rule, a small solid block, a solid grey icon
and key, a thin-edged key), and Chrome's bars and a keyboard drawn over the page.
  "moved:<login|card>:<dy>"            every field FILLED as Chrome shows an autofilled field (green band, light-blue
                                       content with glyph-like strokes), the page moved by dy px;
  "shift:<login|card>:<dx>:<dy>:<box>" the page moved by (dx, dy), <box> left EMPTY, every other field filled so."""
import sys

WHITE, BLACK, BLUE = (255, 255, 255), (0, 0, 0), (0, 0, 255)
GREY, GREEN, AUTOFILL = (128, 128, 128), (0, 160, 0), (232, 240, 254)
P3_GREY, P3_GREEN = (127, 129, 131), (70, 156, 43)   # #808080 and #00A000 as a Display P3 capture would give them
LOGIN = ["username", "password"]
CARD = ["cc-name", "cc-exp-month", "cc-exp-year", "cc-csc", "cc-number"]
T = 35


class Frame:
    def __init__(self, w, h):
        self.w, self.h = w, h
        self.buf = bytearray(b"\xff" * (w * h * 4))

    def rect(self, x0, y0, x1, y1, c):
        x0, y0, x1, y1 = max(x0, 0), max(y0, 0), min(x1, self.w - 1), min(y1, self.h - 1)
        if x0 > x1 or y0 > y1:
            return
        row = bytes((c[0], c[1], c[2], 255)) * (x1 - x0 + 1)
        for y in range(y0, y1 + 1):
            o = (y * self.w + x0) * 4
            self.buf[o:o + len(row)] = row

    def bands(self, x0, y0, x1, y1, t, c):
        self.rect(x0, y0, x1, y0 + t - 1, c)
        self.rect(x0, y1 - t + 1, x1, y1, c)
        self.rect(x0, y0, x0 + t - 1, y1, c)
        self.rect(x1 - t + 1, y0, x1, y1, c)


def draw(kind, fill=(), colours=(GREY, GREEN), dy=0, cx=295, extra_square=False, covered=False, h=1600,
         autofill=False, dx=0):
    f = Frame(720, h)
    grey, green = colours

    def r(x0, y0, x1, y1, c):
        f.rect(x0 + dx, y0 + dy, x1 + dx, y1 + dy, c)

    def b(x0, y0, x1, y1, t, c):
        f.bands(x0 + dx, y0 + dy, x1 + dx, y1 + dy, t, c)

    for i in range(10):
        r(30 + 22 * i, 235, 42 + 22 * i, 262, BLACK)
    b(cx, 290, cx + 129, 419, T, grey)
    if extra_square:
        b(520, 290, 649, 419, T, grey)
    if kind == "login":
        boxes = [("username", 30, 480, 689, 609), ("password", 30, 670, 689, 799)]
        labels, focus, button = [440, 630], 0, 820
    else:
        boxes = [("cc-name", 30, 480, 689, 609), ("cc-exp-month", 30, 670, 236, 799),
                 ("cc-exp-year", 257, 670, 463, 799), ("cc-csc", 484, 670, 689, 799),
                 ("cc-number", 30, 860, 689, 989)]
        labels, focus, button = [440, 630, 820], 4, 1010
    for y in labels:
        for i in range(6):
            r(30 + 20 * i, y, 40 + 20 * i, y + 28, BLACK)
    for name, x0, y0, x1, y1 in boxes:
        b(x0, y0, x1, y1, T, green if name in fill else grey)
        if autofill and name in fill:
            r(x0 + T, y0 + T, x1 - T, y1 - T, AUTOFILL)
            for x in range(x0 + T + 15, x1 - T - 15, 7):
                r(x, y0 + T + 8, x + 3, y1 - T - 8, BLACK)
    _, x0, y0, x1, y1 = boxes[focus]
    b(x0 - 15, y0 - 15, x1 + 15, y1 + 15, 7, BLUE)
    r(x0 + T + 15, y0 + T + 5, x0 + T + 17, y1 - T - 5, BLACK)
    b(30, button, 230, button + 50, 5, BLACK)
    f.rect(30, 1074, 689, 1076, GREY)
    f.rect(600, 1080, 639, 1096, GREY)
    if covered:
        f.rect(30, 615, 689, 900, (60, 60, 60))
        f.rect(32, 617, 687, 898, (250, 250, 250))
    f.rect(0, 0, 719, 79, (30, 30, 30))
    f.rect(0, 80, 719, 219, (241, 243, 244))
    f.rect(100, 120, 600, 180, WHITE)
    f.rect(120, 135, 400, 165, (95, 99, 104))
    f.rect(640, 130, 679, 169, GREY)
    f.rect(0, 1100, 719, h - 1, (235, 235, 235))
    for row in range(4):
        for c in range(9):
            f.rect(20 + 78 * c, 1130 + 110 * row, 88 + 78 * c, 1220 + 110 * row, WHITE)
    f.rect(20, 1130, 88, 1220, GREY)
    f.bands(98, 1130, 166, 1220, 4, GREY)
    return f


def emit(f, hdr, fmt=1, dataspace=0):
    head = f.w.to_bytes(4, "little") + f.h.to_bytes(4, "little") + fmt.to_bytes(4, "little")
    if hdr == 16:
        head += dataspace.to_bytes(4, "little")
    sys.stdout.buffer.write(head + bytes(f.buf))


CASES = {
    "login-empty16": lambda: emit(draw("login"), 16),
    "login-empty12": lambda: emit(draw("login"), 12),
    "login-filled12": lambda: emit(draw("login", fill=LOGIN), 12),
    "login-user16": lambda: emit(draw("login", fill=("username",)), 16),
    "login-p3": lambda: emit(draw("login", fill=("username",), colours=(P3_GREY, P3_GREEN)), 16, dataspace=143261696),
    "login-moved": lambda: emit(draw("login", dy=60), 16),
    "login-pitch": lambda: emit(draw("login", dy=190), 16),
    "login-up": lambda: emit(draw("login", dy=-190), 16),
    "login-small": lambda: emit(draw("login", h=1500), 16),
    "login-covered": lambda: emit(draw("login", covered=True), 16),
    "card-empty16": lambda: emit(draw("card"), 16),
    "card-a12": lambda: emit(draw("card", fill=CARD), 12),
    "card-b16": lambda: emit(draw("card", fill=[n for n in CARD if n != "cc-csc"]), 16),
    "card-twosquares": lambda: emit(draw("card", extra_square=True), 16),
    "card-clash": lambda: emit(draw("card", cx=257), 16),
    "bad-trunc": lambda: sys.stdout.buffer.write((720).to_bytes(4, "little") + (1600).to_bytes(4, "little")
                                                 + (1).to_bytes(4, "little") + b"\x80" * 100),
    "bad-format": lambda: emit(draw("login"), 16, fmt=5),
    "bad-empty": lambda: None,
}

if __name__ == "__main__":
    a = sys.argv[1].split(":")
    if a[0] == "moved":
        emit(draw(a[1], fill=LOGIN if a[1] == "login" else CARD, dy=int(a[2]), autofill=True), 16)
    elif a[0] == "shift":
        names = LOGIN if a[1] == "login" else CARD
        emit(draw(a[1], fill=[n for n in names if n != a[4]], dx=int(a[2]), dy=int(a[3]), autofill=True), 16)
    else:
        CASES[sys.argv[1]]()
