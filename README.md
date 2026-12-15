# AquaScan

**AquaScan: PDF Scanner & OCR.** A free, private document scanner. It turns photos of pages into clean PDFs, and every step runs on your device.

- **Free forever.** No ads, no account, no page limits, no watermark.
- **Private.** No telemetry. The core app needs no internet access at all.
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
| `pdf` | Streaming PDF writer: one page in memory at a time; black-and-white pages packed to 1 bit per pixel |
| `aquascan.h` | Stable C interface for Kotlin (JNI) and Swift |

Measured on synthetic 12-megapixel photos (Linux x86-64, Release build): peak memory 54 to 74 MB for a 3-page scan, and memory does not grow with page count. Detection takes about 35 to 40 ms per frame. A 3-page black-and-white PDF is about 40 KB.

## Build and test

Needs CMake 3.18+, a C++17 compiler and zlib.

```sh
cd core
cmake -S . -B build -G Ninja -DCMAKE_BUILD_TYPE=Release
cmake --build build
ctest --test-dir build --output-on-failure
```

Sanitizer build: add `-DAQ_SANITIZE=ON`.

Try it on your own photos (PPM or PGM for now; convert with any image tool):

```sh
./build/aqscan -f bw -p a4 -t "Physics notes" -o notes.pdf page1.ppm page2.ppm
```

Filters: `original`, `gray`, `bw`, `enhance`, `lighten`. Page sizes: `a4`, `letter`, `auto`.

## Known limits

- Page edges with very little contrast against the table (about 12 grey levels or less) are not found yet. A small learned edge model is planned for this.
- Color pages are stored losslessly, so they are large. JPEG output comes next.
- No OCR yet. Planned: PaddleOCR models for English first, then Tamil, Hindi and other Indian languages.

## Roadmap

See the project plan: Android app (scan, OCR, sign, rearrange, encrypted library), then power tools (batch edit, forms, redaction, PDF/A), then desktop with flatbed scanners. Optional upload to your own cloud comes last.
