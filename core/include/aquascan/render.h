// AquaScan core: from a photo and an edit recipe to a finished page.
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "aquascan/curve.h"
#include "aquascan/image.h"
#include "aquascan/imgproc.h"

namespace aq {

struct RenderSpec {
    bool has_quad = false;   // false: the whole photo
    Quad quad;               // page corners in photo pixels; may lie outside
    // Shape of the page's sides, for a bent sheet. Their ends are the quad's
    // corners. Nearly straight sides are treated as straight.
    bool has_sides = false;
    PageSides sides;
    int turns = 0;           // clockwise quarter turns of the finished page
    Filter filter = Filter::Original;
    // Lens focal length as a share of the photo's longer side, used to undo
    // foreshortening. 0 = a typical phone main camera.
    float focal = 0;
};

struct PageDims {
    int width = 0;
    int height = 0;
    int channels = 0;
};

// Size of the page `render_page` makes. The proportions are those of the
// real sheet, worked out from the perspective, not just the longest edges.
// Never more pixels than the photo has. All zero when the spec is unusable.
PageDims render_dims(int photo_width, int photo_height, int photo_channels, const RenderSpec& spec);

// Crop, flatten, turn and filter in one go, straight into caller memory of
// render_dims size. The photo is only read. Working memory is a gray copy of
// the page at most.
bool render_page(const ImageView& photo, const RenderSpec& spec, const MutableView& out);

// Width / height of the flat rectangle that quad shows, for a camera with
// the given focal length and the lens centre at (cx, cy), all in pixels.
// Returns 0 when the quad cannot be a photo of a rectangle.
float sheet_aspect(const Quad& quad, float focal_px, float cx, float cy);

}  // namespace aq
