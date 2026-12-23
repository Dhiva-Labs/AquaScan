# AquaScan

**AquaScan: PDF Scanner & OCR.** A free, private document scanner. It turns photos of pages into clean PDFs, and every step runs on your device.

- **Free forever.** No ads, no account, no page limits, no watermark.
- **Private.** No telemetry. Your library is encrypted with a key that never leaves the phone. The offline build has no internet access at all; the cloud build can optionally upload your PDFs to your own Google Drive ([details](docs/GOOGLE_DRIVE.md)). How it is protected and how to report a problem: [SECURITY.md](SECURITY.md).
- **Light.** Built to run well on low-memory phones and old laptops.
- **Open source** under GPL-3.0-or-later.

Platforms, in order: Android (F-Droid and Google Play), then Linux (Snap, Flatpak, Ubuntu PPA) and Windows (Microsoft Store). iOS comes later.

## Status

Early development. This repository currently holds the shared C++ core used by every platform:

| Part | What it does |
| --- | --- |
| `detect` | Finds the page outline in a photo (outline tracing and Hough lines, checked against edge direction and paper/table contrast) |
| `geometry` | Perspective correction (flattens a tilted page) |
| `imgproc` | Shadow removal and scan filters: Original, Grayscale, Black and white, Enhance, Lighten |
| `pdf` | Streaming PDF writer: one page in memory at a time; JPEG for gray and color pages, 1 bit per pixel for black-and-white pages |
| `jpeg` | Small baseline JPEG encoder (no metadata written), streams straight into the PDF |
| `aquascan.h` | Stable C interface for Kotlin (JNI) and Swift |

Measured on synthetic 12-megapixel photos (Linux x86-64, Release build): peak memory 54 to 74 MB for a 3-page scan, and memory does not grow with page count. Detection takes about 35 to 40 ms per frame. A 3-page black-and-white PDF is about 40 KB; a color page at JPEG quality 80 is about 360 KB at 41 dB PSNR (checked by decoding with libjpeg).

The `shared` Kotlin Multiplatform module sits on top of the core:

| Part | What it does |
| --- | --- |
| `ScanEngine` | Platform-neutral API: detect, warp, filter, rotate, JPEG, streaming PDF |
| `NativeScanEngine` | JNI implementation for Android and desktop (`core/jni`), including zero-copy detection on camera frames |
| `ScanDocument` | Pages as originals plus edit recipes (crop, rotation, filter): reorder, multi-select move, duplicate, delete, batch edit, undo and redo |
| `exportPdf` | Renders and writes one page at a time, so memory stays flat for long documents |

## Build and test

Needs CMake 3.20+, a C++17 compiler and zlib.

```sh
cd core
cmake -S . -B build -G Ninja -DCMAKE_BUILD_TYPE=Release
cmake --build build
ctest --test-dir build --output-on-failure
```

Sanitizer build: add `-DAQ_SANITIZE=ON`.

Kotlin module (builds the native core and runs the JVM tests against it):

```sh
./gradlew :shared:desktopTest
```

Android app (needs the Android SDK). The text recognition models are not in the repository; fetch
them once, with Python 3.11, or the app is built without text recognition and beta and release builds stop.
`assembleOfflineBeta` makes an optimised app with test keys, `assembleOfflineRelease` one for a store:

```sh
python3.11 -m venv .venv
.venv/bin/pip install --require-hashes --only-binary :all: -r scripts/ocr-requirements.txt
.venv/bin/python scripts/fetch-ocr-models.py
./gradlew :androidApp:assembleOfflineBeta
```

Before you give an APK to anyone, let the script check that it holds only what it should, as CI does.
It needs Python 3, and `readelf` or `ANDROID_HOME` with the NDK:

```sh
python3 scripts/check-apk.py offline release androidApp/build/outputs/apk/offline/beta/*.apk
```

Test photos hold personal data. This keeps photos, documents and keys out of your commits (copy it
again when the script changes):

```sh
cp scripts/check-secrets.sh "$(git rev-parse --git-path hooks)/pre-commit"
```

Try it on your own photos (PPM or PGM for now; convert with any image tool):

```sh
./build/aqscan -f bw -p a4 -t "Physics notes" -o notes.pdf page1.ppm page2.ppm
```

Filters: `original`, `gray`, `bw`, `enhance`, `lighten`. Page sizes: `a4`, `letter`, `auto`. JPEG quality: `-q 1..100` (default 80, `0` = lossless).

## Known limits

- Pages on a very cluttered desk, and pages whose dark pictures reach the edge of the paper, are sometimes outlined wrongly. The corners can be dragged by hand.
- Text recognition works for printed English, Tamil and Hindi. Handwriting and other languages are not supported yet.

## Roadmap

See the project plan: Android app (scan, OCR, sign, rearrange), then power tools (batch edit, forms, redaction, PDF/A), then desktop with flatbed scanners. Optional upload to your own Google Drive is in the cloud build ([docs/GOOGLE_DRIVE.md](docs/GOOGLE_DRIVE.md)); more clouds can follow the CloudDrop providers.
