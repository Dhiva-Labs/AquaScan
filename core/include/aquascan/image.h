// AquaScan core: basic image and geometry types.
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

namespace aq {

// 8-bit interleaved image. channels = 1 (gray) or 3 (RGB).
struct Image {
    int width = 0;
    int height = 0;
    int channels = 0;
    std::vector<uint8_t> data;

    Image() = default;
    Image(int w, int h, int c)
        : width(w), height(h), channels(c), data(static_cast<size_t>(w) * h * c) {}

    bool empty() const { return width <= 0 || height <= 0 || data.empty(); }
    size_t stride() const { return static_cast<size_t>(width) * channels; }
    uint8_t* row(int y) { return data.data() + static_cast<size_t>(y) * stride(); }
    const uint8_t* row(int y) const { return data.data() + static_cast<size_t>(y) * stride(); }
    uint8_t& at(int x, int y, int c = 0) { return row(y)[static_cast<size_t>(x) * channels + c]; }
    uint8_t at(int x, int y, int c = 0) const { return row(y)[static_cast<size_t>(x) * channels + c]; }
};

struct PointF {
    float x = 0;
    float y = 0;
};

// Corners in order: top-left, top-right, bottom-right, bottom-left.
struct Quad {
    PointF p[4];
};

}  // namespace aq
