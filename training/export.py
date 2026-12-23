#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Writes the trained network as ONNX and checks it: export.py RUN/last.pt pagenet.onnx

Given several runs that started from each other, it writes the average of their weights:
export.py RUN1/last.pt RUN2/last.pt pagenet.onnx"""
import hashlib
import sys

import numpy as np
import onnx
import onnxruntime as ort
import torch

from model import Export, PageNet

model = PageNet()
runs = [torch.load(f, map_location="cpu")["ema"] for f in sys.argv[1:-1]]
model.load_state_dict({k: sum(r[k] for r in runs) / len(runs) if v.dtype.is_floating_point else v for k, v in runs[-1].items()})
model = Export(model).eval()
x = torch.randn(1, 3, 256, 192)
torch.onnx.export(model, (x,), sys.argv[-1], input_names=["image"], output_names=["maps", "page"], opset_version=17, dynamo=False)
m = onnx.load(sys.argv[-1])
onnx.checker.check_model(m)
a = ort.InferenceSession(sys.argv[-1], providers=["CPUExecutionProvider"]).run(None, {"image": x.numpy()})
with torch.no_grad():
    b = model(x)
print("largest difference", max(float(np.abs(p - q.numpy()).max()) for p, q in zip(a, b)))
data = open(sys.argv[-1], "rb").read()
print(len(data), "bytes, sha256", hashlib.sha256(data).hexdigest())
