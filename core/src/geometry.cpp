// SPDX-License-Identifier: GPL-3.0-or-later
#include "aquascan/geometry.h"

#include <algorithm>
#include <cmath>

namespace aq {

PointF Homography::apply(PointF p) const {
    const double w = m[6] * p.x + m[7] * p.y + m[8];
    const double x = (m[0] * p.x + m[1] * p.y + m[2]) / w;
    const double y = (m[3] * p.x + m[4] * p.y + m[5]) / w;
    return {static_cast<float>(x), static_cast<float>(y)};
}

bool solve_homography(const PointF src[4], const PointF dst[4], Homography* out) {
    // Eight equations, eight unknowns (h22 = 1). Gaussian elimination with
    // partial pivoting on an 8x9 augmented matrix.
    double a[8][9];
    for (int i = 0; i < 4; ++i) {
        const double x = src[i].x, y = src[i].y, u = dst[i].x, v = dst[i].y;
        double* r0 = a[2 * i];
        double* r1 = a[2 * i + 1];
        r0[0] = x; r0[1] = y; r0[2] = 1; r0[3] = 0; r0[4] = 0; r0[5] = 0; r0[6] = -u * x; r0[7] = -u * y; r0[8] = u;
        r1[0] = 0; r1[1] = 0; r1[2] = 0; r1[3] = x; r1[4] = y; r1[5] = 1; r1[6] = -v * x; r1[7] = -v * y; r1[8] = v;
    }
    for (int col = 0; col < 8; ++col) {
        int piv = col;
        for (int r = col + 1; r < 8; ++r)
            if (std::fabs(a[r][col]) > std::fabs(a[piv][col])) piv = r;
        if (std::fabs(a[piv][col]) < 1e-10) return false;
        if (piv != col)
            for (int k = 0; k < 9; ++k) std::swap(a[piv][k], a[col][k]);
        for (int r = 0; r < 8; ++r) {
            if (r == col) continue;
            const double f = a[r][col] / a[col][col];
            if (f == 0) continue;
            for (int k = col; k < 9; ++k) a[r][k] -= f * a[col][k];
        }
    }
    for (int i = 0; i < 8; ++i) out->m[i] = a[i][8] / a[i][i];
    out->m[8] = 1;
    return true;
}

Quad order_corners(const PointF pts[4]) {
    // Sort around the centroid by angle, then rotate so the corner with the
    // smallest x + y comes first. Robust for rotated and skewed quads.
    PointF c{0, 0};
    for (int i = 0; i < 4; ++i) { c.x += pts[i].x / 4; c.y += pts[i].y / 4; }
    PointF s[4] = {pts[0], pts[1], pts[2], pts[3]};
    std::sort(s, s + 4, [&](const PointF& a, const PointF& b) {
        return std::atan2(a.y - c.y, a.x - c.x) < std::atan2(b.y - c.y, b.x - c.x);
    });
    // atan2 with y down sorts clockwise on screen: TL, TR, BR, BL order once
    // started at the right corner.
    int first = 0;
    float best = s[0].x + s[0].y;
    for (int i = 1; i < 4; ++i)
        if (s[i].x + s[i].y < best) { best = s[i].x + s[i].y; first = i; }
    Quad q;
    for (int i = 0; i < 4; ++i) q.p[i] = s[(first + i) % 4];
    return q;
}

static float dist(PointF a, PointF b) { return std::hypot(a.x - b.x, a.y - b.y); }

void quad_output_size(const Quad& q, int* w, int* h) {
    const float top = dist(q.p[0], q.p[1]), bottom = dist(q.p[3], q.p[2]);
    const float left = dist(q.p[0], q.p[3]), right = dist(q.p[1], q.p[2]);
    *w = std::max(1, static_cast<int>(std::lround(std::max(top, bottom))));
    *h = std::max(1, static_cast<int>(std::lround(std::max(left, right))));
}

double quad_area(const Quad& q) {
    double a = 0;
    for (int i = 0; i < 4; ++i) {
        const PointF& p = q.p[i];
        const PointF& n = q.p[(i + 1) % 4];
        a += static_cast<double>(p.x) * n.y - static_cast<double>(n.x) * p.y;
    }
    return std::fabs(a) / 2;
}

bool quad_is_convex(const Quad& q) {
    int sign = 0;
    for (int i = 0; i < 4; ++i) {
        const PointF& a = q.p[i];
        const PointF& b = q.p[(i + 1) % 4];
        const PointF& c = q.p[(i + 2) % 4];
        const double cross = static_cast<double>(b.x - a.x) * (c.y - b.y) - static_cast<double>(b.y - a.y) * (c.x - b.x);
        const int s = cross > 0 ? 1 : (cross < 0 ? -1 : 0);
        if (s == 0) return false;
        if (sign == 0) sign = s;
        else if (s != sign) return false;
    }
    return true;
}

Image warp_perspective(const Image& src, const Quad& q, int out_w, int out_h) {
    if (src.empty() || out_w <= 0 || out_h <= 0) return {};
    const PointF dst[4] = {{0, 0}, {static_cast<float>(out_w), 0},
                           {static_cast<float>(out_w), static_cast<float>(out_h)}, {0, static_cast<float>(out_h)}};
    Homography h;  // output -> source
    if (!solve_homography(dst, q.p, &h)) return {};
    Image out(out_w, out_h, src.channels);
    const int ch = src.channels;
    const float maxx = static_cast<float>(src.width - 1), maxy = static_cast<float>(src.height - 1);
    for (int y = 0; y < out_h; ++y) {
        uint8_t* d = out.row(y);
        const double py = y + 0.5;
        for (int x = 0; x < out_w; ++x) {
            const double px = x + 0.5;
            const double w = h.m[6] * px + h.m[7] * py + h.m[8];
            float sx = static_cast<float>((h.m[0] * px + h.m[1] * py + h.m[2]) / w) - 0.5f;
            float sy = static_cast<float>((h.m[3] * px + h.m[4] * py + h.m[5]) / w) - 0.5f;
            sx = std::clamp(sx, 0.0f, maxx);
            sy = std::clamp(sy, 0.0f, maxy);
            const int x0 = static_cast<int>(sx), y0 = static_cast<int>(sy);
            const int x1 = std::min(x0 + 1, src.width - 1), y1 = std::min(y0 + 1, src.height - 1);
            const float wx = sx - x0, wy = sy - y0;
            const uint8_t* r0 = src.row(y0);
            const uint8_t* r1 = src.row(y1);
            for (int c = 0; c < ch; ++c) {
                const float v = (r0[x0 * ch + c] * (1 - wx) + r0[x1 * ch + c] * wx) * (1 - wy) +
                                (r1[x0 * ch + c] * (1 - wx) + r1[x1 * ch + c] * wx) * wy;
                d[x * ch + c] = static_cast<uint8_t>(v + 0.5f);
            }
        }
    }
    return out;
}

}  // namespace aq
