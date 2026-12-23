// AquaScan core: from the page finder network's maps to a page outline.
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "aquascan/image.h"

namespace aq {

// Network sizes; see training/model.py. The input is portrait. Landscape
// photos are transposed (x and y swapped), which the network does not mind:
// it is trained on pages in every orientation.
constexpr int kNetWidth = 192, kNetHeight = 256;
constexpr int kMapWidth = 96, kMapHeight = 128;
constexpr int kSidePoints = 17;

struct PageOutline {
    bool found = false;
    Quad quad;                         // photo pixels, may lie a little outside the photo
    PointF side[4][kSidePoints];       // top TL->TR, right TR->BR, bottom BL->BR, left TL->BL
    float confidence = 0;              // 0..1
    float bend = 0;                    // largest distance of a side from a straight line / photo diagonal;
                                       // 0 when too little of a side is visible to know its curve
    int cut = 0;                       // bit per side (top, right, bottom, left): the photo ends before the page does
};

// Fills 3 x kNetHeight x kNetWidth floats (RGB planes, (v / 255 - 0.5) / 0.25).
void page_input(const ImageView& photo, float* dst);

// Reads the outline from the network's 4 x kMapHeight x kMapWidth maps (page,
// outline, corners, fingers) and its page-present score. Coordinates are for
// a photo of width x height pixels.
PageOutline page_from_maps(const float* maps, float score, int width, int height);

// Moves the outline onto the paper's edge in the photo itself, which has far
// more pixels than the maps. Sides hidden by fingers keep their place.
void refine_outline(const ImageView& photo, const float* maps, PageOutline* page);

}  // namespace aq
