// AquaScan core: perspective geometry.
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "aquascan/image.h"

namespace aq {

// 3x3 projective transform, row-major, m[8] normalized to 1.
struct Homography {
    double m[9] = {1, 0, 0, 0, 1, 0, 0, 0, 1};
    PointF apply(PointF p) const;
};

// Solves the homography that maps src[i] -> dst[i]. Returns false when the
// points are degenerate (three on a line, or repeated).
bool solve_homography(const PointF src[4], const PointF dst[4], Homography* out);

// Sorts four arbitrary points into TL, TR, BR, BL order.
Quad order_corners(const PointF pts[4]);

// Output page size for a quad: the longer of each pair of opposite edges.
void quad_output_size(const Quad& q, int* w, int* h);

double quad_area(const Quad& q);
bool quad_is_convex(const Quad& q);

// Flattens the quad region of src into an out_w x out_h image with bilinear
// sampling. Processes one output row at a time; no extra full-size buffers.
Image warp_perspective(const Image& src, const Quad& q, int out_w, int out_h);

}  // namespace aq
