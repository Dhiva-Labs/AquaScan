// Synthetic photos of documents for repeatable detection and filter tests.
#pragma once

#include "aquascan/image.h"

namespace aqt {

struct Scene {
    int width = 1600;
    int height = 1200;
    aq::Quad page;              // TL, TR, BR, BL in pixels
    int background = 80;        // mean background brightness
    int background_noise = 25;  // texture amplitude (table grain, fabric)
    int paper = 235;            // paper brightness
    float shadow = 0;           // 0..1, darkens one side of the page
    bool text = true;           // draw dark text-like bars on the page
    bool color = true;          // RGB output (slightly warm paper)
    int background_r = 10;      // background tint added to red / blue (wood, coloured cloth)
    int background_b = -5;
    unsigned seed = 1;
};

aq::Image render(const Scene& s);

// True when p is inside the convex quad.
bool inside(const aq::Quad& q, float x, float y);

// Largest corner distance between two quads, as a fraction of the diagonal.
float corner_error(const aq::Quad& a, const aq::Quad& b, int w, int h);

}  // namespace aqt
