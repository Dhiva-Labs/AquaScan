// SPDX-License-Identifier: GPL-3.0-or-later
#include "aquascan/render.h"

#include <algorithm>
#include <cmath>

#include "aquascan/geometry.h"
#include "aquascan/warp.h"

namespace aq {

namespace {

// 26 mm equivalent, the most common main camera: 26 / 43.27 of the diagonal,
// for a 4:3 photo 0.75 of the longer side.
constexpr float kTypicalFocal = 0.75f;

bool usable(const Quad& q, int w, int h) {
    const float m = 4.0f * static_cast<float>(std::max(w, h));
    for (const PointF& p : q.p)
        if (!std::isfinite(p.x) || !std::isfinite(p.y) || std::fabs(p.x) > m || std::fabs(p.y) > m) return false;
    return quad_area(q) >= 4 && quad_is_convex(q);
}

double norm3(double x, double y, double z) { return std::sqrt(x * x + y * y + z * z); }

}  // namespace

float sheet_aspect(const Quad& quad, float focal_px, float cx, float cy) {
    const PointF unit[4] = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
    Homography h;
    if (!(focal_px > 0) || !solve_homography(unit, quad.p, &h)) return 0;
    // The columns of K^-1 H are the sheet's own axes in space: their lengths
    // are its true proportions.
    const double f = focal_px;
    const auto length = [&](int c) {
        const double x = h.m[c], y = h.m[c + 3], z = h.m[c + 6];
        return norm3((x - cx * z) / f, (y - cy * z) / f, z);
    };
    const double a = length(0), b = length(1);
    if (!(a > 1e-9) || !(b > 1e-9)) return 0;
    const double r = a / b;
    return std::isfinite(r) ? static_cast<float>(r) : 0;
}

PageDims render_dims(int photo_width, int photo_height, int photo_channels, const RenderSpec& spec) {
    PageDims d;
    if (photo_width <= 0 || photo_height <= 0) return d;
    int w = photo_width, h = photo_height;
    if (spec.has_quad) {
        if (!usable(spec.quad, photo_width, photo_height)) return d;
        const auto dist = [](PointF a, PointF b) { return std::hypot(a.x - b.x, a.y - b.y); };
        const PointF* p = spec.quad.p;
        float fw = std::max(dist(p[0], p[1]), dist(p[3], p[2]));
        float fh = std::max(dist(p[0], p[3]), dist(p[1], p[2]));
        const float side = static_cast<float>(std::max(photo_width, photo_height));
        const float focal = (spec.focal > 0.2f && spec.focal < 10.0f ? spec.focal : kTypicalFocal) * side;
        const float aspect = sheet_aspect(spec.quad, focal, static_cast<float>(photo_width) / 2, static_cast<float>(photo_height) / 2);
        const float seen = fw / std::max(fh, 1.0f);
        // Trust the camera model only while it roughly agrees with what is seen.
        if (aspect > seen * 0.55f && aspect < seen * 1.8f) {
            float a = aspect;
            // Close to a standard sheet: use it exactly, so pages fill the PDF.
            for (const float s : {1.41421f, 1.29412f}) {
                if (std::fabs(a / s - 1) < 0.015f) a = s;
                if (std::fabs(a * s - 1) < 0.015f) a = 1 / s;
            }
            // Keep the better-resolved direction and scale the other one up.
            if (fw / fh < a) fw = fh * a;
            else fh = fw / a;
        }
        const double limit = static_cast<double>(photo_width) * photo_height;
        const double over = static_cast<double>(fw) * fh / limit;
        if (over > 1) {
            const float k = static_cast<float>(1 / std::sqrt(over));
            fw *= k;
            fh *= k;
        }
        w = std::max(1, static_cast<int>(std::lround(fw)));
        h = std::max(1, static_cast<int>(std::lround(fh)));
    }
    if (spec.turns & 1) std::swap(w, h);
    d.width = w;
    d.height = h;
    d.channels = photo_channels == 1 || filter_is_gray(spec.filter) ? 1 : 3;
    return d;
}

bool render_page(const ImageView& photo, const RenderSpec& spec, const MutableView& out) {
    if (photo.empty() || out.empty()) return false;
    const PageDims d = render_dims(photo.width, photo.height, photo.channels, spec);
    if (d.width != out.width || d.height != out.height || d.channels != out.channels) return false;
    if (!spec.has_quad && (out.channels == 3 || photo.channels == 1)) {
        rotate_into(photo, spec.turns, out);
    } else {
        Quad q = spec.quad;
        if (!spec.has_quad) {
            const float w = static_cast<float>(photo.width), h = static_cast<float>(photo.height);
            q = {{{0, 0}, {w, 0}, {w, h}, {0, h}}};
        }
        if (!warp_with_mesh(photo, perspective_mesh(q, out.width, out.height, spec.turns), out)) return false;
    }
    filter_in_place(out, spec.filter);
    return true;
}

}  // namespace aq
