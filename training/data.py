#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Renders training shards in parallel: data.py OUT --count 60000 --workers 6 [--textures DIR]

A shard is a pair of .npy files: NAME.x.npy (n, 256, 192, 3) uint8 images and
NAME.y.npy (n, 128, 96, 4) uint8 maps (page, outline, corners, fingers), plus
NAME.k.npy (n,) scene kind and NAME.s.npy (n, 4, 33, 2) outlines in pixels.
Existing shards are kept, so the command can be stopped and restarted.
"""
import argparse
import multiprocessing as mp
import os
import time

import cv2
import numpy as np

import gen

SHARD = 500


def make(job):
    out, idx, textures, seed, close = job
    path = os.path.join(out, f"s{idx:05d}")
    if os.path.exists(path + ".x.npy"):
        return 0
    global _g
    if "_g" not in globals():
        _g = gen.Generator(seed * 100003 + idx, textures)
        _g.close = close
    rng = np.random.default_rng(seed * 1000003 + idx)
    x = np.zeros((SHARD, gen.H, gen.W, 3), np.uint8)
    y = np.zeros((SHARD, gen.H // 2, gen.W // 2, 4), np.uint8)
    k = np.zeros(SHARD, np.uint8)
    s = np.zeros((SHARD, 4, 33, 2), np.float32)
    for i in range(SHARD):
        o = _g.scene(rng)
        x[i] = o["image"]
        full = np.stack([o["mask"], o["edge"], o["corner"], o["hand"]], -1)
        y[i] = cv2.resize(full, (gen.W // 2, gen.H // 2), interpolation=cv2.INTER_AREA)
        k[i] = o["kind"]
        s[i] = o["sides"]
    for name, a in (("s", s), ("k", k), ("y", y), ("x", x)):   # x last: it marks the shard as complete
        np.save(path + f".{name}.tmp.npy", a)
        os.replace(path + f".{name}.tmp.npy", path + f".{name}.npy")
    return SHARD


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("out")
    ap.add_argument("--count", type=int, default=60000)
    ap.add_argument("--start", type=int, default=0)
    ap.add_argument("--workers", type=int, default=os.cpu_count())
    ap.add_argument("--textures")
    ap.add_argument("--seed", type=int, default=1)
    ap.add_argument("--close", type=float, default=.45, help="share of pages that fill the photo")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    jobs = [(a.out, i, a.textures, a.seed, a.close) for i in range(a.start, a.start + a.count // SHARD)]
    gen.preload(a.textures)
    t0 = time.time()
    done = 0
    with mp.get_context("fork").Pool(a.workers, maxtasksperchild=20) as pool:
        for n in pool.imap_unordered(make, jobs):
            done += n
            print(f"{done} scenes, {done / (time.time() - t0):.1f}/s", flush=True)
