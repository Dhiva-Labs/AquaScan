// AquaScan core: document edge detection.
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "aquascan/image.h"

namespace aq {

struct DetectOptions {
    int work_size = 320;          // longest side used for analysis
    float min_area_ratio = 0.12f; // quad must cover this share of the frame
};

struct DetectResult {
    bool found = false;
    Quad quad;              // in the coordinates of the input image
    float confidence = 0;   // 0..1, how quadrilateral the outline is
};

// Classical detector: blur, Canny, connected outlines, convex hull, best
// inscribed quadrilateral. Cheap enough for live preview frames. A learned
// model can replace the first stages later; the result type stays the same.
DetectResult detect_document(const Image& img, const DetectOptions& opt = {});

}  // namespace aq
