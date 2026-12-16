#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Fetches the official PaddleOCR (PP-OCRv5 mobile) models and converts them to ONNX.

The models come from the PaddlePaddle organisation on Hugging Face, which is
where PaddleOCR 3.x itself downloads them. They are Apache-2.0 licensed.
Output (default: androidApp/src/main/assets/ocr):

    det.onnx            text line detector, shared by every language
    orient.onnx         page orientation classifier (0/90/180/270)
    <lang>.onnx         recogniser for one script
    <lang>.txt          its character list, one character per line
    MODELS.txt          where each file came from, with SHA-256 sums

Needs: pip install paddlepaddle paddle2onnx huggingface_hub pyyaml
(Python 3.10 or 3.11; see .github/workflows/android.yml).
"""
import argparse
import hashlib
import os
import subprocess
import sys
import tempfile

import yaml
from huggingface_hub import snapshot_download

DETECTOR = ["PP-OCRv5_mobile_det"]
# Whole-page orientation (0, 90, 180, 270 degrees), for auto-rotating scans.
ORIENTATION = ["PP-LCNet_x1_0_doc_ori"]
# App language code -> official model names, best first.
RECOGNISERS = {
    "en": ["en_PP-OCRv5_mobile_rec"],
    "ta": ["ta_PP-OCRv5_mobile_rec", "ta_PP-OCRv3_mobile_rec"],
    "hi": ["devanagari_PP-OCRv5_mobile_rec", "devanagari_PP-OCRv3_mobile_rec"],
}
ORG = "PaddlePaddle"


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def download(names, cache):
    last = None
    for name in names:
        try:
            d = snapshot_download(f"{ORG}/{name}", cache_dir=cache)
            return name, d
        except Exception as e:  # try the next candidate
            print(f"  {name}: {e}", file=sys.stderr)
            last = e
    raise SystemExit(f"none of {names} could be downloaded: {last}")


def convert(model_dir, out_path):
    model_file = "inference.json" if os.path.exists(os.path.join(model_dir, "inference.json")) else "inference.pdmodel"
    subprocess.run(
        [
            "paddle2onnx",
            "--model_dir", model_dir,
            "--model_filename", model_file,
            "--params_filename", "inference.pdiparams",
            "--save_file", out_path,
            "--opset_version", "14",
            "--enable_onnx_checker", "True",
        ],
        check=True,
    )


def charset(model_dir):
    with open(os.path.join(model_dir, "inference.yml"), encoding="utf-8") as f:
        cfg = yaml.safe_load(f)
    chars = cfg["PostProcess"]["character_dict"]
    if not chars:
        raise SystemExit(f"no character_dict in {model_dir}/inference.yml")
    return [str(c) for c in chars]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=os.path.join(os.path.dirname(__file__), "..", "androidApp", "src", "main", "assets", "ocr"))
    ap.add_argument("--langs", default=",".join(RECOGNISERS))
    args = ap.parse_args()
    out = os.path.abspath(args.out)
    os.makedirs(out, exist_ok=True)
    manifest = []
    with tempfile.TemporaryDirectory() as tmp:
        cache = os.path.join(tmp, "hf")
        name, d = download(DETECTOR, cache)
        target = os.path.join(out, "det.onnx")
        convert(d, target)
        manifest.append((name, "det.onnx", target))
        name, d = download(ORIENTATION, cache)
        target = os.path.join(out, "orient.onnx")
        convert(d, target)
        manifest.append((name, "orient.onnx", target))
        with open(os.path.join(d, "inference.yml"), encoding="utf-8") as f:
            print("orientation model config:\n" + f.read())
        for lang in args.langs.split(","):
            name, d = download(RECOGNISERS[lang], cache)
            target = os.path.join(out, f"{lang}.onnx")
            convert(d, target)
            with open(os.path.join(out, f"{lang}.txt"), "w", encoding="utf-8", newline="\n") as f:
                f.write("\n".join(charset(d)) + "\n")
            manifest.append((name, f"{lang}.onnx", target))
    with open(os.path.join(out, "MODELS.txt"), "w", encoding="utf-8") as f:
        f.write("PaddleOCR models by PaddlePaddle, Apache License 2.0.\n")
        f.write("https://github.com/PaddlePaddle/PaddleOCR\n\n")
        for name, file, path in manifest:
            f.write(f"{file}\t{ORG}/{name}\t{os.path.getsize(path)} bytes\tsha256 {sha256(path)}\n")
    print(open(os.path.join(out, "MODELS.txt"), encoding="utf-8").read())


if __name__ == "__main__":
    main()
