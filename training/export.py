#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Writes the trained network as ONNX and checks it: export.py RUN/last.pt pagenet.onnx"""
import hashlib
import sys

import numpy as np
import onnx
import onnxruntime as ort
import torch

from model import Export, PageNet

model = PageNet()
model.load_state_dict(torch.load(sys.argv[1], map_location="cpu")["ema"])
model = Export(model).eval()
x = torch.randn(1, 3, 256, 192)
torch.onnx.export(model, (x,), sys.argv[2], input_names=["image"], output_names=["maps", "page"], opset_version=17, dynamo=False)
m = onnx.load(sys.argv[2])
onnx.checker.check_model(m)
a = ort.InferenceSession(sys.argv[2], providers=["CPUExecutionProvider"]).run(None, {"image": x.numpy()})
with torch.no_grad():
    b = model(x)
print("largest difference", max(float(np.abs(p - q.numpy()).max()) for p, q in zip(a, b)))
data = open(sys.argv[2], "rb").read()
print(len(data), "bytes, sha256", hashlib.sha256(data).hexdigest())
