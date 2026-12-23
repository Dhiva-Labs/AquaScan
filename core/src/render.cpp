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

// Makes a crop that can be drawn. Corners dragged across each other or onto
// one line do not describe a sheet; the box around them is shown instead.
// False only for coordinates that make no sense at all.
bool usable(RenderSpec* spec, int w, int h) {
    const float m = 4.0f * static_cast<float>(std::max(w, h));
    Quad& q = spec->quad;
    float x0 = m, y0 = m, x1 = -m, y1 = -m;
    for (const PointF& p : q.p) {
        if (!std::isfinite(p.x) || !std::isfinite(p.y) || std::fabs(p.x) > m || std::fabs(p.y) > m) return false;
        x0 = std::min(x0, p.x);
        y0 = std::min(y0, p.y);
        x1 = std::max(x1, p.x);
        y1 = std::max(y1, p.y);
    }
    if (quad_area(q) >= 4 && quad_is_convex(q)) return true;
    x1 = std::max(x1, x0 + 2);
    y1 = std::max(y1, y0 + 2);
    q = {{{x0, y0}, {x1, y0}, {x1, y1}, {x0, y1}}};
    spec->has_sides = false;
    return true;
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

namespace {

// Largest distance of a side from the straight line between its ends, as a
// share of its length.
float side_bow(const PointF* p) {
    const PointF a = p[0], b = p[kCurvePoints - 1];
    const float dx = b.x - a.x, dy = b.y - a.y, l2 = std::max(dx * dx + dy * dy, 1e-6f);
    float w = 0;
    for (int i = 1; i + 1 < kCurvePoints; ++i) w = std::max(w, std::fabs((p[i].x - a.x) * dy - (p[i].y - a.y) * dx) / l2);
    return w;
}

float side_length(const PointF* p) {
    float l = 0;
    for (int i = 1; i < kCurvePoints; ++i) l += std::hypot(p[i].x - p[i - 1].x, p[i].y - p[i - 1].y);
    return l;
}

float focal_px(const RenderSpec& spec, int w, int h) {
    return (spec.focal > 0.2f && spec.focal < 10.0f ? spec.focal : kTypicalFocal) * static_cast<float>(std::max(w, h));
}

// The flattening of a bent page, empty when the page is flat or its sides
// cannot be explained as a bent sheet.
SheetMap bent_sheet(int w, int h, const RenderSpec& spec) {
    if (!spec.has_quad || !spec.has_sides) return {};
    float bow = 0;
    for (const auto& side : spec.sides.p) {
        for (const PointF& p : side)
            if (!std::isfinite(p.x) || !std::isfinite(p.y)) return {};
        bow = std::max(bow, side_bow(side));
    }
    if (bow < 0.006f) return {};
    return flatten_sheet(spec.sides, w, h, focal_px(spec, w, h));
}

PageDims dims_with(int photo_width, int photo_height, int photo_channels, const RenderSpec& spec, const SheetMap& sheet) {
    PageDims d;
    if (photo_width <= 0 || photo_height <= 0) return d;
    int w = photo_width, h = photo_height;
    if (spec.has_quad) {
        const auto dist = [](PointF a, PointF b) { return std::hypot(a.x - b.x, a.y - b.y); };
        const PointF* p = spec.quad.p;
        float fw = std::max(dist(p[0], p[1]), dist(p[3], p[2]));
        float fh = std::max(dist(p[0], p[3]), dist(p[1], p[2]));
        float aspect;
        if (!sheet.empty()) {
            const auto& s = spec.sides.p;
            fw = std::max({fw, side_length(s[0]), side_length(s[2])});
            fh = std::max({fh, side_length(s[1]), side_length(s[3])});
            aspect = static_cast<float>(sheet.aspect);
        } else {
            aspect = sheet_aspect(spec.quad, focal_px(spec, photo_width, photo_height), static_cast<float>(photo_width) / 2,
                                  static_cast<float>(photo_height) / 2);
        }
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

}  // namespace

PageDims render_dims(int photo_width, int photo_height, int photo_channels, const RenderSpec& wanted) {
    if (photo_width <= 0 || photo_height <= 0) return {};
    RenderSpec spec = wanted;
    if (spec.has_quad && !usable(&spec, photo_width, photo_height)) return {};
    return dims_with(photo_width, photo_height, photo_channels, spec, bent_sheet(photo_width, photo_height, spec));
}

bool render_page(const ImageView& photo, const RenderSpec& wanted, const MutableView& out) {
    if (photo.empty() || out.empty()) return false;
    RenderSpec spec = wanted;
    if (spec.has_quad && !usable(&spec, photo.width, photo.height)) return false;
    const SheetMap sheet = bent_sheet(photo.width, photo.height, spec);
    const PageDims d = dims_with(photo.width, photo.height, photo.channels, spec, sheet);
    if (d.width != out.width || d.height != out.height || d.channels != out.channels) return false;
    if (!spec.has_quad && (out.channels == 3 || photo.channels == 1)) {
        rotate_into(photo, spec.turns, out);
    } else {
        Quad q = spec.quad;
        if (!spec.has_quad) {
            const float w = static_cast<float>(photo.width), h = static_cast<float>(photo.height);
            q = {{{0, 0}, {w, 0}, {w, h}, {0, h}}};
        }
        const WarpMesh mesh = sheet.empty() ? perspective_mesh(q, out.width, out.height, spec.turns) : sheet_mesh(sheet, out.width, out.height, spec.turns);
        if (!warp_with_mesh(photo, mesh, out)) return false;
    }
    filter_in_place(out, spec.filter);
    return true;
}

}  // namespace aq
