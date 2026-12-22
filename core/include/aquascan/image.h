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

// Read-only window on pixels owned by someone else (a Java array, a camera
// frame, an Image). channels = 1, 3 or 4; alpha is ignored.
struct ImageView {
    const uint8_t* data = nullptr;
    int width = 0;
    int height = 0;
    int channels = 0;
    size_t stride = 0;  // bytes per row

    ImageView() = default;
    ImageView(const uint8_t* d, int w, int h, int c, size_t s) : data(d), width(w), height(h), channels(c), stride(s) {}
    ImageView(const Image& i) : data(i.data.data()), width(i.width), height(i.height), channels(i.channels), stride(i.stride()) {}

    bool empty() const { return !data || width <= 0 || height <= 0; }
    const uint8_t* row(int y) const { return data + static_cast<size_t>(y) * stride; }
};

// Writable window, tightly described by its own stride.
struct MutableView {
    uint8_t* data = nullptr;
    int width = 0;
    int height = 0;
    int channels = 0;
    size_t stride = 0;

    MutableView() = default;
    MutableView(uint8_t* d, int w, int h, int c, size_t s) : data(d), width(w), height(h), channels(c), stride(s) {}
    MutableView(Image& i) : data(i.data.data()), width(i.width), height(i.height), channels(i.channels), stride(i.stride()) {}

    bool empty() const { return !data || width <= 0 || height <= 0; }
    uint8_t* row(int y) const { return data + static_cast<size_t>(y) * stride; }
    operator ImageView() const { return {data, width, height, channels, stride}; }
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
