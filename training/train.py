#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Trains the page finder on the processor: train.py DATA OUT --hours 4 [--threads 6] [--resume]

The first part (--small) runs at half size, which is four times faster and teaches the
overall shape; the rest runs at full size. The learning rate follows the time used.
Reads whatever shards are in DATA (new ones are picked up while training).
Shards whose number ends in 19 are held out for validation.
"""
import argparse
import copy
import glob
import math
import os
import queue
import threading
import time

import numpy as np
import torch
import torch.nn.functional as F

from model import PageNet, macs


def load(p):
    return [np.load(p + f".{n}.npy", mmap_mode="r") for n in ("x", "y", "k")]


class Loader:
    def __init__(self, folder, batch, seed=0, workers=2):
        self.folder, self.batch = folder, batch
        self.q = queue.Queue(12)
        self.shards = {}
        for i in range(workers):
            threading.Thread(target=self.run, args=(seed + i,), daemon=True).start()

    def names(self):
        return [f[:-6] for f in glob.glob(os.path.join(self.folder, "s*.x.npy")) if not f[:-6].endswith("19")]

    def run(self, seed):
        rng = np.random.default_rng(seed)
        names = self.names()
        n = 0
        while True:
            if n % 200 == 0 or not names:
                names = self.names()
                while not names:
                    time.sleep(5)
                    names = self.names()
            n += 1
            xs, ys, ks = [], [], []
            for p in rng.choice(names, min(8, len(names)), replace=False):
                if p not in self.shards:
                    self.shards[p] = load(p)
                x, y, k = self.shards[p]
                i = np.sort(rng.choice(len(x), self.batch // min(8, len(names)), replace=False))
                xs.append(x[i]); ys.append(y[i]); ks.append(k[i])
            self.q.put(self.augment(rng, np.concatenate(xs), np.concatenate(ys), np.concatenate(ks)))

    @staticmethod
    def augment(rng, x, y, k):
        x = torch.from_numpy(x).permute(0, 3, 1, 2).float() / 255
        y = torch.from_numpy(y).permute(0, 3, 1, 2).float() / 255
        n = len(x)
        for d, p in ((3, .5), (2, .35)):
            f = torch.from_numpy(rng.random(n) < p)
            x = torch.where(f[:, None, None, None], x.flip(d), x)
            y = torch.where(f[:, None, None, None], y.flip(d), y)
        g = torch.from_numpy(rng.uniform(.75, 1.3, (n, 1, 1, 1)).astype(np.float32))
        c = torch.from_numpy(rng.normal(1, .05, (n, 3, 1, 1)).astype(np.float32))
        x = (x * g * c).clamp(0, 1)
        swap = rng.random(n) < .15          # unusual colours
        for i in np.nonzero(swap)[0]:
            x[i] = x[i][torch.from_numpy(rng.permutation(3))]
        return (x - .5) / .25, y, torch.from_numpy((k != 1).astype(np.float32))


def losses(maps, score, y, present):
    m, e, c, h = maps.unbind(1)
    tm, te, tc, th = y.unbind(1)
    pm = torch.sigmoid(m)
    lm = F.binary_cross_entropy_with_logits(m, tm)
    inter = (pm * tm).flatten(1).sum(1)
    dice = 1 - (2 * inter + 50) / (pm.flatten(1).sum(1) + tm.flatten(1).sum(1) + 50)
    lm = lm * 2 + dice.mean()
    pe = torch.sigmoid(e)
    le = F.binary_cross_entropy_with_logits(e, te, pos_weight=torch.tensor(4.0))
    ie = (pe * te).flatten(1).sum(1)
    le = le * 2 + (1 - (2 * ie + 20) / (pe.pow(2).flatten(1).sum(1) + te.pow(2).flatten(1).sum(1) + 20)).mean()
    pc = torch.sigmoid(c).clamp(1e-4, 1 - 1e-4)
    pos = tc > .85
    lc = -torch.where(pos, (1 - pc) ** 2 * pc.log(), (1 - tc) ** 4 * pc ** 2 * (1 - pc).log()).sum() / pos.sum().clamp(min=1)
    lh = F.binary_cross_entropy_with_logits(h, th)
    ls = F.binary_cross_entropy_with_logits(score[:, 0], present)
    return dict(mask=lm, edge=le, corner=lc * .5, hand=lh * .7, score=ls * .3)


def validate(model, folder, limit=1500):
    names = sorted(f[:-6] for f in glob.glob(os.path.join(folder, "s*19.x.npy")))
    if not names:
        return {}
    model.eval()
    iou, bf, sc, n = 0.0, 0.0, 0.0, 0
    with torch.no_grad():
        for p in names:
            x, y, k = load(p)
            for i in range(0, min(len(x), limit), 50):
                a = (torch.from_numpy(np.array(x[i:i + 50])).permute(0, 3, 1, 2).float() / 255 - .5) / .25
                t = torch.from_numpy(np.array(y[i:i + 50])).permute(0, 3, 1, 2).float() / 255
                maps, s = model(a)
                pm, tm = maps[:, 0] > 0, t[:, 0] > .5
                u = (pm | tm).flatten(1).sum(1).float()
                iou += torch.where(u > 0, (pm & tm).flatten(1).sum(1) / u.clamp(min=1), torch.ones_like(u)).sum().item()
                pe, te = maps[:, 1] > 0, t[:, 1] > .4
                grow = lambda b: F.max_pool2d(b.float()[:, None], 3, 1, 1)[:, 0] > 0
                prec = (pe & grow(te)).flatten(1).sum(1) / pe.flatten(1).sum(1).clamp(min=1)
                rec = (te & grow(pe)).flatten(1).sum(1) / te.flatten(1).sum(1).clamp(min=1)
                has = te.flatten(1).any(1)
                f = 2 * prec * rec / (prec + rec).clamp(min=1e-6)
                bf += torch.where(has, f, (~pe.flatten(1).any(1)).float()).sum().item()
                sc += ((s[:, 0] > 0) == torch.from_numpy(np.array(k[i:i + 50])).ne(1)).float().sum().item()
                n += len(a)
    model.train()
    return dict(iou=iou / n, edge_f=bf / n, score_acc=sc / n)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("data")
    ap.add_argument("out")
    ap.add_argument("--hours", type=float, default=4)
    ap.add_argument("--batch", type=int, default=32)
    ap.add_argument("--lr", type=float, default=2e-3)
    ap.add_argument("--threads", type=int, default=os.cpu_count())
    ap.add_argument("--init")
    ap.add_argument("--bf16", action="store_true", help="faster on processors with AVX-512")
    ap.add_argument("--resume", action="store_true")
    ap.add_argument("--every", type=int, default=2000)
    ap.add_argument("--small", type=float, default=.4, help="share of the time spent at half size")
    a = ap.parse_args()
    torch.set_num_threads(a.threads)
    os.makedirs(a.out, exist_ok=True)
    model = PageNet()
    print(f"{sum(p.numel() for p in model.parameters()) / 1e3:.0f}k parameters, {macs(model) / 1e6:.0f}M MACs", flush=True)
    model = model.to(memory_format=torch.channels_last)
    if a.init:
        model.load_state_dict(torch.load(a.init, map_location="cpu")["ema"])
    ema = copy.deepcopy(model)
    decay = [p for p in model.parameters() if p.ndim > 1]
    rest = [p for p in model.parameters() if p.ndim <= 1]
    opt = torch.optim.AdamW([dict(params=decay, weight_decay=.02), dict(params=rest, weight_decay=0)], lr=a.lr)
    step, used = 0, 0.0
    last = os.path.join(a.out, "last.pt")
    if a.resume and os.path.exists(last):
        s = torch.load(last, map_location="cpu")
        model.load_state_dict(s["model"]); ema.load_state_dict(s["ema"]); opt.load_state_dict(s["opt"])
        step, used = s["step"], s["used"]
    data = Loader(a.data, a.batch, seed=step + 7)
    model.train()
    t0, seen, avg, tick = time.time(), 0, {}, time.time()
    while used < a.hours * 3600:
        now = time.time()
        used += now - tick
        tick = now
        done = min(1, used / (a.hours * 3600))
        lr = a.lr * min(1, (step + 1) / 500) * (.5 + .5 * math.cos(math.pi * done)) + 1e-5
        for g in opt.param_groups:
            g["lr"] = lr
        x, y, present = data.q.get()
        if done < a.small:
            x, y = F.avg_pool2d(x, 2), F.avg_pool2d(y, 2)
        with torch.autocast("cpu", dtype=torch.bfloat16, enabled=a.bf16):
            maps, score = model(x.contiguous(memory_format=torch.channels_last))
        maps, score = maps.float(), score.float()
        l = losses(maps, score, y, present)
        loss = sum(l.values())
        opt.zero_grad(set_to_none=True)
        loss.backward()
        torch.nn.utils.clip_grad_norm_(model.parameters(), 5.0)
        opt.step()
        step += 1
        seen += len(x)
        d = min(.999, (1 + step) / (20 + step))
        with torch.no_grad():
            for p, q in zip(ema.state_dict().values(), model.state_dict().values()):
                p.mul_(d).add_(q, alpha=1 - d) if p.dtype.is_floating_point else p.copy_(q)
        for k, v in l.items():
            avg[k] = avg.get(k, 0) * .98 + v.item() * .02 if k in avg else v.item()
        if step % 100 == 0:
            print(f"{step} {done * 100:.1f}% lr {lr:.5f} {seen / (time.time() - t0):.0f} img/s " + " ".join(f"{k} {v:.4f}" for k, v in avg.items()), flush=True)
            t0, seen = time.time(), 0
        if step % a.every == 0 or used >= a.hours * 3600:
            v = validate(ema, a.data)
            print(f"== {step} " + " ".join(f"{k} {x:.4f}" for k, x in v.items()), flush=True)
            torch.save(dict(model=model.state_dict(), ema=ema.state_dict(), opt=opt.state_dict(), step=step, used=used), last + ".tmp")
            os.replace(last + ".tmp", last)


if __name__ == "__main__":
    main()
