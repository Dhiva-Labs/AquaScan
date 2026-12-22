# SPDX-License-Identifier: GPL-3.0-or-later
"""The AquaScan page finder: a small MobileNetV2-style encoder with a light decoder.

Input  1 x 3 x 256 x 192, RGB, (v / 255 - 0.5) / 0.25
Output maps   1 x 4 x 128 x 96: page area, page outline, corners, fingers (sigmoid)
       score  1 x 1: a page is visible (sigmoid)
"""
import torch
import torch.nn as nn


def cbr(i, o, k=3, s=1, g=1, act=True):
    m = [nn.Conv2d(i, o, k, s, k // 2, groups=g, bias=False), nn.BatchNorm2d(o)]
    if act:
        m.append(nn.ReLU6(inplace=True))
    return nn.Sequential(*m)


class IR(nn.Module):
    """Inverted residual: widen, depthwise, narrow."""

    def __init__(self, i, o, s=1, t=4, k=3):
        super().__init__()
        h = i * t
        self.f = nn.Sequential(*([cbr(i, h, 1)] if t > 1 else []), cbr(h, h, k, s, h), cbr(h, o, 1, act=False))
        self.add = s == 1 and i == o

    def forward(self, x):
        y = self.f(x)
        return x + y if self.add else y


class Up(nn.Module):
    def __init__(self, deep, skip, o):
        super().__init__()
        self.a = cbr(deep, o, 1, act=False)
        self.b = cbr(skip, o, 1, act=False)
        self.act = nn.ReLU6(inplace=True)
        self.c = nn.Sequential(cbr(o, o, 3, g=o), cbr(o, o, 1))
        self.up = nn.Upsample(scale_factor=2, mode="bilinear", align_corners=False)

    def forward(self, d, s):
        return self.c(self.act(self.up(self.a(d)) + self.b(s)))


class PageNet(nn.Module):
    def __init__(self, c=(16, 24, 40, 72, 112), n=(2, 3, 4, 3), dec=(48, 40, 32, 24), t=4):
        super().__init__()
        self.stem = nn.Sequential(cbr(3, c[0], 3, 2), IR(c[0], c[0], 1, 1))
        stages = []
        for i in range(4):
            k = 5 if i >= 2 else 3
            stages.append(nn.Sequential(IR(c[i], c[i + 1], 2, t, k), *[IR(c[i + 1], c[i + 1], 1, t, k) for _ in range(n[i] - 1)]))
        self.s1, self.s2, self.s3, self.s4 = stages
        self.u3 = Up(c[4], c[3], dec[0])
        self.u2 = Up(dec[0], c[2], dec[1])
        self.u1 = Up(dec[1], c[1], dec[2])
        self.u0 = Up(dec[2], c[0], dec[3])
        self.head = nn.Conv2d(dec[3], 4, 1)
        self.score = nn.Sequential(nn.Linear(c[4], 48), nn.ReLU6(inplace=True), nn.Linear(48, 1))
        nn.init.constant_(self.head.bias, -2.0)

    def forward(self, x):
        a = self.stem(x)
        b = self.s1(a)
        c = self.s2(b)
        d = self.s3(c)
        e = self.s4(d)
        y = self.u0(self.u1(self.u2(self.u3(e, d), c), b), a)
        return self.head(y), self.score(e.mean((2, 3)))


class Export(nn.Module):
    def __init__(self, m):
        super().__init__()
        self.m = m

    def forward(self, x):
        a, b = self.m(x)
        return torch.sigmoid(a), torch.sigmoid(b)


def macs(m, shape=(1, 3, 256, 192)):
    total = [0]

    def hook(mod, i, o):
        if isinstance(mod, nn.Conv2d):
            total[0] += o.shape[2] * o.shape[3] * mod.weight.numel()
        elif isinstance(mod, nn.Linear):
            total[0] += mod.weight.numel()

    hs = [x.register_forward_hook(hook) for x in m.modules()]
    m.eval()
    with torch.no_grad():
        m(torch.zeros(shape))
    for h in hs:
        h.remove()
    return total[0]


if __name__ == "__main__":
    m = PageNet()
    print(f"{sum(p.numel() for p in m.parameters()) / 1e3:.0f}k parameters, {macs(m) / 1e6:.0f}M MACs")
