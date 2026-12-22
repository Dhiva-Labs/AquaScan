// AquaScan core: resampling through a coarse coordinate mesh.
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <vector>

#include "aquascan/geometry.h"
#include "aquascan/image.h"

namespace aq {

// Where each output pixel comes from, sampled every `step` output pixels and
// interpolated in between. A flat page needs a perspective transform, a bent
// sheet a curved one; both end up as a mesh of a few kilobytes, so the pixel
// loop is the same and never divides.
struct WarpMesh {
    int out_width = 0;
    int out_height = 0;
    int step = 0;
    int cols = 0;               // nodes per row: x = 0, step, 2 * step, ...
    int rows = 0;
    std::vector<PointF> node;   // source position (pixel edges at whole numbers)

    bool empty() const { return node.empty(); }
};

// Mesh for a flat quad. `turns` quarter turns clockwise are applied to the
// output, so rotating a page costs no extra pass and no extra buffer:
// out_w and out_h are the size after rotation. Empty when the quad is
// degenerate or any position is not a finite number.
WarpMesh perspective_mesh(const Quad& q, int out_w, int out_h, int turns = 0);

// Fills out (out_width x out_height, 1 or 3 channels) from src. Bicubic when
// the scale is about 1:1 or larger, area-averaged when shrinking. Positions
// outside the photo read as white paper. Runs on several cores.
bool warp_with_mesh(const ImageView& src, const WarpMesh& mesh, const MutableView& out);

}  // namespace aq
