#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Fetches the official PaddleOCR (PP-OCRv5 mobile) models and converts them to ONNX.

The models come from the PaddlePaddle organisation on Hugging Face, which is
where PaddleOCR 3.x itself downloads them. They are Apache-2.0 licensed.
Each one is fetched at a fixed revision and every file must match the SHA-256
sum below, so a changed or tampered upload stops the build.
Output (default: androidApp/src/main/assets/ocr):

    det.onnx            text line detector, shared by every language
    orient.onnx         page orientation classifier (0/90/180/270)
    <lang>.onnx         recogniser for one script
    <lang>.txt          its character list, one character per line
    MODELS.txt          where each file came from, with SHA-256 sums

Needs: pip install --require-hashes -r scripts/ocr-requirements.txt
(Python 3.11; see .github/workflows/android.yml).
"""
import argparse
import hashlib
import os
import subprocess
import tempfile
import time
import urllib.error
import urllib.request

import yaml

DETECTOR = "PP-OCRv5_mobile_det"
# Whole-page orientation (0, 90, 180, 270 degrees), for auto-rotating scans.
ORIENTATION = "PP-LCNet_x1_0_doc_ori"
# App language code -> official model name.
RECOGNISERS = {
    "en": "en_PP-OCRv5_mobile_rec",
    "ta": "ta_PP-OCRv5_mobile_rec",
    "hi": "devanagari_PP-OCRv5_mobile_rec",
}
ORG = "PaddlePaddle"

# Model name -> (revision, SHA-256 of each file). To move to a newer model,
# read its page on Hugging Face, then change the revision and all the sums.
PINNED = {
    "PP-OCRv5_mobile_det": ("0d63e78e2b680928f6b1747d76a08db6e645efb7", {
        "inference.json": "05feef1acb00aa4cd7362b15f7f501fc4f99d7b1fa73c1c871e0c7b1504b0f5c",
        "inference.pdiparams": "afa1820cb16c1fd0dad589d0f8b389139061c1ef6d68019685fd07be997dda5b",
        "inference.yml": "98069072e1b6b37d727fd9d9f11725faa46d6ea0de012f2ed26caea011c37699",
    }),
    "PP-LCNet_x1_0_doc_ori": ("d3b95a6dff5fe8a94f2748e12b61cb26818a0df8", {
        "inference.json": "3580978602f309c3554508dd85d4fe09b73a7e0d80d7f9e63258f5b72c390c69",
        "inference.pdiparams": "e8d6e7c5d264507e40e58a655779059d616b20d7441ea22047d829eb3931989c",
        "inference.yml": "9e195eb729a8173588cd0e8a852c8b373aa606e79e77b4ac7d8346f5426caf26",
    }),
    "en_PP-OCRv5_mobile_rec": ("267c36e24c331595590fe7bd72bde2436fd286f2", {
        "inference.json": "fd1b6ec722ea841a72d3ba43e527df1d1066d5d7808e0503ee3eec7265188753",
        "inference.pdiparams": "3ec8a97ed6cefe8568d3e2ee90bb193299b566a7661aa4fd52d224b96b59f66b",
        "inference.yml": "27e91d0582f40168aa218303c76e184bc78fa7a5d105aad0cfbad8458b441067",
    }),
    "ta_PP-OCRv5_mobile_rec": ("1bb164dad1d8eb23c7f7a382827e5305b37868d4", {
        "inference.json": "9f845b15eef3272a47201fa0e411f8e466392b7dcfd705ade2890bf434b70370",
        "inference.pdiparams": "7e7bb6c9cbcc401aeaceb0cdace485dbfcc15a410f299294e7c3123bbcbc68f0",
        "inference.yml": "88a28f5a1bb30cabe38a0985cb5e6619fa4f0c7c78e57a08274674228c5219a6",
    }),
    "devanagari_PP-OCRv5_mobile_rec": ("99dcce6d196bd4aaf268c7a5c72c3cc9f3ea4932", {
        "inference.json": "20d3b121184ec6b7de1705015022f4b22117990f6e5728a5d21c314bac9c1444",
        "inference.pdiparams": "719be7d20bfe9530e2deae324c999e9911087496bce5e70846767c448d023a01",
        "inference.yml": "9bd172dd26440c8ce94d1cde5d5baea6aefdc7cf3c5c8492e0beedef656d4e54",
    }),
}


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def fetch(url, path):
    for attempt in range(4):
        try:
            with urllib.request.urlopen(url, timeout=120) as r, open(path, "wb") as f:
                while block := r.read(1 << 20):
                    f.write(block)
            return
        except (urllib.error.URLError, TimeoutError) as e:
            if attempt == 3:
                raise SystemExit(f"cannot download {url}: {e}")
            time.sleep(5 * 2 ** attempt)


def download(name, cache):
    revision, files = PINNED[name]
    d = os.path.join(cache, name)
    os.makedirs(d)
    for file, expected in files.items():
        path = os.path.join(d, file)
        fetch(f"https://huggingface.co/{ORG}/{name}/resolve/{revision}/{file}", path)
        actual = sha256(path)
        if actual != expected:
            raise SystemExit(f"{name}/{file}: SHA-256 is {actual}, expected {expected}")
    return name, d


def convert(model_dir, out_path):
    subprocess.run(
        [
            "paddle2onnx",
            "--model_dir", model_dir,
            "--model_filename", "inference.json",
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
            f.write(f"{file}\t{ORG}/{name}@{PINNED[name][0][:12]}\t{os.path.getsize(path)} bytes\tsha256 {sha256(path)}\n")
    print(open(os.path.join(out, "MODELS.txt"), encoding="utf-8").read())


if __name__ == "__main__":
    main()
