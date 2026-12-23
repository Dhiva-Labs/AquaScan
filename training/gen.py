#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Synthetic training scenes for the AquaScan page finder.

Every scene is a sheet of paper bent in 3D (curl, creases, lifted corners),
printed or written on, lit unevenly, photographed at an angle over a random
background, with fingers, shadows, clutter, blur, noise and JPEG damage.
Labels come from the same geometry, so they are exact, also under a finger.

scene(rng) returns
    image   H x W x 3 uint8 RGB
    mask    H x W uint8, page area (0..255, anti-aliased), also under fingers
    edge    H x W uint8, 255 on the page outline inside the frame
    hand    H x W uint8, fingers
    corner  H x W uint8, small gaussians on the page corners inside the frame
    sides   4 x 33 x 2 float32, outline in pixels: top, right, bottom, left of the sheet
    kind    0 page, 1 no page, 2 page larger than the frame
"""
import ctypes
import glob
import os
import string

import cv2
import numpy as np
from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
H, W = 256, 192            # network input: portrait 4:3
SS = 2                     # supersampling while rendering
GW, GH = 33, 45            # sheet mesh
_lib = ctypes.CDLL(os.path.join(HERE, "libraster.so"))
_fp = np.ctypeslib.ndpointer(dtype=np.float32, flags="C_CONTIGUOUS")
_lib.raster_grid.argtypes = [_fp, _fp] + [ctypes.c_int] * 4 + [_fp] * 4

cv2.setNumThreads(1)


def _latin(path):
    """False for fonts of other scripts: they would print every English word as empty boxes."""
    try:
        f = ImageFont.truetype(path, 24)
        box = [bytes(f.getmask(c)) for c in "\uffff\U000effff"]
        ink = [bytes(f.getmask(c)) for c in "aegkmt037"]
        return len(set(ink)) == len(ink) and not set(ink) & set(box)
    except Exception:  # broken or odd font
        return False


FONTS = [f for f in sorted(glob.glob("/usr/share/fonts/**/*.?tf", recursive=True))
         if not any(n in f for n in ("Emoji", "Symbol", "D050000L")) and _latin(f)]
WORDS = ("the of and to in is that for it as was with be by on not he his but at are this have from or had an they which one "
         "you were all her she there would their we him been has when who will no more if out so up said what its about than "
         "into them can only other time new some could these two may first then do any like my now over such our man me even "
         "most made after also did many off before must well back through years much where your way down should because long "
         "each just state people too little good very make world still see own work men day get here between both under never "
         "same another know while last might us great old year come since against go came right used take three invoice total "
         "amount date signature address name number receipt physics chemistry engineering equation force energy matrix").split()


def _text_line(rng, nchar):
    out = []
    n = 0
    while n < nchar:
        w = WORDS[rng.integers(len(WORDS))] if rng.random() < 0.85 else "".join(rng.choice(list(string.digits + "./-"), 6))
        out.append(w)
        n += len(w) + 1
    return " ".join(out)


def _font(rng, size):
    for _ in range(8):
        try:
            return ImageFont.truetype(FONTS[rng.integers(len(FONTS))], int(size))
        except Exception:  # broken or odd font: try another
            continue
    return ImageFont.load_default()


def page_texture(rng):
    """One flat page, RGB, longest side about 760 px."""
    ratio = rng.choice([1.414, 1.414, 1.414, 1.294, 1.294, 1.5, 1.0, 1.75, 2.3, 3.0, 1.586], p=[.2, .15, .1, .1, .05, .1, .05, .08, .07, .04, .06])
    h = 760
    w = int(h / ratio)
    paper = rng.choice(["white", "cream", "colour", "grey", "kraft"], p=[.66, .14, .10, .07, .03])
    if paper == "white":
        base = np.array([250, 250, 248]) - rng.integers(0, 12, 3)
    elif paper == "cream":
        base = np.array([246, 238, 218]) - rng.integers(0, 14, 3)
    elif paper == "colour":
        base = np.array([[250, 225, 232], [222, 240, 250], [252, 246, 190], [220, 245, 222], [250, 222, 190], [200, 215, 245]][rng.integers(6)])
    elif paper == "grey":
        base = np.array([214, 212, 206]) - rng.integers(0, 20, 3)
    else:
        base = np.array([200, 170, 130]) - rng.integers(0, 15, 3)
    img = Image.new("RGB", (w, h), tuple(int(v) for v in base))
    d = ImageDraw.Draw(img)
    ink = tuple(int(v) for v in rng.integers(10, 80, 3)) if rng.random() < 0.8 else tuple(int(v) for v in rng.integers(20, 150, 3))
    m = int(w * rng.uniform(0.03, 0.13))
    kind = rng.choice(["print", "columns", "form", "hand", "receipt", "flyer", "blank", "graph", "dense", "photo"],
                      p=[.22, .10, .12, .20, .08, .08, .06, .05, .05, .04])
    if kind in ("print", "dense", "columns"):
        cols = 1 if kind == "print" else (1 if kind == "dense" else int(rng.integers(2, 5)))
        y0 = m
        if rng.random() < 0.7:
            f = _font(rng, rng.integers(22, 60))
            for _ in range(int(rng.integers(1, 4))):
                d.text((m, y0), _text_line(rng, int(rng.integers(8, 30)))[:40], font=f, fill=ink)
                y0 += int(f.size * 1.25)
            y0 += 8
        size = int(rng.integers(6, 10)) if kind == "dense" else int(rng.integers(8, 17))
        f = _font(rng, size)
        cw = (w - 2 * m) // cols
        for c in range(cols):
            y = y0
            x = m + c * cw
            while y < h - m:
                if rng.random() < 0.06:
                    y += size * 2
                    continue
                if cols > 1 and rng.random() < 0.02:
                    hh = int(rng.integers(40, 160))
                    d.rectangle([x, y, x + cw - 10, y + hh], fill=tuple(int(v) for v in rng.integers(40, 210, 3)))
                    y += hh + 8
                    continue
                n = int((cw - 10) / (size * 0.5) * (1 if rng.random() < 0.85 else rng.uniform(0.2, 0.9)))
                t = _text_line(rng, max(3, n))
                while d.textlength(t, font=f) > cw - 10 and len(t) > 4:
                    t = t[:-3]
                d.text((x, y), t, font=f, fill=ink)
                y += int(size * rng.uniform(1.3, 1.5))
    elif kind == "form":
        f = _font(rng, rng.integers(9, 15))
        y = m
        if rng.random() < 0.6:
            hh = int(rng.integers(25, 90))
            d.rectangle([0 if rng.random() < .4 else m, y, w - (0 if rng.random() < .4 else m), y + hh], fill=tuple(int(v) for v in rng.integers(20, 170, 3)))
            y += hh + 12
        while y < h - m - 40:
            rows, cc = int(rng.integers(2, 9)), int(rng.integers(1, 6))
            rh = int(rng.integers(18, 34))
            xs = [m] + sorted(int(v) for v in rng.integers(m + 20, max(m + 21, w - m - 10), cc - 1)) + [w - m]
            if y + rows * rh > h - m:
                break
            for r in range(rows):
                for c in range(len(xs) - 1):
                    if rng.random() < 0.9:
                        d.rectangle([xs[c], y, xs[c + 1], y + rh], outline=ink)
                    if rng.random() < 0.7:
                        t = _text_line(rng, 12)
                        while d.textlength(t, font=f) > xs[c + 1] - xs[c] - 6 and len(t) > 1:
                            t = t[:-2]
                        d.text((xs[c] + 3, y + 4), t, font=f, fill=ink)
                y += rh
            y += int(rng.integers(8, 40))
    elif kind == "hand":
        ruled = rng.random() < 0.7
        step = int(rng.integers(20, 40))
        rule = tuple(int(v) for v in np.clip(base - rng.integers(30, 120, 3), 0, 255))
        if ruled:
            for y in range(int(m + rng.integers(20, 90)), h, step):
                d.line([0, y, w, y], fill=rule, width=int(rng.integers(1, 3)))
            if rng.random() < 0.5:
                x = int(w * rng.uniform(0.08, 0.2))
                d.line([x, 0, x, h], fill=(210, 90, 100), width=2)
        pen = tuple(int(v) for v in [(25, 30, 110), (20, 20, 25), (60, 60, 65), (150, 30, 40)][rng.integers(4)])
        y = m + step
        while y < h * rng.uniform(0.4, 1.1) and y < h - 5:
            x = m + int(rng.integers(0, 40))
            endx = w - m - rng.integers(0, w // 2)
            while x < endx:
                n = int(rng.integers(8, 34))
                t = np.arange(n)
                px = x + t * rng.uniform(2.0, 3.6)
                py = y + rng.normal(0, step * 0.16, n) - (rng.random(n) < 0.15) * step * 0.45
                d.line([(float(a), float(b)) for a, b in zip(px, py)], fill=pen, width=int(rng.integers(1, 4)), joint="curve")
                x = int(px[-1]) + int(rng.integers(8, 18))
            y += step
    elif kind == "receipt":
        f = _font(rng, rng.integers(14, 26))
        y = m
        while y < h - m:
            t = _text_line(rng, int(w / (f.size * 0.6)))[: max(3, int(w / (f.size * 0.62)))]
            if rng.random() < 0.75:
                d.text((m, y), t, font=f, fill=ink)
            y += int(f.size * 1.25)
    elif kind == "flyer":
        for _ in range(int(rng.integers(3, 9))):
            x, y = int(rng.integers(0, w)), int(rng.integers(0, h))
            c = tuple(int(v) for v in rng.integers(20, 255, 3))
            box = [x, y, x + int(rng.integers(30, w)), y + int(rng.integers(20, h // 2))]
            (d.rectangle if rng.random() < .7 else d.ellipse)(box, fill=c)
        for _ in range(int(rng.integers(3, 10))):
            f = _font(rng, rng.integers(16, 80))
            d.text((int(rng.integers(0, w // 2)), int(rng.integers(0, h))), _text_line(rng, 14)[:24], font=f, fill=tuple(int(v) for v in rng.integers(0, 256, 3)))
    elif kind == "graph":
        s = int(rng.integers(9, 26))
        c = tuple(int(v) for v in np.clip(base - rng.integers(25, 90, 3), 0, 255))
        for x in range(0, w, s):
            d.line([x, 0, x, h], fill=c)
        for y in range(0, h, s):
            d.line([0, y, w, y], fill=c)
        for _ in range(int(rng.integers(1, 5))):
            xs = np.linspace(m, w - m, 60)
            ys = h * rng.uniform(.2, .8) + np.cumsum(rng.normal(0, 9, 60))
            d.line([(float(a), float(b)) for a, b in zip(xs, ys)], fill=(30, 40, 140), width=3)
    elif kind == "photo":
        a = np.asarray(img).copy()
        ph = cv2.resize(rng.integers(0, 256, (6, 5, 3)).astype(np.uint8), (w - 2 * m, h // 2), interpolation=cv2.INTER_CUBIC)
        a[m:m + h // 2, m:w - m] = ph
        img = Image.fromarray(a)
        d = ImageDraw.Draw(img)
        f = _font(rng, 14)
        for y in range(m + h // 2 + 14, h - m, 20):
            d.text((m, y), _text_line(rng, 60)[: int(w / 9)], font=f, fill=ink)
    a = np.asarray(img).copy()
    if rng.random() < 0.12:   # punched holes or a dark binding edge
        x = int(w * 0.04) + 4
        for y in np.linspace(h * .1, h * .9, int(rng.choice([2, 4, 12]))):
            cv2.circle(a, (x, int(y)), 6, tuple(int(v) for v in rng.integers(20, 90, 3)), -1, cv2.LINE_AA)
    if rng.random() < 0.10:   # frame printed close to the edge
        k = int(rng.integers(8, 30))
        cv2.rectangle(a, (k, k), (w - k, h - k), ink, int(rng.integers(1, 5)))
    return a


# --- backgrounds -----------------------------------------------------------

def _noise(rng, h, w, cell):
    gh, gw = max(2, int(h / cell[1]) + 2), max(2, int(w / cell[0]) + 2)
    return cv2.resize(rng.random((gh, gw)).astype(np.float32), (w, h), interpolation=cv2.INTER_CUBIC)


def _colour(rng):
    if rng.random() < 0.35:   # neutral greys, white and black desks
        v = rng.choice([rng.uniform(8, 60), rng.uniform(60, 180), rng.uniform(180, 252)])
        return np.clip(v + rng.normal(0, 6, 3), 0, 255)
    if rng.random() < 0.5:    # wood and earth
        t = rng.uniform(0.15, 1.0)
        return np.clip(np.array([205, 155, 105]) * t + rng.normal(0, 14, 3), 0, 255)
    return rng.uniform(0, 255, 3)


def procedural_background(rng, h, w):
    kind = rng.choice(["plain", "wood", "cloth", "tiles", "stone", "check", "carpet", "stripes"], p=[.16, .26, .16, .12, .1, .06, .08, .06])
    c1, c2 = _colour(rng), _colour(rng)
    if kind == "plain":
        t = _noise(rng, h, w, (w / 2, h / 2))
        amp = rng.uniform(0, 25)
        img = c1 + (t[..., None] - .5) * amp
    elif kind == "wood":
        warp = _noise(rng, h, w, (w / 3, h / 3)) * rng.uniform(2, 14)
        y = np.arange(h, dtype=np.float32)[:, None] / h * rng.uniform(6, 40) + warp
        g = 0.5 + 0.5 * np.sin(2 * np.pi * y)
        g = 0.6 * g + 0.4 * _noise(rng, h, w, (w / 3, 2.5))
        k = rng.uniform(0.08, 0.45)
        img = c1 * (1 - k * g[..., None])
        if rng.random() < 0.5:
            n = int(rng.integers(2, 7))
            for i in range(1, n):
                cv2.line(img_ := np.ascontiguousarray(img), (0, int(h * i / n)), (w, int(h * i / n)), tuple(float(v) for v in c1 * .35), int(rng.integers(1, 4)))
                img = img_
    elif kind == "cloth":
        yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
        p = rng.uniform(3, 9)
        g = .5 + .25 * np.sin(2 * np.pi * xx / p) + .25 * np.sin(2 * np.pi * yy / p)
        folds = _noise(rng, h, w, (w / rng.uniform(2, 6), h / rng.uniform(2, 6)))
        img = c1 * (1 - rng.uniform(.02, .3) * g[..., None]) * (0.6 + 0.7 * folds[..., None])
    elif kind == "tiles":
        img = np.ones((h, w, 3), np.float32) * c1
        s = int(rng.uniform(w * .12, w * .6))
        sy = int(s * rng.choice([1, 1, .5, 2]))
        for y in range(-int(rng.integers(0, sy + 1)), h, sy):
            for x in range(-int(rng.integers(0, s + 1)), w, s):
                img[max(0, y):max(0, y + sy), max(0, x):max(0, x + s)] += rng.normal(0, 7)
                cv2.rectangle(img, (x, y), (x + s, y + sy), tuple(float(v) for v in c1 * rng.uniform(.5, .8)), int(rng.integers(1, 5)))
        img += (_noise(rng, h, w, (18, 18))[..., None] - .5) * rng.uniform(0, 40)
    elif kind == "stone":
        g = sum(_noise(rng, h, w, (s, s)) * a for s, a in ((60, .5), (20, .3), (5, .2)))
        img = c1 + (c2 - c1) * g[..., None] * rng.uniform(.1, .6)
    elif kind == "check":
        s = int(rng.uniform(10, 60))
        yy, xx = np.mgrid[0:h, 0:w]
        g = ((xx // s) % 2) * .5 + ((yy // s) % 2) * .5
        img = c1 + (c2 - c1) * g[..., None]
    elif kind == "stripes":
        s = rng.uniform(6, 50)
        xx = np.arange(w, dtype=np.float32)[None, :].repeat(h, 0)
        img = c1 + (c2 - c1) * ((xx // s) % 2)[..., None] * rng.uniform(.2, 1)
    else:
        img = c1 + rng.normal(0, rng.uniform(8, 40), (h, w, 1)) + (_noise(rng, h, w, (30, 30))[..., None] - .5) * 40
    img = np.asarray(img, np.float32) + rng.normal(0, rng.uniform(0, 6), (h, w, 1))
    return np.clip(img, 0, 255).astype(np.uint8)


_pictures, _sheets = {}, {}    # filled by preload(), read by every worker


def preload(folder):
    """Reads all pictures once. Called before the workers start, so they share one copy in memory."""
    b, r = Backgrounds(folder), RealSheets(folder)
    for f in b.files + b.rooms:
        b.load(f)
    for f in r.files:
        r.load(f)


class Backgrounds:
    """Photos from a folder (CC0 only, see README) mixed with procedural ones.

    FOLDER/textures holds table tops, floors and cloth; FOLDER/scenes holds rooms."""

    def __init__(self, folder=None):
        find = lambda d: sorted(glob.glob(os.path.join(folder, d, "**", "*.jpg"), recursive=True)) if folder else []
        self.files, self.rooms = find("textures"), find("scenes")
        self.cache = _pictures

    def _photo(self, rng, files):
        return self.load(files[rng.integers(len(files))])

    def load(self, f):
        im = self.cache.get(f)
        if im is None:
            im = cv2.cvtColor(cv2.imread(f), cv2.COLOR_BGR2RGB)
            if len(self.cache) < 1500:
                self.cache[f] = im
        return im

    def patch(self, rng, h, w):
        if self.files and rng.random() < 0.75:
            im = self._photo(rng, self.files)
            ih, iw = im.shape[:2]
            s = rng.uniform(0.35, 1.0)
            ch = int(min(ih, iw * h / w) * s)
            cw = int(ch * w / h)
            y, x = int(rng.integers(0, ih - ch + 1)), int(rng.integers(0, iw - cw + 1))
            p = im[y:y + ch, x:x + cw]
            if rng.random() < .5:
                p = p[:, ::-1]
            if rng.random() < .3:
                p = p[::-1]
            p = cv2.resize(p, (w, h), interpolation=cv2.INTER_AREA if cw > w else cv2.INTER_LINEAR)
            if rng.random() < .3:
                p = np.clip(p * rng.uniform(.4, 1.5, 3), 0, 255).astype(np.uint8)
            return p
        return procedural_background(rng, h, w)

    def room(self, rng, h, w):
        """A room, often out of focus behind the page."""
        im = self._photo(rng, self.rooms)
        ih, iw = im.shape[:2]
        s = rng.uniform(.4, 1)
        ch = int(min(ih, iw * h / w) * s)
        cw = int(ch * w / h)
        y, x = int(rng.integers(0, ih - ch + 1)), int(rng.integers(0, iw - cw + 1))
        p = cv2.resize(im[y:y + ch, x:x + cw], (w, h), interpolation=cv2.INTER_AREA if cw > w else cv2.INTER_LINEAR)
        if rng.random() < .5:
            p = p[:, ::-1]
        if rng.random() < .4:
            p = cv2.GaussianBlur(p, (0, 0), rng.uniform(1, 7))
        return p

    def surface(self, rng, h, w, rooms=.2):
        """A table seen at an angle, or a room."""
        if self.rooms and rng.random() < rooms:
            return self.room(rng, h, w)
        p = self.patch(rng, h, w)
        if rng.random() < .7:
            k = rng.uniform(-.35, .35, (4, 2)) * [w, h] * .5
            src = np.float32([[0, 0], [w, 0], [w, h], [0, h]])
            c = src.mean(0)
            ang = rng.uniform(0, 2 * np.pi)
            R = np.array([[np.cos(ang), -np.sin(ang)], [np.sin(ang), np.cos(ang)]])
            dst = ((src - c) @ R * rng.uniform(1.6, 3.0) + c + k).astype(np.float32)
            p = cv2.warpPerspective(p, cv2.getPerspectiveTransform(src, dst), (w, h), borderMode=cv2.BORDER_REFLECT, flags=cv2.INTER_LINEAR)
        return p


# --- geometry --------------------------------------------------------------

def bend_sheet(rng, aspect, strength, crumpled=0):
    """Mesh of a sheet (width 2, height 2 * aspect) bent in 3D. Bends keep lengths along the bend direction.
    crumpled is the share of sheets that were squeezed and smoothed out again."""
    u, v = np.meshgrid(np.linspace(-1, 1, GW), np.linspace(-aspect, aspect, GH))
    P = np.stack([u, v, np.zeros_like(u)], -1)

    def roll(P, ang, kappa):
        """Bends along direction ang; kappa(s) is curvature along it."""
        c, s = np.cos(ang), np.sin(ang)
        t = P[..., 0] * c + P[..., 1] * s
        n = -P[..., 0] * s + P[..., 1] * c
        ss = np.linspace(-2.6 * aspect, 2.6 * aspect, 1201)
        th = np.cumsum(kappa(ss)) * (ss[1] - ss[0])
        th -= np.interp(0, ss, th)
        x = np.cumsum(np.cos(th)) * (ss[1] - ss[0])
        z = np.cumsum(np.sin(th)) * (ss[1] - ss[0])
        x -= np.interp(0, ss, x)
        z -= np.interp(0, ss, z)
        tt, zz = np.interp(t, ss, x), np.interp(t, ss, z)
        thp = np.interp(t, ss, th)
        zz = zz + P[..., 2] * np.cos(thp)
        tt = tt - P[..., 2] * np.sin(thp)
        return np.stack([tt * c - n * s, tt * s + n * c, zz], -1)

    if strength <= 0:
        return P
    mode = rng.random()
    axis = rng.choice([0, np.pi / 2]) + rng.normal(0, .12 if rng.random() < .7 else .6)
    if mode < 0.55:          # smooth curl, one to three bumps
        n = int(rng.integers(1, 4))
        cen, wid = rng.uniform(-aspect, aspect, n), rng.uniform(.3, 1.6, n)
        amp = rng.normal(0, 1, n) * strength
        P = roll(P, axis, lambda s: sum(a * np.exp(-((s - c) / b) ** 2) for a, c, b in zip(amp, cen, wid)))
    elif mode < 0.8:         # creases: a sheet that was folded in half, thirds or quarters
        n = int(rng.integers(1, 4))
        cen = np.linspace(-aspect, aspect, n + 2)[1:-1] + rng.normal(0, .05, n)
        amp = rng.normal(0, .5, n) * strength + rng.choice([-1, 1]) * np.where(np.arange(n) % 2, 1, -1) * .25 * strength
        w = rng.uniform(.03, .12)
        ax = np.pi / 2 if rng.random() < .7 else 0
        P = roll(P, ax + rng.normal(0, .03), lambda s: sum(a / (w * 1.77) * np.exp(-((s - c) / w) ** 2) for a, c in zip(amp, cen)))
        if rng.random() < .5:
            a, c0, b = rng.normal(0, .5) * strength, rng.uniform(-1, 1), rng.uniform(.5, 1.5)
            P = roll(P, ax + np.pi / 2, lambda s: a * np.exp(-((s - c0) / b) ** 2))
    else:                    # open book: falls into the spine
        a = rng.uniform(.3, 1.2) * strength
        w = rng.uniform(.12, .35)
        off = rng.uniform(.15, .6)
        P = roll(P, 0, lambda s: a / w * (-np.exp(-(s / w) ** 2) + .5 * np.exp(-((s - off) / w) ** 2) + .5 * np.exp(-((s + off) / w) ** 2)))
    if rng.random() < .3:    # a lifted corner
        sx, sy = rng.choice([-1, 1]), rng.choice([-1, 1])
        ang = np.arctan2(sy * aspect, sx)
        r = np.hypot(1, aspect)
        at, k = r * rng.uniform(.6, .92), rng.uniform(.3, 2.2) * strength
        P = roll(P, ang, lambda s: k * (s > at))
    if rng.random() < .35:   # crumple
        P[..., 2] += (cv2.resize(rng.normal(0, 1, (6, 5)).astype(np.float32), (GW, GH), interpolation=cv2.INTER_CUBIC)) * .02 * strength
    if rng.random() < crumpled:
        a = rng.uniform(.3, 1)
        for cells, up, along in ((5, .05, .012), (11, .018, .005)):
            size = (max(3, int(cells * aspect)), cells)
            for axis, most in ((2, up), (0, along), (1, along)):
                n = cv2.resize(rng.normal(0, 1, size).astype(np.float32), (GW, GH), interpolation=cv2.INTER_CUBIC if axis == 2 and cells < 9 else cv2.INTER_LINEAR)
                P[..., axis] += n * most * a
    return P


def camera(rng, P, aspect, w, h, cover, close=False):
    """Projects the sheet. Returns pixel x, y and depth. A close photo is taken from above and upright."""
    tilt = min(abs(rng.normal(0, 11 if close else 22)), 58) * np.pi / 180
    ta = rng.uniform(0, 2 * np.pi)
    ax = np.array([np.cos(ta), np.sin(ta), 0])
    K = np.array([[0, -ax[2], ax[1]], [ax[2], 0, -ax[0]], [-ax[1], ax[0], 0]])
    R = np.eye(3) + np.sin(tilt) * K + (1 - np.cos(tilt)) * K @ K
    r = rng.random()
    roll = rng.normal(0, 7) if r < .6 else (rng.normal(0, 7) + 90 * rng.integers(1, 4) if r < .82 else rng.uniform(0, 360))
    if close:
        roll = rng.normal(0, 4) + (180 if r < .2 else 0)
    roll = np.deg2rad(roll)
    Z = np.array([[np.cos(roll), -np.sin(roll), 0], [np.sin(roll), np.cos(roll), 0], [0, 0, 1]])
    Q = P @ (Z @ R).T
    f = rng.uniform(.75, 1.35) * h     # phone lenses, portrait
    ext = np.ptp(Q[..., :2].reshape(-1, 2), axis=0)
    dist = f * max(ext[0] / w, ext[1] / h) / cover
    z = Q[..., 2] + dist
    if z.min() < dist * .2:
        return None
    x = f * Q[..., 0] / z
    y = f * Q[..., 1] / z
    lo, hi = np.array([x.min(), y.min()]), np.array([x.max(), y.max()])
    slack = np.array([w, h]) - (hi - lo)
    jitter = rng.uniform(-.5, .5, 2) if rng.random() < .75 else rng.uniform(-.85, .85, 2)
    c = np.array([w, h]) / 2 + jitter * np.abs(slack) * .95 - (lo + hi) / 2
    return np.stack([x + c[0], y + c[1], z], -1), Q


def _normals(Q):
    du = np.gradient(Q, axis=1)
    dv = np.gradient(Q, axis=0)
    n = np.cross(du, dv)
    n /= np.linalg.norm(n, axis=-1, keepdims=True) + 1e-9
    return n * np.sign(n[..., 2:3].mean() or 1)


def _soft(rng, m, s):
    return cv2.GaussianBlur(m, (0, 0), max(.3, s))


SKIN = np.array([[255, 219, 196], [241, 194, 160], [224, 172, 135], [198, 134, 95], [164, 108, 74], [141, 85, 54], [110, 66, 42], [82, 50, 34]], np.float32)


def draw_fingers(rng, img, sides, w, h):
    """Fingers or a thumb coming from the frame edge over a side of the page."""
    out = img
    hand = np.zeros((h, w), np.float32)
    tone = SKIN[rng.integers(len(SKIN))] * rng.uniform(.75, 1.1)
    side = sides[rng.integers(4)]
    n = int(rng.choice([1, 1, 2, 3, 4], p=[.45, .2, .12, .13, .1]))
    k0 = int(rng.integers(4, 29))
    # A finger is 14 to 22 mm wide: 7 to 10% of an A4 sheet's width, far more of a card's.
    lens = [np.linalg.norm(np.diff(s, axis=0), axis=1).sum() for s in sides]
    short = min(lens[0] + lens[2], lens[1] + lens[3]) / 2
    width = float(np.clip(short * (rng.uniform(.033, .055) if rng.random() < .6 else rng.uniform(.055, .16)), .02 * w, .11 * w))
    centre = np.array([w / 2, h / 2])
    base = side[k0]
    outward = base - centre
    outward = outward / (np.linalg.norm(outward) + 1e-6)
    tang = np.array([-outward[1], outward[0]])
    palm = rng.random() < .5
    for i in range(-1 if palm else 0, n):     # the hand itself lies behind the fingers
        tip = base + tang * (i - (n - 1) / 2) * width * 2.05 - outward * rng.uniform(.4, 3.2) * width
        d = outward + tang * rng.normal(0, .25)
        far = tip + d * max(w, h) * 1.3
        m = np.zeros((h, w), np.float32)
        mid = tip + d * width * 3.5 + tang * rng.normal(0, .5) * width
        if i < 0:
            back = rng.uniform(1.6, 1.9) * max(2, n) / 2 * width
            start = base + outward * rng.uniform(4, 8) * width + back * outward + tang * rng.normal(0, .5) * width
            parts = ((start, start + d * max(w, h), max(back, 1.8 * width)),)
        else:
            parts = ((tip, mid, width), (mid, far, width * 1.15))
        for a, b, r in parts:
            cv2.line(m, tuple(int(v) for v in a), tuple(int(v) for v in b), 1.0, max(2, int(2 * r)), cv2.LINE_AA)
        sh = _soft(rng, m, width * .5)
        sh = np.roll(sh, (int(rng.integers(-3, 6)), int(rng.integers(-4, 5))), (0, 1))
        out = out * (1 - .45 * np.clip(sh - m, 0, 1)[..., None])
        soft = _soft(rng, m, width * .45)
        shade = (.55 + .5 * soft)[..., None]
        col = tone * shade
        if i >= 0 and rng.random() < .7:   # nail
            nm = np.zeros((h, w), np.float32)
            c = tip + d * width * .25
            cv2.ellipse(nm, (int(c[0]), int(c[1])), (max(1, int(width * .75)), max(1, int(width * .5))), float(np.degrees(np.arctan2(d[1], d[0]))), 0, 360, 1.0, -1, cv2.LINE_AA)
            col = col * (1 - .35 * nm[..., None]) + np.array([245, 205, 195]) * .35 * nm[..., None] * shade
        m = _soft(rng, m, .7)
        hand = np.maximum(hand, m)
        out = out * (1 - m[..., None]) + col * m[..., None]
    return out, hand


def draw_clutter(rng, bg, h, w, tex, back, sheets=True, page=None):
    """Books, pens, phones, other sheets lying around or under the page.

    sheets=False keeps things small and unlike paper, for scenes without a page.
    page is the outline of the main sheet: other sheets stay clearly smaller or lie under it."""
    img = bg.astype(np.float32)
    for _ in range(int(rng.choice([0, 1, 2, 3, 5], p=[.42, .24, .16, .1, .08]))):
        c = rng.uniform([0, 0], [w, h])
        a, b = (rng.uniform(.05, .5) * w, rng.uniform(.05, .6) * h) if sheets else (rng.uniform(.04, .3) * w, rng.uniform(.04, .3) * h)
        ang = rng.uniform(0, 180)
        if page is not None:
            under = cv2.pointPolygonTest(page, (float(c[0]), float(c[1])), False) > 0
            lim = cv2.contourArea(page) * (1.2 if under else .45)
            if a * b > lim:
                k = np.sqrt(lim / (a * b))
                a, b = a * k, b * k
        box = cv2.boxPoints(((float(c[0]), float(c[1])), (float(a), float(b)), float(ang))).astype(np.float32)
        kind = rng.random() if sheets else rng.uniform(.3, 1)
        m = np.zeros((h, w), np.float32)
        cv2.fillConvexPoly(m, box.astype(np.int32), 1.0, cv2.LINE_AA)
        sh = np.roll(_soft(rng, m, rng.uniform(1, 9)), (int(rng.integers(0, 8)), int(rng.integers(-6, 7))), (0, 1))
        img *= (1 - rng.uniform(.1, .6) * sh)[..., None]
        if kind < .3:
            t = tex(rng)
            src = np.float32([[0, 0], [t.shape[1], 0], [t.shape[1], t.shape[0]], [0, t.shape[0]]])
            ob = cv2.warpPerspective(t, cv2.getPerspectiveTransform(src, box), (w, h), flags=cv2.INTER_AREA).astype(np.float32) * rng.uniform(.5, 1)
        elif kind < .7:
            ob = np.ones((h, w, 3), np.float32) * (_colour(rng) if sheets else _colour(rng) * rng.uniform(.1, .7))
            if rng.random() < .5:
                cv2.polylines(ob, [((box - c) * .85 + c).astype(np.int32)], True, tuple(float(v) for v in _colour(rng)), 2, cv2.LINE_AA)
        else:
            ob = back.patch(rng, h, w).astype(np.float32)
        img = img * (1 - m[..., None]) + ob * m[..., None]
    if rng.random() < .15:       # pens and cables
        p = rng.uniform([0, 0], [w, h], (4, 2))
        cv2.polylines(img, [p[:2].astype(np.int32)], False, tuple(float(v) for v in _colour(rng)), int(rng.integers(2, 12)), cv2.LINE_AA)
    return img


def draw_desk(rng, img, h, w, back):
    """A desk or tray whose edges and rounded corners are in view: a large, plain, often pale
    shape with straight sides that is not the page."""
    n = 256
    half = rng.uniform(.42, 1.0, 2) * [w, h * rng.uniform(.6, 1)]
    ang = rng.normal(0, .22) + (np.pi / 2 if rng.random() < .3 else 0)
    R = np.array([[np.cos(ang), np.sin(ang)], [-np.sin(ang), np.cos(ang)]])
    far = rng.uniform(.55, 1)     # the far edge looks shorter
    q = np.array([[-far, -1], [far, -1], [1, 1], [-1, 1]]) * half
    q = (q @ R + [w / 2, h / 2] + rng.normal(0, .16, 2) * [w, h]).astype(np.float32)
    H_ = cv2.getPerspectiveTransform(np.float32([[0, 0], [n, 0], [n, n], [0, n]]), q)
    m = np.zeros((n, n), np.float32)
    k = int(rng.choice([1, 6, 16, 36, 60]))
    cv2.rectangle(m, (k, 0), (n - 1 - k, n - 1), 1.0, -1)
    cv2.rectangle(m, (0, k), (n - 1, n - 1 - k), 1.0, -1)
    for x in (k, n - 1 - k):
        for y in (k, n - 1 - k):
            cv2.circle(m, (x, y), k, 1.0, -1, cv2.LINE_AA)
    m = np.clip(cv2.warpPerspective(m, H_, (w, h), flags=cv2.INTER_LINEAR), 0, 1)
    img = img.astype(np.float32) * rng.uniform(.25, 1)
    img = img * (1 - rng.uniform(.1, .7) * _soft(rng, m, rng.uniform(4, 30)))[..., None]
    t = int(rng.integers(0, 16))
    if t:                         # its thickness
        band = np.maximum.reduce([np.roll(m, i, 0) for i in range(0, t + 1, 2)] + [m])
        img = img * (1 - band[..., None]) + _colour(rng) * rng.uniform(.3, 1) * band[..., None]
    c = rng.random()
    if c < .6:
        top = np.ones((h, w, 3), np.float32) * (rng.uniform(170, 252) + rng.normal(0, 7, 3))
        top += (_noise(rng, h, w, (rng.uniform(2, 60), rng.uniform(2, 60)))[..., None] - .5) * rng.uniform(0, 14)
    elif c < .85:
        top = back.patch(rng, h, w).astype(np.float32)
    else:
        top = np.ones((h, w, 3), np.float32) * _colour(rng)
    return img * (1 - m[..., None]) + top * m[..., None]


def draw_under(rng, img, h, w, tex, page):
    """Other sheets that stick out from under the page."""
    (cx, cy), (a, b), ang = cv2.minAreaRect(page)
    for _ in range(int(rng.integers(1, 5))):
        k = rng.uniform(.75, 1.1)
        c = np.array([cx, cy]) + rng.normal(0, .28, 2) * [a, b]
        box = cv2.boxPoints(((float(c[0]), float(c[1])), (float(a * k), float(b * k)), float(ang + rng.normal(0, 14)))).astype(np.float32)
        m = np.zeros((h, w), np.float32)
        cv2.fillConvexPoly(m, box.astype(np.int32), 1.0, cv2.LINE_AA)
        img = img * (1 - rng.uniform(.1, .5) * _soft(rng, m, rng.uniform(1, 6)))[..., None]
        t = tex(rng)
        if (t.shape[0] > t.shape[1]) != (b > a):
            t = t.transpose(1, 0, 2)
        src = np.float32([[0, 0], [t.shape[1], 0], [t.shape[1], t.shape[0]], [0, t.shape[0]]])
        ob = cv2.warpPerspective(t, cv2.getPerspectiveTransform(src, box), (w, h), flags=cv2.INTER_AREA, borderMode=cv2.BORDER_REPLICATE).astype(np.float32)
        img = img * (1 - m[..., None]) + ob * rng.uniform(.7, 1) * m[..., None]
    return img


def draw_dark(rng, img, h, w, page):
    """A dark table, wood or polished, in soft light: it gets lighter next to the page or away
    from it, glows where a lamp or window shines on it, and sometimes mirrors the page."""
    grain = img.mean(-1, keepdims=True)
    grain = grain / (cv2.GaussianBlur(grain, (0, 0), 12)[..., None] + 8)
    tone = np.array([1, rng.uniform(.5, .85), rng.uniform(.4, .85)]) if rng.random() < .7 else np.ones(3) + rng.normal(0, .06, 3)
    if rng.random() < .3:
        out = img * rng.uniform(.12, .5)
    else:
        out = tone * rng.uniform(12, 75) * (1 + (np.clip(grain, 0, 2) - 1) * rng.uniform(.1, 1))
    out = out * (rng.uniform(.3, 1) + _noise(rng, h, w, (w / 2, h / 2)) * rng.uniform(.2, 1.4))[..., None]
    glow = np.zeros((h, w), np.float32)
    for _ in range(int(rng.integers(0, 4))):
        # Often right next to the page, where a glow is easily taken for more paper.
        c = page[rng.integers(len(page))] + rng.normal(0, .12, 2) * [w, h] if rng.random() < .7 else rng.uniform([0, 0], [w, h])
        m = np.zeros((h, w), np.float32)
        a = rng.uniform(.03, .5, 2) * [w, h]
        cv2.ellipse(m, ((float(c[0]), float(c[1])), (float(a[0]), float(a[1])), float(rng.uniform(0, 180))), 1.0, -1, cv2.LINE_AA)
        glow = np.maximum(glow, _soft(rng, m, rng.uniform(5, 45)) * rng.choice([rng.uniform(8, 50), rng.uniform(20, 170)]))
    if rng.random() < .3:
        m = np.zeros((h, w), np.float32)
        d = rng.normal(0, 1, 2)
        d = d / (np.linalg.norm(d) + 1e-6) * rng.uniform(.01, .06) * w
        cv2.fillPoly(m, [np.round(page + d).astype(np.int32)], 1.0, cv2.LINE_AA)
        glow = np.maximum(glow, _soft(rng, m, rng.uniform(2, 9)) * rng.uniform(10, 60))
    return out + glow[..., None] * (tone if rng.random() < .5 else rng.uniform(.8, 1.05, 3))


def draw_rim(rng, img, h, w, page, back):
    """The table ends close to the page and something else begins, often brighter and in line with
    the page. The strip of table in between is easily taken for a dark part of the page."""
    c = [page[i] for i in (0, GW - 1, GW + GH - 2, 2 * GW + GH - 3)]
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    first = int(rng.integers(4))
    for i in range(1 if rng.random() < .7 else 2):
        a, b = c[(first + i) % 4], c[(first + i + 1) % 4]
        ang = np.arctan2(*(b - a)[::-1]) + rng.normal(0, .05 if rng.random() < .7 else .25)
        n = np.array([-np.sin(ang), np.cos(ang)])
        n = n * (np.sign(n @ (a + b - 2 * page.mean(0))) or 1)
        reach = float((page @ n).max())
        room = float(max(q @ n for q in np.array([[0, 0], [w, 0], [w, h], [0, h]], float))) - reach
        if room < .03 * w:
            continue
        d = xx * n[0] + yy * n[1] - reach - rng.uniform(.1, .95) * min(room, .4 * w)
        if rng.random() < .6:
            far = np.ones((h, w, 3), np.float32) * _colour(rng) * rng.uniform(.4, 1.3) + (_noise(rng, h, w, (rng.uniform(4, 60), rng.uniform(4, 60)))[..., None] - .5) * rng.uniform(0, 40)
        else:
            far = back.patch(rng, h, w).astype(np.float32) * rng.uniform(.4, 1.5)
        s = rng.uniform(.6, 5)
        m = np.clip(d / s + .5, 0, 1)[..., None]
        img = img * (1 - m) + far * m
        if rng.random() < .4:     # the rim itself, lit or in the shade
            img = img + (np.exp(-(d / (s + rng.uniform(.5, 3))) ** 2) * rng.uniform(-50, 70))[..., None]
    return np.clip(img, 0, 255)


def dark_sides(t):
    """How much of each side of a printed page is dark: top, right, bottom, left."""
    g = t.mean(-1)
    k = max(3, int(min(g.shape) * .04))
    low = min(140, np.percentile(g, 90) * .7)
    return [float((s < low).mean()) for s in (g[:k], g[:, -k:], g[-k:], g[:, :k])]


def _lay(rng, img, h, w, line, r, col, shine):
    """Something long and thin of radius [r] along a line, with its shadow and a glint on it."""
    q = np.round(line * 16).astype(np.int32)
    m, hi = np.zeros((h, w), np.float32), np.zeros((h, w), np.float32)
    cv2.polylines(m, [q], False, 1.0, max(1, int(2 * r)), cv2.LINE_AA, 4)
    cv2.polylines(hi, [q - int(6 * r)], False, 1.0, max(1, int(r * .7)), cv2.LINE_AA, 4)
    sh = np.roll(_soft(rng, m, r * .8), (int(r), int(rng.integers(-3, 4))), (0, 1))
    img = img * (1 - rng.uniform(.1, .5) * sh)[..., None]
    return img * (1 - m[..., None]) + (col + hi[..., None] * shine) * m[..., None]


def draw_over(rng, img, h, w, most=3):
    """Cables, pens and rulers lying over the page."""
    for _ in range(int(rng.integers(1, most + 1))):
        a, b = rng.uniform([0, 0], [w, h], (2, 2))
        r = rng.uniform(1.2, 5.5)
        if rng.random() < .6:     # cable
            pts = np.stack([a, *(rng.uniform([-.1 * w, -.1 * h], [1.1 * w, 1.1 * h], (3, 2))), b])
            t = np.linspace(0, 1, 60)[:, None]
            c = [1, 4, 6, 4, 1]
            line = sum(c[i] * t ** i * (1 - t) ** (4 - i) * pts[i] for i in range(5))
        else:                     # pen
            r *= 1.5
            line = np.stack([a, a + (b - a) / (np.linalg.norm(b - a) + 1e-6) * rng.uniform(.2, .5) * w])
        col = _colour(rng) * rng.uniform(.1, 1) if rng.random() < .5 else np.ones(3) * rng.choice([12, 30, 60, 225, 245])
        img = _lay(rng, img, h, w, line, r, col, rng.uniform(0, 90))
    return img


def draw_across(rng, img, h, w, page):
    """What hides the outline best: pens over the page's edge, or a cable right across it or along a side."""
    if rng.random() < .35:
        for _ in range(int(rng.integers(1, 4))):
            c = page[rng.integers(len(page))] + rng.normal(0, .03, 2) * w
            d = page.mean(0) - c if rng.random() < .5 else rng.normal(0, 1, 2)
            a = np.arctan2(d[1], d[0]) + rng.normal(0, .6)
            half = np.array([np.cos(a), np.sin(a)]) * rng.uniform(.06, .3) * w
            img = _lay(rng, img, h, w, np.stack([c - half, c + half]), rng.uniform(1.5, 6), _colour(rng) * rng.uniform(.1, 1.1), rng.uniform(0, 110))
        return img
    i = int(rng.integers(len(page)))
    j = (i + int(rng.integers(len(page) // 6, len(page) // 2 + 1))) % len(page)
    a, b = page[i], page[j]
    d = (b - a) / (np.linalg.norm(b - a) + 1e-6)
    t = np.linspace(-.6, 1.6, 70)[:, None]
    sway = np.sin(t * rng.uniform(1, 7) + rng.uniform(0, 6)) * rng.uniform(0, .06) * w
    line = a + (b - a) * t + np.array([-d[1], d[0]]) * (sway + rng.normal(0, .03) * w)
    col = _colour(rng) * rng.uniform(.1, 1) if rng.random() < .3 else np.ones(3) * rng.choice([10, 20, 35, 60, 230])
    return _lay(rng, img, h, w, line, rng.uniform(1.5, 6.5), col, rng.uniform(0, 60) if rng.random() < .5 else 0)


def draw_window(rng, img, h, w, bars):
    """A blown-out window or a lit screen: bright and straight-edged, but not a page."""
    c = rng.uniform([0, 0], [w, h])
    a, b = rng.uniform(.15, .8) * w, rng.uniform(.15, .7) * h
    box = cv2.boxPoints(((float(c[0]), float(c[1])), (float(a), float(b)), float(rng.normal(0, 6)))).astype(np.float32)
    m = np.zeros((h, w), np.float32)
    cv2.fillConvexPoly(m, box.astype(np.int32), 1.0, cv2.LINE_AA)
    if bars:
        t = int(rng.integers(3, 14))
        cuts = [(.5, 0), (.5, 1)] if rng.random() < .5 else [(rng.uniform(.25, .75), int(rng.integers(0, 2)))]
        for f, d in cuts:
            p, q = (box[0] + (box[1] - box[0]) * f, box[3] + (box[2] - box[3]) * f) if d else (box[0] + (box[3] - box[0]) * f, box[1] + (box[2] - box[1]) * f)
            cv2.line(m, tuple(int(v) for v in p), tuple(int(v) for v in q), 0.0, t, cv2.LINE_AA)
    glow = _soft(rng, m, rng.uniform(4, 25)) * rng.uniform(0, 90)
    col = np.array([255, 255, 255]) * rng.uniform(.8, 1.25) + rng.normal(0, 12, 3)
    m = cv2.GaussianBlur(m, (0, 0), rng.uniform(.6, 2.5))[..., None]
    return img * (1 - m) + col * m + glow[..., None]


def light(rng, h, w):
    """Multiplicative lighting for the whole photo: gradient, lamp falloff, soft shadow of a phone or hand."""
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    a = rng.uniform(0, 2 * np.pi)
    g = (np.cos(a) * (xx / w - .5) + np.sin(a) * (yy / h - .5))
    L = 1 + g * rng.uniform(0, .7)
    if rng.random() < .3:
        c = rng.uniform(-.2, 1.2, 2)
        d = np.hypot(xx / w - c[0], (yy / h - c[1]) * h / w)
        L *= 1 / (1 + (d * rng.uniform(.3, 1.4)) ** 2)
    if rng.random() < .4:
        m = np.zeros((h, w), np.float32)
        n = int(rng.integers(3, 7))
        c = rng.uniform([-.1 * w, -.1 * h], [1.1 * w, 1.1 * h])
        an = np.sort(rng.uniform(0, 2 * np.pi, n))
        r = rng.uniform(.2, .9, n) * w
        pts = np.stack([c[0] + r * np.cos(an), c[1] + r * np.sin(an)], -1)
        cv2.fillPoly(m, [pts.astype(np.int32)], 1.0)
        L *= 1 - rng.uniform(.15, .6) * _soft(rng, m, rng.choice([1.2, 4, 14, 30]))
    return L


def degrade(rng, img):
    """What a phone camera does to the picture."""
    x = img / 255.0
    calm = rng.random() < .5      # an ordinary, well exposed photo
    if calm:
        x = np.clip(x, 0, 1) ** rng.uniform(.8, 1.1)
        x = x * np.clip(rng.normal(1, .03, 3), .85, 1.15) * rng.uniform(.85, 1.2)
    else:
        x = np.clip(x, 0, 1) ** rng.uniform(.75, 1.35)
        x = x * np.clip(rng.normal(1, .07, 3), .75, 1.25) * rng.uniform(.45, 1.15) + rng.uniform(-.02, .06)
    if not calm and rng.random() < .3:
        k = rng.uniform(.35, .8)
        x = x * k + (1 - k) * rng.uniform(.2, .7)
    if rng.random() < .07:        # strong light: the paper is washed out and so is a pale table
        x = x * rng.uniform(1.25, 1.9) + rng.uniform(0, .12)
    r = rng.random()
    if r < .25:
        x = cv2.GaussianBlur(x, (0, 0), rng.uniform(.4, 1.5))
    elif r < .4:
        n = int(rng.integers(3, 9))
        k = np.zeros((n, n), np.float32)
        a = rng.uniform(0, np.pi)
        c = (n - 1) / 2
        cv2.line(k, (int(round(c - c * np.cos(a))), int(round(c - c * np.sin(a)))), (int(round(c + c * np.cos(a))), int(round(c + c * np.sin(a)))), 1.0, 1)
        x = cv2.filter2D(x, -1, k / k.sum())
    elif r < .5:
        x = np.clip(x * 1.6 - .6 * cv2.GaussianBlur(x, (0, 0), 1.0), 0, 1)
    if rng.random() < .6:
        x = x + rng.normal(0, rng.uniform(.002, .008 if calm else .04), x.shape[:2] + (1,)) + rng.normal(0, rng.uniform(.001, .004 if calm else .02), x.shape)
    if rng.random() < .08:
        x = np.repeat(x.mean(-1, keepdims=True), 3, -1)
    x = (np.clip(x, 0, 1) * 255).astype(np.uint8)
    if rng.random() < .5:
        x = cv2.imdecode(cv2.imencode(".jpg", x, [cv2.IMWRITE_JPEG_QUALITY, int(rng.integers(25, 95))])[1], 1)
    return x


class RealSheets:
    """Photos of real folded and curved blank sheets (UVDoc, MIT), used for their shape and shading.

    One .npz each: photo (h, w) uint8 brightness, grid (GH, GW, 2) float32 positions of the
    sheet in photo pixels, first row = top edge, first column = left edge."""

    def __init__(self, folder=None):
        self.files = sorted(glob.glob(os.path.join(folder, "sheets", "*.npz"))) if folder else []
        self.cache = _sheets

    def load(self, f):
        if f not in self.cache:
            d = np.load(f)
            self.cache[f] = (d["photo"], d["grid"].astype(np.float64))
        return self.cache[f]

    def pose(self, rng, w, h, cover, close=False):
        photo, grid = self.load(self.files[rng.integers(len(self.files))])
        pts = grid.reshape(-1, 2)
        ring = np.concatenate([grid[0], grid[1:, -1], grid[-1, -2::-1], grid[-2:0:-1, 0]]).astype(np.float32)
        white = np.zeros(photo.shape, np.uint8)
        cv2.fillPoly(white, [ring.astype(np.int32)], 1)
        level = np.percentile(photo[white > 0], 85)
        r = rng.random()
        ang = np.deg2rad(rng.normal(0, 4 if close else 8) if close or r < .6 else rng.uniform(0, 360))
        c0 = (pts.min(0) + pts.max(0)) / 2
        size = np.ptp(pts, axis=0).max()
        R = np.array([[np.cos(ang), -np.sin(ang), 0], [np.sin(ang), np.cos(ang), 0], [0, 0, 1]])
        A = R @ np.array([[1 / size, 0, -c0[0] / size], [0, 1 / size, -c0[1] / size], [0, 0, 1]])
        T = np.array([[1, 0, 0], [0, 1, 0], [rng.normal(0, .1 if close else .22), rng.normal(0, .1 if close else .22), 1]]) @ A     # extra tilt
        q = np.c_[pts, np.ones(len(pts))] @ T.T
        xy = q[:, :2] / q[:, 2:]
        lo, hi = xy.min(0), xy.max(0)
        s = cover / max((hi[0] - lo[0]) / w, (hi[1] - lo[1]) / h)
        slack = np.array([w, h]) - (hi - lo) * s
        c = np.array([w, h]) / 2 + rng.uniform(-.5, .5, 2) * np.abs(slack) * .95 - (lo + hi) / 2 * s
        T = np.array([[s, 0, c[0]], [0, s, c[1]], [0, 0, 1]]) @ T
        shade = cv2.warpPerspective(photo.astype(np.float32) / level, T, (w, h), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)
        X = np.concatenate([xy * s + c, q[:, 2:]], -1).reshape(grid.shape[0], grid.shape[1], 3)
        return X, np.clip(shade, 0, 1.4)


class Generator:
    def __init__(self, seed, textures=None, bank=160):
        rng = np.random.default_rng(seed)
        self.back = Backgrounds(textures)
        self.sheets = RealSheets(textures)
        self.pages = [self.new_page(rng) for _ in range(bank)]
        self.desks = .3       # share of scenes with a desk's edges in view
        self.dark = .2        # share of pages on a dark table
        self.close = .45      # share of pages that fill the photo, as in an ordinary scan
        self.photos = False   # also return the scene at the size it was drawn, for tests

    def with_photo(self, rng, out, img):
        if self.photos:
            sharp = cv2.GaussianBlur(img.astype(np.float32), (0, 0), rng.uniform(.4, 1.2))
            out["photo"] = np.clip(sharp + rng.normal(0, rng.uniform(1, 5), img.shape), 0, 255).astype(np.uint8)
        return out

    def new_page(self, rng):
        t = page_texture(rng)
        h, w = t.shape[:2]
        q = rng.random()
        if q < .06:               # a dark poster with a little light in it
            dark = np.ones((h, w, 3), np.float32) * _colour(rng) * rng.uniform(.03, .5)
            if rng.random() < .5:
                dark = dark * .4 + self.back.patch(rng, h, w).astype(np.float32) * rng.uniform(.1, .5)
            t = np.clip(dark, 0, 255).astype(np.uint8)
            for _ in range(int(rng.integers(1, 6))):
                bh, bw = int(h * rng.uniform(.02, .3)), int(w * rng.uniform(.15, .9))
                y, x = int(rng.integers(0, h - bh)), int(rng.integers(0, w - bw))
                if rng.random() < .4:
                    t[y:y + bh, x:x + bw] = np.clip(_colour(rng) * rng.uniform(.8, 1.4) + 30, 0, 255).astype(np.uint8)
                else:
                    im = Image.fromarray(t)
                    ImageDraw.Draw(im).text((x, y), _text_line(rng, 20), font=_font(rng, int(np.clip(bh, 10, 90))), fill=tuple(int(v) for v in rng.integers(170, 256, 3)))
                    t = np.asarray(im).copy()
        elif q < .13:             # pictures side by side and below each other that leave a column for the text
            t = t.copy()
            x = int(w * rng.uniform(.25, .7))
            left = rng.random() < .5
            a, b = (0, x) if left else (w - x, w)
            gap, y = int(rng.integers(0, 14)), 0 if rng.random() < .6 else int(rng.integers(0, h // 6))
            while y < h - 20:
                bh = int(h * rng.uniform(.15, .7))
                cols = int(rng.integers(1, 3))
                for c in range(cols):
                    p0, p1 = a + (b - a) * c // cols + gap, a + (b - a) * (c + 1) // cols
                    if p1 - p0 > 8:
                        pic = self.back.patch(rng, h, w).astype(np.float32) * rng.uniform(.15, 1) if rng.random() < .8 else np.ones((h, w, 3)) * _colour(rng) * rng.uniform(.05, 1)
                        t[y:min(h, y + bh), p0:p1] = np.clip(pic, 0, 255).astype(np.uint8)[y:min(h, y + bh), p0:p1]
                y += bh + gap
        elif q < .27:             # a picture or a dark area that runs to the edge of the paper
            y0, y1 = (0, h) if rng.random() < .35 else sorted((rng.choice([0, h]), int(h * rng.uniform(.15, .85))))
            x0, x1 = (0, w) if y1 - y0 < h and rng.random() < .75 else sorted((rng.choice([0, w]), int(w * rng.uniform(.2, .8))))
            if rng.random() < .6:
                pic = self.back.patch(rng, h, w).astype(np.float32) * rng.uniform(.3, 1)
            else:
                pic = np.ones((h, w, 3), np.float32) * _colour(rng) * rng.uniform(.1, 1)
            t = t.copy()
            t[y0:y1, x0:x1] = np.clip(pic, 0, 255).astype(np.uint8)[y0:y1, x0:x1]
        return t

    def tex(self, rng):
        if rng.random() < .03:
            self.pages[rng.integers(len(self.pages))] = self.new_page(rng)
        return self.pages[rng.integers(len(self.pages))]

    def scene(self, rng):
        w, h = W * SS, H * SS
        r = rng.random()
        kind = 1 if r < .10 else (2 if r < .14 else 0)
        bg = self.back.surface(rng, h, w, .55 if kind == 1 else .2)
        desk = rng.random() < self.desks
        if desk:
            bg = draw_desk(rng, bg, h, w, self.back)
        sides = np.full((4, 33, 2), np.nan, np.float32)
        empty = np.zeros((H, W), np.uint8)
        hand = None
        if kind == 1:
            img = draw_clutter(rng, bg, h, w, self.tex, self.back, sheets=False)
            if rng.random() < .25:
                img = draw_window(rng, img, h, w, True)
            if rng.random() < .12:
                img = draw_over(rng, img, h, w)
            img = img * light(rng, h, w)[..., None]
            if rng.random() < .2:
                fake = np.stack([np.linspace([0, 0], [w, h], 33)] * 4)
                img, hand = draw_fingers(rng, img, fake, w, h)
            small = cv2.resize(np.clip(img, 0, 255).astype(np.float32), (W, H), interpolation=cv2.INTER_AREA)
            out = dict(image=degrade(rng, small), mask=empty, edge=empty, corner=empty, hand=_small(hand), sides=sides, kind=1)
            return self.with_photo(rng, out, img)
        t = self.tex(rng)
        if rng.random() < .5:
            t = t[:, ::-1]
        if rng.random() < .15:
            t = t.transpose(1, 0, 2)
        aspect = t.shape[0] / t.shape[1]
        strength = 0 if rng.random() < .28 else abs(rng.normal(0, .65)) + .05
        real = None
        close = kind == 0 and rng.random() < self.close
        use_real = kind == 0 and self.sheets.files and 1.1 < aspect < 1.7 and rng.random() < (.45 if close else .3)
        for _ in range(20):
            c = rng.random()
            cover = rng.uniform(1.9, 3.0) if kind == 2 else rng.uniform(*((.18, .27) if c < .03 else (.27, .5) if c < (.4 if desk else .16) else (.5, .98) if c < .82 else (.98, 1.35)))
            if close:
                cover = rng.uniform(.84, 1) if c < .7 else rng.uniform(1, 1.12)
            got = None
            if use_real:
                X, real = self.sheets.pose(rng, w, h, cover, close)
                got = X, None
            else:
                got = camera(rng, bend_sheet(rng, aspect, strength, .35 if close else .08), aspect, w, h, cover, close)
            if got is not None:
                X, Q = got
                ring = np.concatenate([X[0, :, :2], X[1:, -1, :2], X[-1, -2::-1, :2], X[-2:0:-1, 0, :2]]).astype(np.float32)
                area = cv2.contourArea(ring)
                hull = cv2.contourArea(cv2.convexHull(ring))
                if area > (.045 if c >= .03 else .015) * w * h and area > .8 * hull:
                    break
            strength *= .7
        else:
            return self.scene(rng)
        # A dark picture on a part of the page that is out of view looks just like a dark table:
        # nobody could tell where the page ends, so such a page gets another print.
        away = [np.mean((c < 0) | (c > [w, h]), 0).max() for c in (X[0, :, :2], X[:, -1, :2], X[-1, :, :2], X[:, 0, :2])]
        while max(a * b for a, b in zip(dark_sides(t), away)) > .2:
            t = cv2.resize(page_texture(rng), (t.shape[1], t.shape[0]), interpolation=cv2.INTER_AREA)
        img = draw_clutter(rng, bg, h, w, self.tex, self.back, page=ring)
        messy = rng.random() < (.3 if desk else .05)     # a full desk: sheets under the page, cables and pens on it
        if messy:
            img = draw_under(rng, img, h, w, self.tex, ring)
        if rng.random() < .1:
            img = draw_window(rng, img, h, w, rng.random() < .5)
        elif rng.random() < self.dark:
            img = draw_dark(rng, img, h, w, ring)
            if rng.random() < .5:
                img = draw_rim(rng, img, h, w, ring, self.back)
        elif rng.random() < .07:
            img = draw_rim(rng, img, h, w, ring, self.back)
        if real is None:
            N = _normals(Q)
            ldir = np.array([rng.normal(0, .7), rng.normal(0, .7), 1.0])
            ldir /= np.linalg.norm(ldir)
            k = rng.uniform(.3, .95)
            shade = (1 - k) + k * np.clip(np.abs(N @ ldir), 0, 1) / max(ldir[2], .5)
        else:
            shade = np.ones(X.shape[:2])
        maps = [np.empty((h, w), np.float32) for _ in range(4)]
        _lib.raster_grid(X.astype(np.float32).copy(), shade.astype(np.float32).copy(), GW, GH, w, h, *maps)
        u, v, s, _ = maps
        cov = (u >= 0).astype(np.float32)
        if real is not None:
            s = real
        # Contact shadow or the shadow of a sheet held above the table.
        if rng.random() < .75:
            lift = rng.choice([1.5, 4, 14, 30]) * rng.uniform(.5, 1.5)
            sh = _soft(rng, cov, lift)
            sh = np.roll(sh, (int(rng.normal(0, lift * .8)), int(rng.normal(0, lift * .8))), (0, 1))
            img = img * (1 - rng.uniform(.1, .65) * sh)[..., None]
        th, tw = t.shape[:2]
        rescale = min(1.0, max(np.ptp(X[..., 0]), np.ptp(X[..., 1])) / max(th, tw) * 1.3)
        if rescale < .9:
            t = cv2.resize(t, None, fx=rescale, fy=rescale, interpolation=cv2.INTER_AREA)
            th, tw = t.shape[:2]
        page = cv2.remap(t, np.maximum(u, 0) * (tw - 1), np.maximum(v, 0) * (th - 1), cv2.INTER_LINEAR).astype(np.float32)
        if rng.random() < .3:    # print from the back showing through, paper grain
            page += (_noise(rng, h, w, (6, 6))[..., None] - .5) * rng.uniform(2, 14)
        page = page * s[..., None] * rng.uniform(.72, 1.05)
        if rng.random() < .14:   # white on white: the table takes the colour of the paper
            pm = np.median(page[cov > 0], axis=0) if cov.any() else np.array([230, 230, 230])
            bm = img.mean((0, 1))
            img = (img - bm) * rng.uniform(.1, .5) + pm * rng.uniform(.84, 1.03)
        soft = cv2.GaussianBlur(cov, (0, 0), .6)[..., None]
        img = img * (1 - soft) + page * soft
        if rng.random() < .25:   # the bright cut edge of the paper
            e = np.clip(cv2.GaussianBlur(cov, (0, 0), 1.2) - cv2.erode(cov, np.ones((3, 3))), 0, 1)[..., None] * cov[..., None]
            img += e * rng.uniform(-60, 60)
        if rng.random() < (.8 if messy else .1):
            img = draw_over(rng, img, h, w, 6 if messy else 3)
        if rng.random() < (.4 if messy else .08):
            img = draw_across(rng, img, h, w, ring)
        S = [X[0, :, :2], X[:, -1, :2], X[-1, ::-1, :2], X[::-1, 0, :2]]
        for i, c in enumerate(S):
            q = np.linspace(0, len(c) - 1, 33)
            sides[i] = np.stack([np.interp(q, np.arange(len(c)), c[:, j]) for j in (0, 1)], -1)
        img = img * light(rng, h, w)[..., None]
        if rng.random() < .3:
            img, hand = draw_fingers(rng, np.clip(img, 0, 255), sides, w, h)
        small = cv2.resize(np.clip(img, 0, 255).astype(np.float32), (W, H), interpolation=cv2.INTER_AREA)
        sides /= SS
        out = dict(image=degrade(rng, small), hand=_small(hand), sides=sides, kind=kind)
        out.update(targets(sides, cov))
        return self.with_photo(rng, out, img)


def _small(hand):
    if hand is None:
        return np.zeros((H, W), np.uint8)
    return (np.clip(cv2.resize(hand, (W, H), interpolation=cv2.INTER_AREA), 0, 1) * 255).astype(np.uint8)


def targets(sides, cov=None):
    ring = np.concatenate([s[:-1] for s in sides])
    big = np.zeros((H * 2, W * 2), np.uint8)
    cv2.fillPoly(big, [np.round(ring * 2 * 16).astype(np.int32)], 255, cv2.LINE_AA, 4)
    if cov is not None:
        big = np.maximum(big, (cov * 255).astype(np.uint8)) if cov.shape == big.shape else big
    mask = cv2.resize(big, (W, H), interpolation=cv2.INTER_AREA)
    edge = np.zeros((H * 2, W * 2), np.uint8)
    cv2.polylines(edge, [np.round(ring * 2 * 16).astype(np.int32)], True, 255, 4, cv2.LINE_AA, 4)
    edge = cv2.resize(edge, (W, H), interpolation=cv2.INTER_AREA)
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32) + .5
    corner = np.zeros((H, W), np.float32)
    for s in sides:
        x, y = s[0]
        if -4 < x < W + 4 and -4 < y < H + 4:
            corner = np.maximum(corner, np.exp(-((xx - x) ** 2 + (yy - y) ** 2) / (2 * 3.0 ** 2)))
    return dict(mask=mask, edge=edge, corner=(corner * 255).astype(np.uint8))


if __name__ == "__main__":
    import sys
    import time
    g = Generator(1, sys.argv[1] if len(sys.argv) > 1 else None, bank=60)
    rng = np.random.default_rng(int(sys.argv[2]) if len(sys.argv) > 2 else 5)
    t0 = time.time()
    n = 40
    tiles = []
    for _ in range(n):
        o = g.scene(rng)
        im = o["image"].copy()
        ov = im.copy()
        ov[..., 1] = np.maximum(ov[..., 1], o["edge"])
        ov[..., 0] = np.maximum(ov[..., 0], o["corner"])
        ov[..., 2] = np.maximum(ov[..., 2], o["hand"])
        tiles.append(np.vstack([im, ov]))
    print("ms per scene", (time.time() - t0) / n * 1000)
    rows = [np.hstack(tiles[i:i + 10]) for i in range(0, n, 10)]
    cv2.imwrite("sheet.jpg", cv2.cvtColor(np.vstack(rows), cv2.COLOR_RGB2BGR))
