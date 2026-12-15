// SPDX-License-Identifier: GPL-3.0-or-later
#include "aquascan/detect.h"

#include <algorithm>
#include <cmath>
#include <vector>

#include "aquascan/geometry.h"
#include "aquascan/imgproc.h"

namespace aq {

namespace {

struct P {
    int x, y;
};

long long cross(const P& o, const P& a, const P& b) {
    return static_cast<long long>(a.x - o.x) * (b.y - o.y) - static_cast<long long>(a.y - o.y) * (b.x - o.x);
}

// Andrew's monotone chain. Returns the hull counter-clockwise (in math axes),
// without repeating the first point.
std::vector<P> convex_hull(std::vector<P> pts) {
    std::sort(pts.begin(), pts.end(), [](const P& a, const P& b) { return a.x < b.x || (a.x == b.x && a.y < b.y); });
    pts.erase(std::unique(pts.begin(), pts.end(), [](const P& a, const P& b) { return a.x == b.x && a.y == b.y; }),
              pts.end());
    if (pts.size() < 3) return pts;
    std::vector<P> h(2 * pts.size());
    size_t k = 0;
    for (size_t i = 0; i < pts.size(); ++i) {
        while (k >= 2 && cross(h[k - 2], h[k - 1], pts[i]) <= 0) --k;
        h[k++] = pts[i];
    }
    for (size_t i = pts.size() - 1, t = k + 1; i > 0; --i) {
        while (k >= t && cross(h[k - 2], h[k - 1], pts[i - 1]) <= 0) --k;
        h[k++] = pts[i - 1];
    }
    h.resize(k - 1);
    return h;
}

double polygon_area(const std::vector<P>& poly) {
    double a = 0;
    for (size_t i = 0; i < poly.size(); ++i) {
        const P& p = poly[i];
        const P& n = poly[(i + 1) % poly.size()];
        a += static_cast<double>(p.x) * n.y - static_cast<double>(n.x) * p.y;
    }
    return std::fabs(a) / 2;
}

double tri_area(const P& a, const P& b, const P& c) { return std::fabs(static_cast<double>(cross(a, b, c))) / 2; }

// Visvalingam simplification: drop the vertex that adds the least area until
// max_pts remain. Keeps sharp corners, removes the staircase of pixel hulls.
std::vector<P> simplify(std::vector<P> poly, size_t max_pts) {
    while (poly.size() > max_pts) {
        size_t best = 0;
        double best_a = 1e300;
        const size_t n = poly.size();
        for (size_t i = 0; i < n; ++i) {
            const double a = tri_area(poly[(i + n - 1) % n], poly[i], poly[(i + 1) % n]);
            if (a < best_a) { best_a = a; best = i; }
        }
        poly.erase(poly.begin() + static_cast<long>(best));
    }
    return poly;
}

double min_interior_angle_deg(const Quad& q) {
    double worst = 180;
    for (int i = 0; i < 4; ++i) {
        const PointF& a = q.p[(i + 3) % 4];
        const PointF& b = q.p[i];
        const PointF& c = q.p[(i + 1) % 4];
        const double ux = a.x - b.x, uy = a.y - b.y, vx = c.x - b.x, vy = c.y - b.y;
        const double nu = std::hypot(ux, uy), nv = std::hypot(vx, vy);
        if (nu < 1e-6 || nv < 1e-6) return 0;
        const double cosang = std::clamp((ux * vx + uy * vy) / (nu * nv), -1.0, 1.0);
        worst = std::min(worst, std::acos(cosang) * 180.0 / 3.14159265358979);
    }
    return worst;
}

}  // namespace

namespace {

// Share of points along each side of q that sit on an edge whose gradient
// runs across that side (within ~25 degrees). Checking direction stops dense
// texture from "supporting" any line drawn through it. Sides that run along
// the frame border count as supported: a page that fills the frame has no
// visible edge there.
struct EdgeMaps {
    const Image* thin;     // Canny output, 1 px wide
    const Image* blurred;  // gray image the edges came from
};

void edge_support(const EdgeMaps& m, const Quad& q, float* min_side, float* mean) {
    const Image& edges = *m.thin;
    const Image& g = *m.blurred;
    const int w = edges.width, h = edges.height;
    float total = 0, worst = 1;
    int border_sides = 0;
    const float cos_tol = 0.9f;  // cos(25 deg)
    for (int s = 0; s < 4; ++s) {
        const PointF a = q.p[s], b = q.p[(s + 1) % 4];
        const float border = 3;
        const bool on_border = (a.x <= border && b.x <= border) || (a.y <= border && b.y <= border) ||
                               (a.x >= w - 1 - border && b.x >= w - 1 - border) ||
                               (a.y >= h - 1 - border && b.y >= h - 1 - border);
        float frac = 1;
        border_sides += on_border;
        if (!on_border) {
            const float len = std::max(1e-3f, std::hypot(b.x - a.x, b.y - a.y));
            const float nx = -(b.y - a.y) / len, ny = (b.x - a.x) / len;  // side normal
            const int n = 48;
            int hits = 0;
            for (int i = 0; i < n; ++i) {
                // Skip the ends: corners are often rounded or occluded.
                const float t = 0.08f + 0.84f * (i + 0.5f) / n;
                const int x = static_cast<int>(a.x + (b.x - a.x) * t + 0.5f);
                const int y = static_cast<int>(a.y + (b.y - a.y) * t + 0.5f);
                bool hit = false;
                for (int dy = -2; dy <= 2 && !hit; ++dy)
                    for (int dx = -2; dx <= 2 && !hit; ++dx) {
                        const int xx = x + dx, yy = y + dy;
                        if (xx < 1 || yy < 1 || xx >= w - 1 || yy >= h - 1 || !edges.at(xx, yy)) continue;
                        const int gx = (g.at(xx + 1, yy - 1) + 2 * g.at(xx + 1, yy) + g.at(xx + 1, yy + 1)) -
                                       (g.at(xx - 1, yy - 1) + 2 * g.at(xx - 1, yy) + g.at(xx - 1, yy + 1));
                        const int gy = (g.at(xx - 1, yy + 1) + 2 * g.at(xx, yy + 1) + g.at(xx + 1, yy + 1)) -
                                       (g.at(xx - 1, yy - 1) + 2 * g.at(xx, yy - 1) + g.at(xx + 1, yy - 1));
                        const float gl = std::hypot(static_cast<float>(gx), static_cast<float>(gy));
                        if (gl < 1) continue;
                        if (std::fabs(gx * nx + gy * ny) / gl >= cos_tol) hit = true;
                    }
                hits += hit;
            }
            frac = static_cast<float>(hits) / n;
            // The page side must separate two different brightness levels
            // with the same sign along its length (paper vs table), which
            // random texture does not.
            const float cx = (q.p[0].x + q.p[1].x + q.p[2].x + q.p[3].x) / 4;
            const float cy = (q.p[0].y + q.p[1].y + q.p[2].y + q.p[3].y) / 4;
            const float mx = (a.x + b.x) / 2, my = (a.y + b.y) / 2;
            const float inward = ((cx - mx) * nx + (cy - my) * ny) >= 0 ? 1.0f : -1.0f;
            int pos = 0, neg = 0;
            const int samples = 24;
            for (int i = 0; i < samples; ++i) {
                const float t = 0.1f + 0.8f * (i + 0.5f) / samples;
                const float px = a.x + (b.x - a.x) * t, py = a.y + (b.y - a.y) * t;
                const int ix = static_cast<int>(px + inward * nx * 4 + 0.5f), iy = static_cast<int>(py + inward * ny * 4 + 0.5f);
                const int ox = static_cast<int>(px - inward * nx * 4 + 0.5f), oy = static_cast<int>(py - inward * ny * 4 + 0.5f);
                if (ix < 0 || iy < 0 || ix >= w || iy >= h || ox < 0 || oy < 0 || ox >= w || oy >= h) continue;
                const int d = static_cast<int>(g.at(ix, iy)) - static_cast<int>(g.at(ox, oy));
                if (d >= 6) ++pos;
                else if (d <= -6) ++neg;
            }
            const float consistent = static_cast<float>(std::max(pos, neg)) / samples;
            frac = std::min(frac, consistent);
        }
        worst = std::min(worst, frac);
        total += frac;
    }
    *min_side = worst;
    *mean = total / 4;
    // A "page" bounded mostly by the frame is just the frame: no detection.
    if (border_sides > 2) *min_side = *mean = 0;
}

struct Candidate {
    Quad quad;
    double score = 0;
    float confidence = 0;
};

// Finds the best page-like quadrilateral in one edge map.
Candidate best_in_edges(const Image& edges, const EdgeMaps& maps, const DetectOptions& opt) {
    const int w = edges.width, h = edges.height;
    const double frame_area = static_cast<double>(w) * h;
    std::vector<int> label(static_cast<size_t>(w) * h, -1);
    std::vector<int> stack;
    std::vector<P> comp;
    Candidate best;
    int next_label = 0;

    for (int sy = 0; sy < h; ++sy) {
        for (int sx = 0; sx < w; ++sx) {
            const size_t si = static_cast<size_t>(sy) * w + sx;
            if (edges.data[si] == 0 || label[si] >= 0) continue;
            const int lab = next_label++;
            comp.clear();
            stack.clear();
            stack.push_back(static_cast<int>(si));
            label[si] = lab;
            int minx = sx, maxx = sx, miny = sy, maxy = sy;
            while (!stack.empty()) {
                const int i = stack.back();
                stack.pop_back();
                const int x = i % w, y = i / w;
                comp.push_back({x, y});
                minx = std::min(minx, x); maxx = std::max(maxx, x);
                miny = std::min(miny, y); maxy = std::max(maxy, y);
                for (int dy = -1; dy <= 1; ++dy)
                    for (int dx = -1; dx <= 1; ++dx) {
                        const int xx = x + dx, yy = y + dy;
                        if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue;
                        const size_t j = static_cast<size_t>(yy) * w + xx;
                        if (edges.data[j] && label[j] < 0) {
                            label[j] = lab;
                            stack.push_back(static_cast<int>(j));
                        }
                    }
            }
            const double bbox_area = static_cast<double>(maxx - minx + 1) * (maxy - miny + 1);
            if (bbox_area < opt.min_area_ratio * frame_area) continue;

            std::vector<P> hull = convex_hull(comp);
            if (hull.size() < 4) continue;
            const double hull_area = polygon_area(hull);
            if (hull_area < opt.min_area_ratio * frame_area) continue;
            hull = simplify(hull, 32);

            // Largest-area quadrilateral on hull vertices (n <= 32: at most
            // ~36k combinations).
            const size_t n = hull.size();
            double qa = -1;
            size_t bi = 0, bj = 1, bk = 2, bl = 3;
            for (size_t i = 0; i < n; ++i)
                for (size_t j = i + 1; j < n; ++j)
                    for (size_t k = j + 1; k < n; ++k)
                        for (size_t l = k + 1; l < n; ++l) {
                            const double a = tri_area(hull[i], hull[j], hull[k]) + tri_area(hull[i], hull[k], hull[l]);
                            if (a > qa) { qa = a; bi = i; bj = j; bk = k; bl = l; }
                        }
            const double coverage = qa / hull_area;
            if (coverage < 0.85) continue;  // outline is not a quadrilateral
            const PointF pts[4] = {
                {static_cast<float>(hull[bi].x), static_cast<float>(hull[bi].y)},
                {static_cast<float>(hull[bj].x), static_cast<float>(hull[bj].y)},
                {static_cast<float>(hull[bk].x), static_cast<float>(hull[bk].y)},
                {static_cast<float>(hull[bl].x), static_cast<float>(hull[bl].y)},
            };
            const Quad q = order_corners(pts);
            if (!quad_is_convex(q) || min_interior_angle_deg(q) < 35) continue;
            float side_min = 0, side_mean = 0;
            edge_support(maps, q, &side_min, &side_mean);
            if (side_min < 0.5f || side_mean < 0.7f) continue;  // texture blob, not a page
            const double score = (qa / frame_area) * side_mean;
            if (score > best.score) {
                best.score = score;
                best.quad = q;
                best.confidence = static_cast<float>(
                    std::clamp(0.5 * side_mean + 0.5 * (coverage - 0.85) / 0.15, 0.0, 1.0));
            }
        }
    }
    return best;
}

struct Line {
    float theta;  // normal angle in radians, [0, pi)
    float rho;    // signed distance from the origin
    int votes;
};

bool intersect(const Line& a, const Line& b, PointF* out) {
    const double ca = std::cos(a.theta), sa = std::sin(a.theta);
    const double cb = std::cos(b.theta), sb = std::sin(b.theta);
    const double det = ca * sb - sa * cb;
    if (std::fabs(det) < 1e-6) return false;
    out->x = static_cast<float>((a.rho * sb - b.rho * sa) / det);
    out->y = static_cast<float>((ca * b.rho - cb * a.rho) / det);
    return true;
}

// Hough transform candidates: strong straight lines in two families (mostly
// horizontal, mostly vertical), combined pairwise into quads. Works when the
// page outline touches clutter, which defeats the outline-tracing path.
Candidate best_from_lines(const Image& thin, const EdgeMaps& maps, const DetectOptions& opt) {
    const int w = thin.width, h = thin.height;
    const int n_theta = 180;
    const int max_rho = static_cast<int>(std::ceil(std::hypot(w, h)));
    const int n_rho = 2 * max_rho + 1;
    std::vector<float> cs(n_theta), sn(n_theta);
    for (int t = 0; t < n_theta; ++t) {
        const double th = t * 3.14159265358979 / n_theta;
        cs[t] = static_cast<float>(std::cos(th));
        sn[t] = static_cast<float>(std::sin(th));
    }
    // Each edge pixel votes only near its own gradient direction (+-4 deg).
    // This keeps text and texture from flooding the accumulator.
    const Image& g = *maps.blurred;
    std::vector<int> acc(static_cast<size_t>(n_theta) * n_rho, 0);
    for (int y = 1; y < h - 1; ++y) {
        const uint8_t* r = thin.row(y);
        for (int x = 1; x < w - 1; ++x) {
            if (!r[x]) continue;
            const int gx = (g.at(x + 1, y - 1) + 2 * g.at(x + 1, y) + g.at(x + 1, y + 1)) -
                           (g.at(x - 1, y - 1) + 2 * g.at(x - 1, y) + g.at(x - 1, y + 1));
            const int gy = (g.at(x - 1, y + 1) + 2 * g.at(x, y + 1) + g.at(x + 1, y + 1)) -
                           (g.at(x - 1, y - 1) + 2 * g.at(x, y - 1) + g.at(x + 1, y - 1));
            if (gx == 0 && gy == 0) continue;
            double ang = std::atan2(static_cast<double>(gy), static_cast<double>(gx));
            if (ang < 0) ang += 3.14159265358979;
            const int t0 = static_cast<int>(std::lround(ang * n_theta / 3.14159265358979)) % n_theta;
            for (int dt = -4; dt <= 4; ++dt) {
                const int t = (t0 + dt + n_theta) % n_theta;
                const int rho = static_cast<int>(std::lround(x * cs[t] + y * sn[t])) + max_rho;
                acc[static_cast<size_t>(t) * n_rho + rho]++;
            }
        }
    }
    // Peaks per family (mostly vertical lines: normal near 0/180 deg; mostly
    // horizontal: near 90), strongest first, at least 8 deg / 8 px apart.
    const int min_votes = std::max(12, std::min(w, h) / 6);
    auto peaks = [&](bool vertical_family) {
        std::vector<Line> out;
        for (int iter = 0; iter < 14; ++iter) {
            int best_v = min_votes - 1, bt = -1, br = -1;
            for (int t = 0; t < n_theta; ++t) {
                const bool is_vert = t < n_theta / 4 || t >= 3 * n_theta / 4;
                if (is_vert != vertical_family) continue;
                for (int rr = 0; rr < n_rho; ++rr) {
                    const int v = acc[static_cast<size_t>(t) * n_rho + rr];
                    if (v > best_v) { best_v = v; bt = t; br = rr; }
                }
            }
            if (bt < 0) break;
            out.push_back({bt * 3.14159265f / n_theta, static_cast<float>(br - max_rho), best_v});
            // Suppress the neighbourhood (theta wraps around with rho negated).
            for (int dt = -8; dt <= 8; ++dt) {
                int t = bt + dt, rc = br;
                if (t < 0) { t += n_theta; rc = n_rho - 1 - br; }
                if (t >= n_theta) { t -= n_theta; rc = n_rho - 1 - br; }
                for (int dr = -8; dr <= 8; ++dr) {
                    const int rr = rc + dr;
                    if (rr >= 0 && rr < n_rho) acc[static_cast<size_t>(t) * n_rho + rr] = 0;
                }
            }
        }
        return out;
    };
    const std::vector<Line> vert = peaks(true);
    const std::vector<Line> horiz = peaks(false);
    const double frame_area = static_cast<double>(w) * h;
    const float margin = 0.08f * std::max(w, h);
    // Geometry first (cheap), then edge checks from the largest quad down,
    // stopping once no remaining quad could beat the best score.
    std::vector<std::pair<double, Quad>> quads;
    for (size_t a = 0; a < horiz.size(); ++a)
        for (size_t b = a + 1; b < horiz.size(); ++b)
            for (size_t c = 0; c < vert.size(); ++c)
                for (size_t d = c + 1; d < vert.size(); ++d) {
                    PointF pts[4];
                    if (!intersect(horiz[a], vert[c], &pts[0]) || !intersect(horiz[a], vert[d], &pts[1]) ||
                        !intersect(horiz[b], vert[d], &pts[2]) || !intersect(horiz[b], vert[c], &pts[3]))
                        continue;
                    bool in_frame = true;
                    for (const PointF& p : pts)
                        if (p.x < -margin || p.y < -margin || p.x > w + margin || p.y > h + margin) in_frame = false;
                    if (!in_frame) continue;
                    const Quad q = order_corners(pts);
                    if (!quad_is_convex(q) || min_interior_angle_deg(q) < 35) continue;
                    const double area = quad_area(q);
                    if (area < opt.min_area_ratio * frame_area) continue;
                    quads.emplace_back(area, q);
                }
    std::sort(quads.begin(), quads.end(), [](const auto& x, const auto& y) { return x.first > y.first; });
    Candidate best;
    for (const auto& [area, q] : quads) {
        if (area / frame_area <= best.score) break;  // side_mean <= 1
        float side_min = 0, side_mean = 0;
        edge_support(maps, q, &side_min, &side_mean);
        if (side_min < 0.6f || side_mean < 0.75f) continue;
        const double score = (area / frame_area) * side_mean;
        if (score > best.score) {
            best.score = score;
            best.quad = q;
            best.confidence = std::clamp(side_mean, 0.0f, 1.0f);
        }
    }
    return best;
}

}  // namespace

DetectResult detect_document(const Image& img, const DetectOptions& opt) {
    DetectResult res;
    if (img.empty()) return res;

    float scale = 1;
    const Image small = resize_to_max(img, opt.work_size, &scale);
    const Image gray = to_gray(small);

    // A few cheap passes. Text inside the page has the strongest gradients,
    // so lenient passes are needed for faint page borders; heavier blur and
    // stricter passes silence textured tables and carpets.
    struct Pass { float sigma, strictness; };
    const Pass passes[] = {{1.4f, 1.0f}, {2.0f, 0.5f}, {2.0f, 0.3f}, {2.5f, 1.8f}};
    Candidate best;
    for (const Pass& p : passes) {
        const Image blurred = gaussian_blur(gray, p.sigma);
        const Image thin = canny_auto(blurred, p.strictness);
        const Image edges = dilate(thin, 1);
        const EdgeMaps maps{&thin, &blurred};
        // Prefer the earliest (sharpest) pass unless a later one is clearly better.
        const Candidate c = best_in_edges(edges, maps, opt);
        if (c.score > best.score * 1.05) best = c;
        const Candidate l = best_from_lines(thin, maps, opt);
        if (l.score > best.score * 1.05) best = l;
    }
    if (best.score <= 0) return res;

    // Map back to input coordinates. The dilated outline sits about one
    // pixel outside the true edge; pull each corner 1 px toward the centre.
    Quad q = best.quad;
    PointF c{0, 0};
    for (const PointF& p : q.p) { c.x += p.x / 4; c.y += p.y / 4; }
    for (PointF& p : q.p) {
        const float dx = c.x - p.x, dy = c.y - p.y;
        const float len = std::max(1e-3f, std::hypot(dx, dy));
        p.x = (p.x + 0.5f + dx / len) / scale;
        p.y = (p.y + 0.5f + dy / len) / scale;
        p.x = std::clamp(p.x, 0.0f, static_cast<float>(img.width));
        p.y = std::clamp(p.y, 0.0f, static_cast<float>(img.height));
    }
    res.found = true;
    res.quad = q;
    res.confidence = best.confidence;
    return res;
}

}  // namespace aq
