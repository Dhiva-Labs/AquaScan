#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Compares the page finder with the classic edge search on photos with known corners.

    evaluate.py pagenet.onnx PHOTOS [--show sheet.jpg] [--limit N]

PHOTOS holds pictures and truth.json: {"file.jpg": [[x, y], [x, y], [x, y], [x, y]] or null, ...}
with the page's corners in pixels, in order around the page, null for photos
without a page. Test photos are never used for training.

Prints, for both ways: how many pages are found, the overlap with the true
page (IoU, 1 is perfect), the corner error in percent of the photo's
diagonal, and how often a photo without a page is mistaken for one.
"""
import argparse
import ctypes
import glob
import json
import os
import subprocess
import tempfile
import time

import cv2
import numpy as np
import onnxruntime as ort

CORE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "core")


class View(ctypes.Structure):
    _fields_ = [("data", ctypes.c_void_p), ("w", ctypes.c_int), ("h", ctypes.c_int), ("ch", ctypes.c_int), ("stride", ctypes.c_int)]


class Page(ctypes.Structure):
    _fields_ = [("quad", ctypes.c_float * 8), ("sides", ctypes.c_float * (4 * 17 * 2)), ("confidence", ctypes.c_float),
                ("bend", ctypes.c_float), ("cut", ctypes.c_int)]


def core():
    lib = os.path.join(tempfile.mkdtemp(), "libaq.so")
    subprocess.check_call(["g++", "-std=c++17", "-O3", "-fPIC", "-shared", f"-I{CORE}/include", f"-I{CORE}/src",
                           '-DAQUASCAN_VERSION="test"', *glob.glob(f"{CORE}/src/*.cpp"), "-lz", "-lpthread", "-o", lib])
    lib = ctypes.CDLL(lib)
    lib.aq_page_input.argtypes = [View, ctypes.c_void_p]
    lib.aq_page_find.argtypes = [View, ctypes.c_void_p, ctypes.c_float, ctypes.c_int, ctypes.POINTER(Page)]
    lib.aq_detect_document.argtypes = [View, ctypes.POINTER(ctypes.c_float * 8), ctypes.POINTER(ctypes.c_float)]
    return lib


def view(im):
    return View(im.ctypes.data, im.shape[1], im.shape[0], im.shape[2], im.shape[1] * im.shape[2])


class Finder:
    def __init__(self, lib, model):
        self.lib = lib
        o = ort.SessionOptions()
        o.intra_op_num_threads = 2
        self.net = ort.InferenceSession(model, o, providers=["CPUExecutionProvider"])

    def __call__(self, im):
        x = np.empty((1, 3, 256, 192), np.float32)
        self.lib.aq_page_input(view(im), x.ctypes.data)
        maps, score = self.net.run(None, {"image": x})
        maps = np.ascontiguousarray(maps)
        p = Page()
        if self.lib.aq_page_find(view(im), maps.ctypes.data, float(score[0, 0]), 1, ctypes.byref(p)):
            return None
        return np.array(p.quad).reshape(4, 2), p.confidence, np.array(p.sides).reshape(4, 17, 2)


def classic(lib, im):
    q, c = (ctypes.c_float * 8)(), ctypes.c_float()
    if lib.aq_detect_document(view(im), ctypes.byref(q), ctypes.byref(c)):
        return None
    return np.array(q).reshape(4, 2), c.value, None


def iou(a, b):
    a, b = (cv2.convexHull(v.astype(np.float32)) for v in (a, b))
    inter = cv2.intersectConvexConvex(a, b)[0]
    return inter / max(cv2.contourArea(a) + cv2.contourArea(b) - inter, 1e-6)


def corner_error(q, t):
    return min(np.linalg.norm(np.roll(f, r, 0) - t, axis=1).max() for f in (q, q[::-1]) for r in range(4))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("model")
    ap.add_argument("photos")
    ap.add_argument("--limit", type=int, default=0)
    ap.add_argument("--size", type=int, default=1155, help="longer side the photos are shrunk to, as in the app")
    ap.add_argument("--show")
    a = ap.parse_args()
    truth = json.load(open(os.path.join(a.photos, "truth.json")))
    names = sorted(truth)
    if a.limit and len(names) > a.limit:
        names = [names[i] for i in np.linspace(0, len(names) - 1, a.limit).astype(int)]
    lib = core()
    ways = {"classic": lambda im: classic(lib, im), "network": Finder(lib, a.model)}
    res = {k: [] for k in ways}
    empty, false = 0, {k: 0 for k in ways}
    spent = {k: 0.0 for k in ways}
    worst = []
    for name in names:
        im = cv2.cvtColor(cv2.imread(os.path.join(a.photos, name)), cv2.COLOR_BGR2RGB)
        k = min(1, a.size / max(im.shape[:2]))
        if k < 1:
            im = np.ascontiguousarray(cv2.resize(im, None, fx=k, fy=k, interpolation=cv2.INTER_AREA))
        t = None if truth[name] is None else np.array(truth[name], np.float64) * k
        empty += t is None
        for w, find in ways.items():
            t0 = time.perf_counter()
            r = find(im)
            spent[w] += time.perf_counter() - t0
            if t is None:
                false[w] += r is not None and r[1] >= .5
            elif r is None:
                res[w].append((0, 100))
            else:
                res[w].append((iou(r[0], t), 100 * corner_error(r[0], t) / np.hypot(*im.shape[:2])))
            if w == "network":
                worst.append((res[w][-1][0] if t is not None else (.5 if r is not None and r[1] >= .5 else 1), name, im, t, r))
    for w, v in res.items():
        v = np.array(v) if v else np.zeros((0, 2))
        if len(v):
            print(f"{w:8s} pages {len(v)}  found {np.mean(v[:, 0] > .5):.3f}  IoU mean {v[:, 0].mean():.4f}  over 0.95 {np.mean(v[:, 0] > .95):.3f}  "
                  f"over 0.98 {np.mean(v[:, 0] > .98):.3f}  corners median {np.median(v[:, 1]):.2f}%  p90 {np.percentile(v[:, 1], 90):.2f}%", end="  ")
        else:
            print(f"{w:8s}", end=" ")
        print(f"mistaken {false[w]}/{empty}  {1000 * spent[w] / len(names):.1f} ms")
    if a.show:
        tiles = []
        for q, name, im, t, r in sorted(worst, key=lambda v: v[0])[:18]:
            s = 420 / im.shape[0]
            v = cv2.resize(im, None, fx=s, fy=s, interpolation=cv2.INTER_AREA)
            if t is not None:
                cv2.polylines(v, [np.round(t * s).astype(np.int32)], True, (0, 200, 0), 2)
            if r is not None:
                for line in r[2]:
                    cv2.polylines(v, [np.round(line * s).astype(np.int32)], False, (255, 0, 160), 2)
            v = v[:, :560]
            v = cv2.copyMakeBorder(v, 0, 4, 0, 564 - v.shape[1], cv2.BORDER_CONSTANT)
            cv2.putText(v, f"{q:.2f} {name[-40:]}", (4, 14), 0, .42, (255, 255, 0), 1, cv2.LINE_AA)
            tiles.append(v)
        while len(tiles) % 3:
            tiles.append(np.zeros_like(tiles[0]))
        cv2.imwrite(a.show, cv2.cvtColor(np.vstack([np.hstack(tiles[i:i + 3]) for i in range(0, len(tiles), 3)]), cv2.COLOR_RGB2BGR))


if __name__ == "__main__":
    main()
