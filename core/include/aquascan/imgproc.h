// AquaScan core: image processing building blocks.
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "aquascan/image.h"

namespace aq {

Image to_gray(const Image& src);

// Box-filter downscale (good quality, no aliasing); bilinear when upscaling.
Image resize(const Image& src, int out_w, int out_h);

// Scales so the longest side is at most max_dim. Returns the copy and sets
// *scale to (output size / input size). Never upscales.
Image resize_to_max(const Image& src, int max_dim, float* scale);

// Separable Gaussian blur, any channel count.
Image gaussian_blur(const Image& src, float sigma);

// Canny edge detector on a gray image. Thresholds are on gradient magnitude
// (|gx| + |gy| of a Sobel kernel). Returns a binary image (0 or 255).
Image canny(const Image& gray, float low, float high);

// Canny with thresholds picked from the image's own gradient statistics.
// strictness > 1 raises both thresholds (fewer, stronger edges).
Image canny_auto(const Image& gray, float strictness = 1.0f);

// Binary dilation with a (2r+1)x(2r+1) square.
Image dilate(const Image& bin, int r);

// Mean-based adaptive threshold using an integral image.
// Pixels darker than (local mean - c) become 0, the rest 255.
Image adaptive_threshold(const Image& gray, int block, int c);

// Rotates by 90 degrees clockwise `turns` times (negative = counter-clockwise).
Image rotate90(const Image& src, int turns);

enum class Filter {
    Original = 0,
    Grayscale = 1,
    BlackWhite = 2,   // crisp text, ideal for notes and printed pages
    Enhance = 3,      // color kept, paper whitened, contrast stretched
    Lighten = 4,      // shadow removal only, keeps the look natural
};

// Applies a scan filter. Output may have fewer channels than input
// (Grayscale and BlackWhite return 1 channel).
Image apply_filter(const Image& src, Filter f);

}  // namespace aq
