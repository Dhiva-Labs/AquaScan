// SPDX-License-Identifier: GPL-3.0-or-later
#include "aquascan/pagenet.h"

#include <algorithm>
#include <cmath>
#include <vector>

#include "aquascan/geometry.h"
#include "aquascan/imgproc.h"

namespace aq {

namespace {

constexpr int MW = kMapWidth, MH = kMapHeight;

struct V {
    double x = 0, y = 0;
};
V operator+(V a, V b) { return {a.x + b.x, a.y + b.y}; }
V operator-(V a, V b) { return {a.x - b.x, a.y - b.y}; }
V operator*(V a, double k) { return {a.x * k, a.y * k}; }
double dot(V a, V b) { return a.x * b.x + a.y * b.y; }
double cross(V a, V b) { return a.x * b.y - a.y * b.x; }
double len(V a) { return std::hypot(a.x, a.y); }

// Outline of the page mask, clockwise on screen, in map pixels.
struct Ring {
    std::vector<V> p;
    enum : uint8_t { SEEN = 0, BORDER = 1, GUESS = 2, HIDDEN = 3 };
    std::vector<uint8_t> cut;  // SEEN, on the photo's border, continued beyond it, or under a finger
    int size() const { return static_cast<int>(p.size()); }
};

// Largest connected area of the mask, by summed probability.
std::vector<uint8_t> largest_area(const float* m, double* sum, int* count) {
    std::vector<int> label(static_cast<size_t>(MW) * MH, 0);
    std::vector<int> stack;
    int best = 0, next = 0;
    *sum = 0;
    *count = 0;
    for (int s = 0; s < MW * MH; ++s) {
        if (label[s] || !(m[s] > 0.5f)) continue;
        ++next;
        double total = 0;
        int n = 0;
        stack.push_back(s);
        label[s] = next;
        while (!stack.empty()) {
            const int i = stack.back();
            stack.pop_back();
            total += m[i];
            ++n;
            const int x = i % MW, y = i / MW;
            const int nb[4] = {x > 0 ? i - 1 : -1, x + 1 < MW ? i + 1 : -1, y > 0 ? i - MW : -1, y + 1 < MH ? i + MW : -1};
            for (int j : nb)
                if (j >= 0 && !label[j] && m[j] > 0.5f) { label[j] = next; stack.push_back(j); }
        }
        if (total > *sum) { *sum = total; *count = n; best = next; }
    }
    std::vector<uint8_t> in(label.size());
    for (size_t i = 0; i < in.size(); ++i) in[i] = best && label[i] == best;
    return in;
}

// Walks along the pixel edges around the area and places every point where
// the probability crosses one half.
Ring trace(const float* m, const std::vector<uint8_t>& in) {
    auto inside = [&](int x, int y) { return x >= 0 && y >= 0 && x < MW && y < MH && in[static_cast<size_t>(y) * MW + x]; };
    auto prob = [&](int x, int y) { return x >= 0 && y >= 0 && x < MW && y < MH ? static_cast<double>(m[y * MW + x]) : 0.0; };
    Ring r;
    int sx = -1, sy = -1;
    for (int i = 0; i < MW * MH && sx < 0; ++i)
        if (in[i]) { sx = i % MW; sy = i / MW; }
    if (sx < 0) return r;
    // The area is on the right-hand side of the walk.
    static const int dx[4] = {1, 0, -1, 0}, dy[4] = {0, 1, 0, -1};
    // Pixel ahead on the left and right of a vertex for each direction.
    static const int lx[4] = {0, 0, -1, -1}, ly[4] = {-1, 0, 0, -1};
    static const int rx[4] = {0, -1, -1, 0}, ry[4] = {0, 0, -1, -1};
    int x = sx, y = sy, d = 0;
    for (int guard = 0; guard < 4 * MW * MH; ++guard) {
        const int ix = x + rx[d], iy = y + ry[d], ox = x + lx[d], oy = y + ly[d];
        const double pi = prob(ix, iy), po = std::min(prob(ox, oy), 0.5);
        const double t = std::clamp((pi - 0.5) / std::max(pi - po, 1e-6), 0.0, 1.0);
        r.p.push_back({ix + 0.5 + (ox - ix) * t, iy + 0.5 + (oy - iy) * t});
        r.cut.push_back(ox < 0 || oy < 0 || ox >= MW || oy >= MH);
        x += dx[d];
        y += dy[d];
        if (!inside(x + rx[d], y + ry[d])) d = (d + 1) & 3;
        else if (inside(x + lx[d], y + ly[d])) d = (d + 3) & 3;
        if (x == sx && y == sy && d == 0) break;
    }
    // Evens out the staircase of the pixel grid.
    const int n = r.size();
    std::vector<V> s(r.p);
    for (int i = 0; i < n; ++i) {
        const int a = (i + n - 1) % n, b = (i + 1) % n;
        if (!r.cut[i] && !r.cut[a] && !r.cut[b]) s[i] = r.p[a] * 0.25 + r.p[i] * 0.5 + r.p[b] * 0.25;
    }
    r.p = s;
    return r;
}

V crossing(V a, V da, V b, V db, bool* ok) {
    const double c = cross(da, db);
    *ok = std::fabs(c) > 0.17 * len(da) * len(db);  // steeper than about 10 degrees
    return *ok ? a + da * (cross(b - a, db) / c) : a;
}

struct Peak {
    V at;
    double heat;
};

// How far a point lies inside the photo.
double depth(V p) { return std::min(std::min(p.x, MW - p.x), std::min(p.y, MH - p.y)); }

// A corner that the network sees right at the photo's border is a corner, even
// if the sides, which can curl there, seem to meet further out. But two straight
// sides with a longer piece of the border between them do meet outside.
constexpr double kAtBorder = 3, kClear = 0.65, kLongCut = 8;

// Where the photo's border cuts off a corner of the page, continues the two
// sides until they meet outside. The new corners are added to `corners`.
Ring extend_corners(const Ring& in, std::vector<Peak>* corners) {
    const int n = in.size();
    int first = -1;
    for (int i = 0; i < n && first < 0; ++i)
        if (!in.cut[i] && in.cut[(i + 1) % n]) first = i;
    if (first < 0) return in;
    Ring out;
    auto direction = [&](int from, int step, V* at, V* dir) {
        // The outline just before (or after) the border; it bends towards the
        // border in its last points.
        V a{}, b{};
        int c = 0;
        for (int k = 0; k < 14; ++k) {
            const int q = ((from + step * k) % n + n) % n;
            if (in.cut[q]) break;
            if (k >= 2 && k < 6) a = a + in.p[q];
            if (k >= 10) b = b + in.p[q];
            ++c;
        }
        if (c < 14) return false;
        a = a * 0.25;
        b = b * 0.25;
        *at = a;
        *dir = a - b;
        return len(*dir) > 2;
    };
    // Whether the side is straight from the border on, up to the next corner.
    const auto straight = [&](int from, int step) {
        std::vector<V> side;
        for (int k = 2; k < std::min(n, 60); ++k) {
            const int q = ((from + step * k) % n + n) % n;
            if (in.cut[q]) break;
            if (k >= 8 && std::any_of(corners->begin(), corners->end(), [&](const Peak& c) { return len(c.at - in.p[q]) < 5; })) break;
            side.push_back(in.p[q]);
        }
        if (side.size() < 20) return false;
        const V d = side.back() - side[0];
        return std::all_of(side.begin(), side.end(), [&](V p) { return std::fabs(cross(d, p - side[0])) < len(d); });
    };
    for (int k = 0; k < n;) {
        const int i = (first + k) % n;
        out.p.push_back(in.p[i]);
        out.cut.push_back(in.cut[i]);
        ++k;
        if (in.cut[i] || k >= n || !in.cut[(first + k) % n]) continue;
        int run = 0;
        while (run < n && in.cut[(first + k + run) % n]) ++run;
        V pa, da, pb, db;
        if (run < n && direction(i, -1, &pa, &da) && direction((first + k + run) % n, 1, &pb, &db)) {
            bool ok;
            V x = crossing(pa, da, pb, db, &ok);
            const double ox = std::max(-x.x, x.x - MW), oy = std::max(-x.y, x.y - MH);
            const bool ahead = dot(x - pa, da) > 0 && dot(x - pb, db) > 0;
            // Two halves of one side that bulges out of the photo meet head-on.
            const bool one_side = dot(da, db) < -0.8 * len(da) * len(db);
            if (ok && ahead && !one_side && std::max(ox, oy) > -1.5 && ox < 0.14 * MW && oy < 0.14 * MH) {
                const V a = in.p[i], b = in.p[(first + k + run) % n];
                const bool outside = len(a - b) > kLongCut && straight(i, -1) && straight((first + k + run) % n, 1);
                const Peak* seen = nullptr;
                for (Peak& c : *corners) {
                    if (c.heat < kClear || depth(c.at) >= kAtBorder || len(x - c.at) < kAtBorder || (seen && seen->heat >= c.heat)) continue;
                    bool here = false;
                    for (int q = -1; q <= run && !here; ++q) here = len(in.p[(first + k + q) % n] - c.at) < kAtBorder;
                    if (!here) continue;
                    if (outside) c.heat = 0.5;  // only where the side leaves the photo
                    else seen = &c;
                }
                if (seen) x = seen->at;
                const int na = std::max(1, static_cast<int>(len(x - a))), nb = std::max(1, static_cast<int>(len(b - x)));
                for (int q = 1; q <= na; ++q) { out.p.push_back(a + (x - a) * (static_cast<double>(q) / na)); out.cut.push_back(Ring::GUESS); }
                if (!seen) corners->push_back({x, 0.5});
                for (int q = 1; q < nb; ++q) { out.p.push_back(x + (b - x) * (static_cast<double>(q) / nb)); out.cut.push_back(Ring::GUESS); }
                k += run;
            }
        }
        while (k < n && in.cut[(first + k) % n]) {
            const int q = (first + k) % n;
            out.p.push_back(in.p[q]);
            out.cut.push_back(Ring::BORDER);
            ++k;
        }
    }
    return out;
}

std::vector<Peak> corner_peaks(const float* c) {
    std::vector<Peak> out;
    for (int y = 0; y < MH; ++y)
        for (int x = 0; x < MW; ++x) {
            const float v = c[y * MW + x];
            if (!(v > 0.2f)) continue;
            bool top = true;
            for (int j = -2; j <= 2 && top; ++j)
                for (int i = -2; i <= 2; ++i) {
                    const int u = x + i, w = y + j;
                    if (u < 0 || w < 0 || u >= MW || w >= MH || (!i && !j)) continue;
                    const float o = c[w * MW + u];
                    if (o > v || (o == v && (j < 0 || (!j && i < 0)))) { top = false; break; }
                }
            if (!top) continue;
            double sw = 0, px = 0, py = 0;
            for (int j = -2; j <= 2; ++j)
                for (int i = -2; i <= 2; ++i) {
                    const int u = x + i, w = y + j;
                    if (u < 0 || w < 0 || u >= MW || w >= MH) continue;
                    const double k = std::max(0.0f, c[w * MW + u]);
                    sw += k;
                    px += k * (u + 0.5);
                    py += k * (w + 0.5);
                }
            out.push_back({{px / sw, py / sw}, v});
        }
    std::sort(out.begin(), out.end(), [](const Peak& a, const Peak& b) { return a.heat > b.heat; });
    if (out.size() > 8) out.resize(8);
    return out;
}

// Keeps the k most prominent vertices of the ring (Visvalingam).
std::vector<int> prominent(const Ring& r, int k) {
    std::vector<int> v;
    const int n = r.size();
    const int skip = std::max(1, n / 200);
    for (int i = 0; i < n; i += skip) v.push_back(i);
    while (static_cast<int>(v.size()) > k) {
        const size_t m = v.size();
        size_t best = 0;
        double low = 1e300;
        for (size_t i = 0; i < m; ++i) {
            const V a = r.p[v[(i + m - 1) % m]], b = r.p[v[i]], c = r.p[v[(i + 1) % m]];
            const double area = std::fabs(cross(b - a, c - a));
            if (area < low) { low = area; best = i; }
        }
        v.erase(v.begin() + static_cast<long>(best));
    }
    return v;
}

// Least squares polynomial y(t), t in 0..1, of up to degree 4.
struct Poly {
    double c[5] = {0, 0, 0, 0, 0};
    int n = 0;
    double at(double t) const {
        double v = 0;
        for (int i = n - 1; i >= 0; --i) v = v * t + c[i];
        return v;
    }
    double slope(double t) const {
        double v = 0;
        for (int i = n - 1; i >= 1; --i) v = v * t + c[i] * i;
        return v;
    }
};

class Fit {
public:
    explicit Fit(int terms) : n_(terms) {}
    void add(double t, double y, double w) {
        double p[9];
        p[0] = w;
        for (int i = 1; i < 2 * n_ - 1; ++i) p[i] = p[i - 1] * t;
        for (int i = 0; i < 2 * n_ - 1; ++i) s_[i] += p[i];
        for (int i = 0; i < n_; ++i) b_[i] += p[i] * y;
    }
    Poly solve() const {
        double a[5][6];
        for (int i = 0; i < n_; ++i) {
            for (int j = 0; j < n_; ++j) a[i][j] = s_[i + j] + (i == j ? 1e-7 * (s_[0] + 1e-9) : 0);
            a[i][n_] = b_[i];
        }
        for (int i = 0; i < n_; ++i) {
            int p = i;
            for (int j = i + 1; j < n_; ++j)
                if (std::fabs(a[j][i]) > std::fabs(a[p][i])) p = j;
            if (std::fabs(a[p][i]) < 1e-14) return {};
            if (p != i) std::swap_ranges(a[i], a[i] + n_ + 1, a[p]);
            for (int j = i + 1; j < n_; ++j) {
                const double f = a[j][i] / a[i][i];
                for (int k = i; k <= n_; ++k) a[j][k] -= f * a[i][k];
            }
        }
        Poly r;
        r.n = n_;
        for (int i = n_ - 1; i >= 0; --i) {
            double v = a[i][n_];
            for (int k = i + 1; k < n_; ++k) v -= a[i][k] * r.c[k];
            r.c[i] = v / a[i][i];
        }
        return r;
    }

private:
    int n_;
    double s_[9] = {0, 0, 0, 0, 0, 0, 0, 0, 0};
    double b_[5] = {0, 0, 0, 0, 0};
};

// A side as a curve over its chord a -> b: position = a + (b - a) t + n y(t).
struct Curve {
    V a, b;
    Poly y;
    V normal() const {
        const V d = b - a;
        const double l = std::max(len(d), 1e-9);
        return {d.y / l, -d.x / l};  // points out of a page walked clockwise
    }
    V at(double t) const { return a + (b - a) * t + normal() * y.at(t); }
};

struct Seg {
    double cost = 0;
    int real = 0, cut = 0;
};

// Is there a finger at this point of the maps or within `reach` pixels of it?
bool skin_near(const float* hand, V p, int reach, float sure = 0.3f) {
    const int x = static_cast<int>(std::floor(p.x)), y = static_cast<int>(std::floor(p.y));
    for (int v = std::max(0, y - reach); v <= std::min(MH - 1, y + reach); ++v)
        for (int u = std::max(0, x - reach); u <= std::min(MW - 1, x + reach); ++u)
            if (hand[v * MW + u] > sure) return true;
    return false;
}

// Marks the points under a finger. There the network can only guess where the
// page ends, and the guess often bulges or cuts off the corner.
void mark_hidden(const float* hand, Ring* r) {
    for (int i = 0; i < r->size(); ++i)
        if (r->cut[i] == Ring::SEEN && skin_near(hand, r->p[i], 2, 0.4f)) r->cut[i] = Ring::HIDDEN;
}

// Where a finger covers a corner, continues the two sides until they meet
// under it. The new corners are added to `corners`.
Ring uncover_corners(const Ring& in, const float* hand, std::vector<Peak>* corners) {
    const int n = in.size();
    int first = -1;
    for (int i = 0; i < n && first < 0; ++i)
        if (in.cut[i] != Ring::HIDDEN && in.cut[(i + 1) % n] == Ring::HIDDEN) first = i;
    if (first < 0) return in;
    // The way the outline goes next to the finger.
    const auto direction = [&](int from, int step, V* at, V* dir) {
        V a{}, b{};
        for (int k = 0; k < 16; ++k) {
            const int q = ((from + step * k) % n + n) % n;
            if (in.cut[q] != Ring::SEEN) return false;
            if (k >= 1 && k < 5) a = a + in.p[q];
            if (k >= 12) b = b + in.p[q];
        }
        *at = a * 0.25;
        *dir = (a - b) * 0.25;
        return len(*dir) > 4;
    };
    Ring out;
    for (int k = 0; k < n;) {
        const int i = (first + k) % n;
        out.p.push_back(in.p[i]);
        out.cut.push_back(in.cut[i]);
        ++k;
        if (in.cut[i] == Ring::HIDDEN || k >= n || in.cut[(first + k) % n] != Ring::HIDDEN) continue;
        int run = 0;
        while (k + run < n && in.cut[(first + k + run) % n] == Ring::HIDDEN) ++run;
        const int j = (first + k + run) % n;
        V pa, da, pb, db;
        // More corners than this are nonsense, and trying them all is slow.
        if (corners->size() >= 16) continue;
        if (!direction(i, -1, &pa, &da) || !direction(j, 1, &pb, &db)) continue;
        bool ok;
        const V x = crossing(pa, da, pb, db, &ok);
        const double turn = dot(da, db) / (len(da) * len(db));  // -1 where the side just goes on
        if (!ok || std::fabs(turn) > 0.77 || dot(x - pa, da) <= 0 || dot(x - pb, db) <= 0) continue;
        if (!skin_near(hand, x, 0, 0.4f)) continue;
        const V a = in.p[i], b = in.p[j];
        const int na = std::max(1, static_cast<int>(len(x - a))), nb = std::max(1, static_cast<int>(len(b - x)));
        for (int q = 1; q <= na; ++q) { out.p.push_back(a + (x - a) * (static_cast<double>(q) / na)); out.cut.push_back(Ring::HIDDEN); }
        for (int q = 1; q < nb; ++q) { out.p.push_back(x + (b - x) * (static_cast<double>(q) / nb)); out.cut.push_back(Ring::HIDDEN); }
        corners->push_back({x, 0.5});
        k += run;
    }
    return out;
}

// How badly one smooth curve explains the ring between points i and j.
Seg segment_cost(const Ring& r, int i, int j) {
    const int n = r.size();
    const int m = (j - i + n) % n;
    Seg s;
    if (m < 4) { s.cost = 1e6; return s; }
    const V a = r.p[i], d = r.p[j] - a;
    const double l2 = dot(d, d), l = std::sqrt(l2);
    if (l < 4) { s.cost = 1e6; return s; }
    const V nn{d.y / l, -d.x / l};
    double lo = 1e9, hi = -1e9;
    for (int k = 0; k <= m; ++k) {
        const int q = (i + k) % n;
        if (r.cut[q] == Ring::BORDER) { ++s.cut; continue; }
        ++s.real;
        const double t = dot(r.p[q] - a, d) / l2;
        lo = std::min(lo, t);
        hi = std::max(hi, t);
    }
    if (s.real < 6) {
        // The page runs out of the photo along this side: a straight piece of the border.
        for (int k = 0; k <= m; ++k) {
            const double v = dot(r.p[(i + k) % n] - a, nn);
            s.cost += std::min(v * v, 16.0);
        }
        return s;
    }
    // Curves are only drawn through what is visible; the rest of a side is
    // assumed to go straight on. What is under a finger counts for little.
    const auto trust = [&](int q) { return r.cut[q] == Ring::HIDDEN ? 0.2 : 1.0; };
    const auto fitted = [&](int terms, double* rms) {
        Fit fit(terms);
        for (int k = 0; k <= m; ++k) {
            const int q = (i + k) % n;
            const V e = r.p[q] - a;
            if (r.cut[q] != Ring::BORDER) fit.add(dot(e, d) / l2, dot(e, nn), trust(q));
        }
        const Poly p = fit.solve();
        if (rms) {
            double sum = 0;
            for (int k = 0; k <= m; ++k) {
                const int q = (i + k) % n;
                const V e = r.p[q] - a;
                const double v = dot(e, nn) - p.at(dot(e, d) / l2);
                if (r.cut[q] != Ring::BORDER) sum += trust(q) * v * v;
            }
            *rms = std::sqrt(sum / s.real);
        }
        return p;
    };
    Poly p;
    if (s.cut * 6 <= m) {
        p = fitted(hi - lo > 0.85 ? 4 : hi - lo > 0.6 ? 3 : 2, nullptr);
    } else {
        // Part of this side lies on the photo's border. A free curve could
        // swallow a corner of the page by swinging out of the photo there, so
        // only a simple bow that fits very well is allowed.
        double rms = 1e9;
        if (hi - lo > 0.6) p = fitted(3, &rms);
        if (rms > 0.3) p = fitted(2, nullptr);
    }
    for (int k = 0; k <= m; ++k) {
        const int q = (i + k) % n;
        const V e = r.p[q] - a;
        const double t = dot(e, d) / l2, v = dot(e, nn) - p.at(t);
        if (r.cut[q] == Ring::BORDER) {
            // Fine if the side really passes outside the photo here.
            const double in = std::max(0.0, depth(a + d * t + nn * p.at(t)) - 0.7);
            s.cost += std::min(in * in + 0.02 * v * v, 16.0);
        } else {
            s.cost += trust(q) * std::min(v * v, 16.0);
        }
    }
    return s;
}

double angle_at(V a, V b, V c) {
    const V u = a - b, v = c - b;
    return std::acos(std::clamp(dot(u, v) / std::max(len(u) * len(v), 1e-9), -1.0, 1.0)) * 57.29577951;
}

bool ring_corners(const Ring& r, const std::vector<Peak>& peaks, int pick[4], double* cost) {
    const int n = r.size();
    struct Cand {
        int at;
        double heat;
    };
    std::vector<Cand> cand;
    auto offer = [&](int at, double heat) {
        for (Cand& c : cand) {
            const int d = std::abs(c.at - at), gap = std::min(d, n - d);
            if (gap <= 3 || len(r.p[c.at] - r.p[at]) < 2) {
                if (heat > c.heat) c = {at, heat};
                return;
            }
        }
        cand.push_back({at, heat});
    };
    for (const Peak& p : peaks) {
        int near = 0;
        double best = 1e9;
        for (int i = 0; i < n; ++i) {
            const double d = len(r.p[i] - p.at);
            if (d < best) { best = d; near = i; }
        }
        if (best < 5) offer(near, p.heat);
    }
    for (int i = 0; i < n; ++i) {
        // Where the page leaves the photo, and the photo's own corners.
        const int j = (i + 1) % n;
        if (cand.size() >= 16) break;
        const bool out = r.cut[i] == Ring::BORDER;
        if (out != (r.cut[j] == Ring::BORDER)) offer(out ? i : j, 0);
        else if (out && (r.p[i].x == r.p[(i + n - 1) % n].x) != (r.p[i].x == r.p[j].x)) offer(i, 0);
    }
    for (int i : prominent(r, 8)) offer(i, 0);
    std::sort(cand.begin(), cand.end(), [](const Cand& a, const Cand& b) { return a.at < b.at; });
    const int k = static_cast<int>(cand.size());
    if (k < 4) return false;
    std::vector<Seg> seg(static_cast<size_t>(k) * k);
    for (int i = 0; i < k; ++i)
        for (int j = 0; j < k; ++j)
            if (i != j) seg[static_cast<size_t>(i) * k + j] = segment_cost(r, cand[i].at, cand[j].at);
    double best = 1e300;
    for (int a = 0; a < k; ++a)
        for (int b = a + 1; b < k; ++b)
            for (int c = b + 1; c < k; ++c)
                for (int d = c + 1; d < k; ++d) {
                    const int v[4] = {a, b, c, d};
                    double e = 0;
                    for (int i = 0; i < 4 && e < 1e6; ++i) e += seg[static_cast<size_t>(v[i]) * k + v[(i + 1) & 3]].cost;
                    if (e >= 1e6) continue;
                    e /= n;
                    for (int i = 0; i < 4; ++i) {
                        const V p = r.p[cand[v[(i + 3) & 3]].at], q = r.p[cand[v[i]].at], s = r.p[cand[v[(i + 1) & 3]].at];
                        const double ang = angle_at(p, q, s);
                        if (cross(q - p, s - q) <= 0) e += 10;
                        if (ang > 135) e += (ang - 135) * 0.04;
                        if (ang < 45) e += (45 - ang) * 0.04;
                        e -= 0.8 * cand[v[i]].heat;
                    }
                    if (e < best) {
                        best = e;
                        for (int i = 0; i < 4; ++i) pick[i] = cand[v[i]].at;
                    }
                }
    *cost = best;
    return best < 1e6;
}

// Finds the straight line that passes within `tol` of the most points. Returns
// their share of the weight.
double straight_line(const std::vector<V>& p, const std::vector<double>& w, double tol, V* at, V* dir) {
    const int n = static_cast<int>(p.size());
    double all = 0, best = -1;
    int from = 0, to = 0;
    for (double k : w) all += k;
    const int step = std::max(1, n / 32);
    for (int i = 0; i < n; i += step)
        for (int j = i + n / 5 + 1; j < n; j += step) {
            const V d = p[j] - p[i];
            const double l = len(d);
            if (l < 1) continue;
            double on = 0;
            for (int k = 0; k < n; ++k)
                if (std::fabs(cross(d, p[k] - p[i])) < tol * l) on += w[k];
            if (on > best) { best = on; from = i; to = j; }
        }
    if (best <= 0 || all <= 0) return 0;
    *at = p[from];
    *dir = p[to] - p[from];
    double on = 0;
    for (int round = 0; round < 2; ++round) {
        const V nn{-dir->y / len(*dir), dir->x / len(*dir)};
        double sx = 0, sy = 0, sxx = 0, sxy = 0, syy = 0;
        on = 0;
        for (int k = 0; k < n; ++k) {
            const V q = p[k] - *at;
            if (std::fabs(dot(q, nn)) >= tol) continue;
            on += w[k];
            sx += w[k] * q.x; sy += w[k] * q.y; sxx += w[k] * q.x * q.x; sxy += w[k] * q.x * q.y; syy += w[k] * q.y * q.y;
        }
        if (on <= 0) return 0;
        const double mx = sx / on, my = sy / on, a = sxx / on - mx * mx, b = sxy / on - mx * my, d = syy / on - my * my;
        const double th = 0.5 * std::atan2(2 * b, a - d);
        const V along{std::cos(th), std::sin(th)};
        *at = *at + V{mx, my};
        *dir = dot(along, *dir) < 0 ? along * -1 : along;
    }
    return on / all;
}

// The visible points of one side, in order.
struct SidePts {
    std::vector<V> p;
    int cut = 0;               // points that are not in the photo
    std::vector<V> on_border;  // those of them on the photo's border
    V border;                  // the middle of these
    int hidden = 0;            // points under a finger, which are left out of p
    bool guessed = false;      // unless there is hardly anything else
    bool all_cut() const { return !on_border.empty() && p.size() < 6; }
};

// A finger the network did not notice, or not all of it, leaves a dent or a
// bump in a side that is straight on both sides of it. Drops the points of the
// dent, unless it is wide and no finger is near: that is a wave in the paper.
void drop_dents(const float* hand, SidePts* s) {
    const std::vector<V>& p = s->p;
    const int n = static_cast<int>(p.size());
    if (n < 24) return;
    V at, dir;
    if (straight_line(p, std::vector<double>(p.size(), 1.0), 0.45, &at, &dir) < 0.5) return;
    const double l = len(dir);
    const auto off = [&](int i) { return std::fabs(cross(dir, p[static_cast<size_t>(i)] - at)) / l; };
    std::vector<uint8_t> drop(p.size(), 0);
    int dropped = 0;
    for (int i = 0; i < n;) {
        if (off(i) < 0.45) { ++i; continue; }
        int j = i;
        double most = 0;
        while (j < n && off(j) >= 0.45) most = std::max(most, off(j++));
        // The line has to go on behind it.
        int before = 0, after = 0;
        for (int k = 0; k < i; ++k) before += off(k) < 0.45;
        for (int k = j; k < n; ++k) after += off(k) < 0.45;
        const bool narrow = (j - i) * 5 <= n || skin_near(hand, p[static_cast<size_t>((i + j) / 2)], 5);
        if (most > 1.2 && narrow && before >= n / 10 && after >= n / 10)
            for (int k = std::max(0, i - 2); k < std::min(n, j + 2); ++k) { dropped += !drop[static_cast<size_t>(k)]; drop[static_cast<size_t>(k)] = 1; }
        i = j;
    }
    if (!dropped || n - dropped < 12) return;
    std::vector<V> rest;
    for (int i = 0; i < n; ++i)
        if (!drop[static_cast<size_t>(i)]) rest.push_back(p[static_cast<size_t>(i)]);
    s->p = rest;
    s->hidden += dropped;
}

SidePts side_points(const Ring& r, const float* hand, int i, int j) {
    const int n = r.size();
    const int m = (j - i + n) % n;
    SidePts s;
    std::vector<V> all;
    for (int k = 0; k <= m; ++k) {
        const int q = (i + k) % n;
        if (r.cut[q] == Ring::SEEN || r.cut[q] == Ring::HIDDEN) all.push_back(r.p[q]);
        else ++s.cut;
        if (r.cut[q] == Ring::SEEN) s.p.push_back(r.p[q]);
        if (r.cut[q] == Ring::BORDER) {
            s.on_border.push_back(r.p[q]);
            s.border = s.border + r.p[q];
        }
    }
    s.border = s.border * (1.0 / std::max<size_t>(1, s.on_border.size()));
    s.hidden = static_cast<int>(all.size() - s.p.size());
    if (s.hidden && (s.p.size() < 12 || s.p.size() * 4 < all.size())) {
        s.p = all;
        s.guessed = true;
    }
    if (!s.cut && !s.guessed) drop_dents(hand, &s);
    return s;
}

// The edge of the photo that is nearest to a point: left, right, top, bottom.
int edge_near(V p) {
    const double d[4] = {p.x, MW - p.x, p.y, MH - p.y};
    return static_cast<int>(std::min_element(d, d + 4) - d);
}

// Direction and position of a side close to one of its ends. Where the page
// runs out of the photo, that is the photo's border.
bool end_line(const SidePts& s, bool start, V* at, V* dir) {
    if (s.all_cut()) {
        const int k = edge_near(s.border);
        *at = k == 0 ? V{0, s.border.y} : k == 1 ? V{MW, s.border.y} : k == 2 ? V{s.border.x, 0} : V{s.border.x, MH};
        *dir = k < 2 ? V{0, 1} : V{1, 0};
        return true;
    }
    const std::vector<V>& p = s.p;
    const int n = static_cast<int>(p.size());
    if (n < 6) return false;
    // The very end is rounded off by the network; look at the part behind it.
    const int skip = std::min(3, n / 8), take = std::clamp(n / 3, 4, 26);
    double sx = 0, sy = 0, sxx = 0, sxy = 0, syy = 0;
    int c = 0;
    for (int k = skip; k < std::min(n, skip + take); ++k) {
        const V q = p[start ? k : n - 1 - k];
        sx += q.x; sy += q.y; sxx += q.x * q.x; sxy += q.x * q.y; syy += q.y * q.y;
        ++c;
    }
    const double mx = sx / c, my = sy / c;
    const double a = sxx / c - mx * mx, b = sxy / c - mx * my, d = syy / c - my * my;
    const double th = 0.5 * std::atan2(2 * b, a - d);
    *at = {mx, my};
    *dir = {std::cos(th), std::sin(th)};
    // A bent side goes on in the direction it has at the end, not in that of
    // the whole piece. But where it leaves the photo, the network lets it fade
    // into the edge, and that is no bend.
    if (c < 12 || (s.cut > 0 && depth(p[start ? skip : n - 1 - skip]) < 3)) return true;
    const V along = *dir, across{-along.y, along.x};
    Fit fit(3);
    double end = 0, last = 0;
    for (int k = skip; k < std::min(n, skip + take); ++k) {
        const V q = p[start ? k : n - 1 - k] - *at;
        const double t = dot(q, along) / c;
        if (k == skip) end = t;
        last = t;
        fit.add(t, dot(q, across), 1);
    }
    const Poly bow = fit.solve();
    if (std::fabs(bow.c[2]) * (last - end) * (last - end) / 4 < 0.3) return true;  // straight, but for noise
    *at = *at + along * (end * c) + across * bow.at(end);
    *dir = along + across * (bow.slope(end) / c);
    return true;
}

// Largest distance of a side from the straight line between its corners.
double largest_bow(const PageOutline& page, const bool skip[4] = nullptr) {
    static const int ends[4][2] = {{0, 1}, {1, 2}, {3, 2}, {0, 3}};
    double most = 0;
    for (int s = 0; s < 4; ++s) {
        if (skip && skip[s]) continue;
        const PointF &a = page.quad.p[ends[s][0]], &b = page.quad.p[ends[s][1]];
        const double ex = b.x - a.x, ey = b.y - a.y, l = std::max(std::hypot(ex, ey), 1e-6);
        for (const PointF& p : page.side[s]) most = std::max(most, std::fabs((p.x - a.x) * ey - (p.y - a.y) * ex) / l);
    }
    return most;
}

}  // namespace

void page_input(const ImageView& photo, float* dst) {
    const bool flip = photo.width > photo.height;
    const int w = flip ? kNetHeight : kNetWidth, h = flip ? kNetWidth : kNetHeight;
    // shrink_into only shrinks; a tiny photo is enlarged by the bilinear step below.
    const int tw = std::min(w, photo.width), th = std::min(h, photo.height);
    Image small(tw, th, photo.channels == 1 ? 1 : 3);
    shrink_into(photo, small);
    const int plane = kNetWidth * kNetHeight;
    for (int y = 0; y < h; ++y) {
        const float fy = std::clamp((y + 0.5f) * th / h - 0.5f, 0.0f, th - 1.0f);
        const int y0 = static_cast<int>(fy), y1 = std::min(y0 + 1, th - 1);
        const float wy = fy - y0;
        for (int x = 0; x < w; ++x) {
            const float fx = std::clamp((x + 0.5f) * tw / w - 0.5f, 0.0f, tw - 1.0f);
            const int x0 = static_cast<int>(fx), x1 = std::min(x0 + 1, tw - 1);
            const float wx = fx - x0;
            const int at = flip ? x * kNetWidth + y : y * kNetWidth + x;
            for (int c = 0; c < 3; ++c) {
                const int k = small.channels == 1 ? 0 : c;
                const float v = (small.at(x0, y0, k) * (1 - wx) + small.at(x1, y0, k) * wx) * (1 - wy) +
                                (small.at(x0, y1, k) * (1 - wx) + small.at(x1, y1, k) * wx) * wy;
                dst[c * plane + at] = (v / 255.0f - 0.5f) / 0.25f;
            }
        }
    }
}

namespace {

// The outline of the area where the mask, the first of the maps, is above one half.
PageOutline outline_of(const float* maps, float score, int width, int height) {
    PageOutline out;
    const int plane = MW * MH;
    double sum;
    int count;
    const std::vector<uint8_t> in = largest_area(maps, &sum, &count);
    if (count < plane * 0.02) return out;
    Ring ring = trace(maps, in);
    if (ring.size() < 24) return out;
    std::vector<Peak> peaks = corner_peaks(maps + 2 * plane);
    ring = extend_corners(ring, &peaks);
    mark_hidden(maps + 3 * plane, &ring);
    ring = uncover_corners(ring, maps + 3 * plane, &peaks);
    int pick[4];
    double cost = 0;
    if (!ring_corners(ring, peaks, pick, &cost)) return out;

    SidePts side[4];  // side i runs from corner i to corner i + 1, clockwise
    for (int i = 0; i < 4; ++i) side[i] = side_points(ring, maps + 3 * plane, pick[i], pick[(i + 1) & 3]);
    // A side that leaves the photo is continued in a straight line. When that
    // would lead far away, the photo is a close-up and its border is the side.
    V corner[4];
    for (int round = 0; round < 5; ++round) {
        bool again = false;
        for (int i = 0; i < 4 && !again; ++i) {
            const V at = ring.p[pick[i]];
            corner[i] = at;
            SidePts &before = side[(i + 3) & 3], &after = side[i];
            const Peak* peak = nullptr;
            for (const Peak& p : peaks)
                if (p.heat > 0.3 && len(p.at - at) < 5 && (!peak || p.heat > peak->heat)) peak = &p;
            V pa, da, pb, db;
            if (!end_line(before, false, &pa, &da) || !end_line(after, true, &pb, &db)) {
                if (peak && ring.cut[pick[i]] != Ring::BORDER) corner[i] = peak->at;
                continue;
            }
            bool ok;
            const V x = crossing(pa, da, pb, db, &ok);
            const double out_by = -depth(x);
            if (ok && out_by > 0.16 * MH) {
                // Unless both leave through the same edge: that edge can only be one side.
                // Then there is a corner out there, and enough of its sides to tell where.
                if (std::min(before.p.size(), after.p.size()) >= 12 && !before.on_border.empty() && !after.on_border.empty() &&
                    edge_near(before.border) == edge_near(after.border) && out_by < 0.25 * MH) {
                    corner[i] = x;
                    continue;
                }
                for (SidePts* sp : {&before, &after})
                    if (!sp->on_border.empty() && !sp->all_cut()) { sp->p.clear(); again = true; }
                continue;
            }
            // Next to a side that is the photo's border, the crossing lies on the border, give or take a rounding.
            // Close to the photo's border only half of the corner's spot is visible,
            // so its centre says little, unless it is clear.
            const double most = !peak || depth(peak->at) >= kAtBorder ? 1.6 : peak->heat < kClear ? 1e9 : kAtBorder;
            // Under a finger the outline is rounded off and the spot is blurred,
            // but the visible parts of both sides still point at the corner.
            if (ok && ring.cut[pick[i]] == Ring::HIDDEN && !before.guessed && !after.guessed && len(x - at) < 14 && (!peak || len(x - peak->at) < 8)) {
                corner[i] = x;
                continue;
            }
            if (ok && before.all_cut() && after.all_cut()) corner[i] = x;
            else if (ok && (out_by > -0.01 || len(x - at) < 5) && (!peak || len(x - peak->at) < most)) corner[i] = x;
            else if (peak) corner[i] = peak->at;
        }
        if (!again) break;
    }

    for (int i = 0; i < 4; ++i)
        if (len(corner[i] - corner[(i + 1) & 3]) < 3) return out;  // nothing that narrow is a page

    // Corners in reading order for the photo, sides to match.
    const bool flip = width > height;
    const double kx = static_cast<double>(flip ? height : width) / MW, ky = static_cast<double>(flip ? width : height) / MH;
    auto to_photo = [&](V p) {
        const double x = p.x * kx, y = p.y * ky;
        return flip ? PointF{static_cast<float>(y), static_cast<float>(x)} : PointF{static_cast<float>(x), static_cast<float>(y)};
    };
    PointF c[4];
    for (int i = 0; i < 4; ++i) c[i] = to_photo(corner[i]);
    out.quad = order_corners(c);
    if (!quad_is_convex(out.quad)) return out;
    int from[4];  // quad corner -> index in corner[]
    for (int i = 0; i < 4; ++i) {
        from[i] = 0;
        for (int j = 0; j < 4; ++j)
            if (c[j].x == out.quad.p[i].x && c[j].y == out.quad.p[i].y) from[i] = j;
    }
    static const int ends[4][2] = {{0, 1}, {1, 2}, {3, 2}, {0, 3}};
    const double diag = std::hypot(width, height);
    bool curves_known = true;
    for (int s = 0; s < 4; ++s) {
        const int a = from[ends[s][0]], b = from[ends[s][1]];
        const bool forward = ((a + 1) & 3) == b;
        const SidePts& sp = side[forward ? a : b];
        const V pa = corner[a], pb = corner[b], d = pb - pa;
        const double l2 = std::max(dot(d, d), 1e-9), l = std::sqrt(l2);
        const V nn{d.y / l, -d.x / l};
        Poly curve;
        const int seen = static_cast<int>(sp.p.size()), all = sp.cut + seen;
        const bool partly = sp.cut * 6 > all;
        if (partly) out.cut |= 1 << s;
        if (seen < 6 || seen * 5 < all * 2) {
            // Too little is visible: keep it straight. Only when the page lies
            // on both sides of the line between two visible corners, it bulges
            // out of the photo; then follow the photo's border at least.
            Fit fit(1);
            double beyond = 0;
            for (const V& p : sp.on_border) {
                const V e = p - pa;
                const double t = dot(e, d) / l2, g = t * (1 - t);
                beyond += dot(e, nn) / static_cast<double>(sp.on_border.size());
                if (t > 0.03 && t < 0.97) fit.add(t, dot(e, nn) / g, g * g);
            }
            if (beyond > 0.7 && depth(pa) > 1 && depth(pb) > 1) curve = fit.solve();
            else curves_known = false;
        } else {
            // The curve passes through both corners: fit y(t) = t (1 - t) q(t),
            // with a constant q for a side that is only partly visible.
            double first = 1, last = 0;
            for (const V& p : sp.p) {
                const double t = dot(p - pa, d) / l2;
                first = std::min(first, t);
                last = std::max(last, t);
            }
            Fit fit(partly || (sp.hidden && (sp.guessed || std::max(first, 1 - last) > 0.25)) ? 1 : 3);
            for (const V& p : sp.p) {
                const V e = p - pa;
                const double t = dot(e, d) / l2, g = t * (1 - t);
                if (t < 0.03 || t > 0.97) continue;
                fit.add(t, dot(e, nn) / g, g * g);
            }
            curve = fit.solve();
            if (partly) {
                double off = 0;
                for (const V& p : sp.p) {
                    const V e = p - pa;
                    const double t = dot(e, d) / l2, v = dot(e, nn) - t * (1 - t) * curve.at(t);
                    off += std::min(v * v, 25.0);
                }
                if (off / seen > 1) {
                    curve = {};
                    curves_known = false;
                }
            }
        }
        for (int i = 0; i < kSidePoints; ++i) {
            const double t = static_cast<double>(i) / (kSidePoints - 1);
            const V p = pa + d * t + nn * (t * (1 - t) * curve.at(t));
            out.side[s][i] = to_photo(p);
        }
    }
    out.bend = curves_known ? static_cast<float>(largest_bow(out) / diag) : 0;

    // Confidence: a page is present, the network is sure where it is, and
    // four corners explain its outline.
    double sure = 0, edge = 0;
    for (int i = 0; i < plane; ++i)
        if (in[i]) sure += maps[i];
    sure /= count;
    int n = 0;
    for (int i = 0; i < ring.size(); ++i) {
        if (ring.cut[i]) continue;
        const int x = std::clamp(static_cast<int>(ring.p[i].x), 1, MW - 2), y = std::clamp(static_cast<int>(ring.p[i].y), 1, MH - 2);
        float e = 0;
        for (int j = -1; j <= 1; ++j)
            for (int k = -1; k <= 1; ++k) e = std::max(e, maps[plane + (y + j) * MW + x + k]);
        edge += e;
        ++n;
    }
    edge = n ? edge / n : 0;
    const double fit_ok = std::clamp(1.3 - std::max(0.0, cost + 1.6) * 0.3, 0.0, 1.0);
    out.confidence = static_cast<float>(std::clamp(score * std::clamp(sure * 1.6 - 0.6, 0.0, 1.0) * std::min(1.0, 0.35 + edge) * fit_ok, 0.0, 1.0));
    out.found = true;
    return out;
}

// How well an outline agrees with the edges the network sees.
struct Agreement {
    double fit = 0;             // 0 to 1: it should follow an edge everywhere, and leave none out
    std::vector<uint8_t> near;  // the map pixels along the outline
};

// Goes over the map pixels where the network sees an edge.
template <class F>
void for_each_edge(const float* edge, F f) {
    for (int y = 2; y < MH - 2; ++y)
        for (int x = 2; x < MW - 2; ++x)
            if (edge[y * MW + x] > 0.25f) f(static_cast<size_t>(y) * MW + x);
}

Agreement agreement(const PageOutline& page, const float* edge, int width, int height) {
    const bool flip = width > height;
    const double kx = static_cast<double>(MW) / (flip ? height : width), ky = static_cast<double>(MH) / (flip ? width : height);
    const auto to_map = [&](PointF q) { return flip ? V{q.y * kx, q.x * ky} : V{q.x * kx, q.y * ky}; };
    Agreement out;
    out.near.assign(static_cast<size_t>(MW) * MH, 0);
    double on = 0;
    int n = 0;
    for (const auto& side : page.side)
        for (int i = 0; i + 1 < kSidePoints; ++i) {
            const V a = to_map(side[i]), b = to_map(side[i + 1]);
            const int steps = static_cast<int>(std::clamp(std::ceil(len(b - a)), 1.0, static_cast<double>(MH)));
            for (int k = 0; k < steps; ++k) {
                const V p = a + (b - a) * (static_cast<double>(k) / steps);
                if (!(depth(p) >= 1.5)) continue;
                const int x = static_cast<int>(p.x), y = static_cast<int>(p.y);
                float best = 0;
                for (int v = std::max(0, y - 2); v <= std::min(MH - 1, y + 2); ++v)
                    for (int u = std::max(0, x - 2); u <= std::min(MW - 1, x + 2); ++u) {
                        out.near[static_cast<size_t>(v) * MW + u] = 1;
                        if (std::abs(u - x) < 2 && std::abs(v - y) < 2) best = std::max(best, edge[v * MW + u]);
                    }
                on += best;
                ++n;
            }
        }
    double all = 0, followed = 0;
    for_each_edge(edge, [&](size_t i) {
        all += edge[i];
        if (out.near[i]) followed += edge[i];
    });
    out.fit = 1;
    if (!n || all < 8) return out;  // a close-up without edges
    on /= n;
    followed /= all;
    out.fit = 2 * on * followed / std::max(on + followed, 1e-9);
    return out;
}

// How much of the edges that one outline follows another leaves out, 0 to 1.
double left_out(const Agreement& one, const Agreement& other, const float* edge) {
    double all = 0, lost = 0;
    for_each_edge(edge, [&](size_t i) {
        all += edge[i];
        if (one.near[i] && !other.near[i]) lost += edge[i];
    });
    return lost / std::max(all, 1e-9);
}

// Maps in which the page is only where the network is surer than `level` of it.
void raise_level(const float* maps, float level, std::vector<float>* out) {
    const int plane = MW * MH;
    const float* edge = maps + plane;
    std::vector<float>& s = *out;
    for (int i = 0; i < plane; ++i) s[i] = maps[i] < level ? 0.5f * maps[i] / level : 0.5f + 0.5f * (maps[i] - level) / (1 - level);
    // The network is a little less sure in the last pixels before the photo's
    // border. Where it sees no edge there, the page goes on to the border.
    const int k = 2;
    for (int y = 0; y < MH; ++y)
        for (int x = 0; x < MW; ++x) {
            const int u = std::clamp(x, k, MW - 1 - k), v = std::clamp(y, k, MH - 1 - k);
            const int i = y * MW + x;
            if ((u == x && v == y) || !(maps[i] > 0.5f)) continue;
            float e = 0;
            for (int b = std::max(0, std::min(y, v) - 1); b <= std::min(MH - 1, std::max(y, v) + 1); ++b)
                for (int a = std::max(0, std::min(x, u) - 1); a <= std::min(MW - 1, std::max(x, u) + 1); ++a) e = std::max(e, edge[b * MW + a]);
            if (e <= 0.25f) s[i] = std::max(s[i], s[v * MW + u]);
        }
}

}  // namespace

PageOutline page_from_maps(const float* maps, float score, int width, int height) {
    const int plane = MW * MH;
    for (int i = 0; i < 4 * plane; ++i)
        if (!std::isfinite(maps[i])) return {};
    if (!(score >= 0.35f) || width <= 0 || height <= 0) return {};
    const float* edge = maps + plane;
    // An outline that does not fit the edges is likely to be wrong.
    const auto look = [&](const float* m, Agreement* a) {
        PageOutline page = outline_of(m, score, width, height);
        *a = page.found ? agreement(page, edge, width, height) : Agreement();
        page.confidence *= static_cast<float>(std::clamp((a->fit - 0.4) / 0.5, 0.0, 1.0));
        return page;
    };
    Agreement first;
    PageOutline page = look(maps, &first);
    if (first.fit > 0.95) return page;
    // The network is sometimes half sure that a strip of table, or a sheet next
    // to the page, belongs to it, and still sees the edge in between. Then the
    // area where it is surer fits the edges better. A picture printed on the
    // page has such an edge too, but without it the page's own edge is left out.
    const bool found = page.found;
    double fit = first.fit;
    std::vector<float> surer(maps, maps + 4 * plane);
    for (const float level : {0.8f, 0.9f, 0.97f}) {
        raise_level(maps, level, &surer);
        Agreement a;
        const PageOutline other = look(surer.data(), &a);
        if (!(a.fit > fit + 0.03) || other.confidence < std::min(page.confidence, 0.3f)) continue;
        if (found && left_out(first, a, edge) > 0.03) continue;
        page = other;
        fit = a.fit;
    }
    return page;
}

namespace {

// Reads brightness and colour differences at fractional positions.
class Sampler {
public:
    explicit Sampler(const ImageView& v) : v_(v) {}
    bool inside(V p) const { return p.x >= 1 && p.y >= 1 && p.x < v_.width - 1 && p.y < v_.height - 1; }
    void add(V p, float out[3]) const {
        const float fx = static_cast<float>(p.x) - 0.5f, fy = static_cast<float>(p.y) - 0.5f;
        const int x = static_cast<int>(fx), y = static_cast<int>(fy);
        const float wx = fx - x, wy = fy - y;
        const float k[4] = {(1 - wx) * (1 - wy), wx * (1 - wy), (1 - wx) * wy, wx * wy};
        const uint8_t* a = v_.row(y) + static_cast<size_t>(x) * v_.channels;
        const uint8_t* b = v_.row(y + 1) + static_cast<size_t>(x) * v_.channels;
        const int ch = v_.channels, step = ch >= 3 ? 1 : 0;
        for (int c = 0; c < 3; ++c) out[c] += k[0] * a[c * step] + k[1] * a[ch + c * step] + k[2] * b[c * step] + k[3] * b[ch + c * step];
    }

private:
    ImageView v_;
};

V along(const std::vector<V>& line, double t) {
    const int n = static_cast<int>(line.size()) - 1;
    const double f = std::clamp(t, 0.0, 1.0) * n;
    const int i = std::min(static_cast<int>(f), n - 1);
    return line[i] + (line[i + 1] - line[i]) * (f - i);
}

struct Shift {
    bool ok = false;
    Poly by;              // distance along the normal, in photo pixels, over t
    double strength = 0;  // how clear the edge is, 0..1
    bool hidden = false;  // not ok because fingers cover most of it
    // The straight line that most of the visible edge lies on, and the share.
    V a, b;
    double share = 0;
    bool straight = false;  // nothing speaks for a curve instead
};

// Finds the strongest smooth edge within reach of a side.
Shift snap_side(const Sampler& photo, const float* hand, const std::vector<V>& line, double reach, double hx, double hy, bool flip) {
    constexpr int M = 56, T = 5;
    Shift s;
    const double l = len(line.back() - line.front());
    if (l < 24) return s;
    const double step = std::max(1.0, reach / 14);
    const int R = static_cast<int>(std::ceil(reach / step)), K = 2 * R + 1, P = K + 4;
    std::vector<float> prof(static_cast<size_t>(P) * 3), g(static_cast<size_t>(M) * K, 0.0f);
    std::vector<uint8_t> use(M, 1);
    std::vector<V> mid(M), out(M);
    int skin = 0;
    for (int i = 0; i < M; ++i) {
        const double t = 0.02 + 0.96 * i / (M - 1);
        const V p = along(line, t), d = along(line, t + 0.03) - along(line, t - 0.03);
        const V tan = d * (1 / std::max(len(d), 1e-9)), nor{tan.y, -tan.x};
        mid[i] = p;
        out[i] = nor;
        const double mx = (flip ? p.y : p.x) / hx, my = (flip ? p.x : p.y) / hy;
        const int ix = std::clamp(static_cast<int>(mx), 0, MW - 1), iy = std::clamp(static_cast<int>(my), 0, MH - 1);
        if (hand[iy * MW + ix] > 0.4f) { use[i] = 0; ++skin; continue; }
        std::fill(prof.begin(), prof.end(), 0.0f);
        const double gap = std::min(l / M / T, 3.0);
        for (int o = 0; o < P && use[i]; ++o)
            for (int k = 0; k < T; ++k) {
                const V q = p + nor * ((o - R - 2) * step) + tan * ((k - (T - 1) / 2) * gap);
                if (!photo.inside(q)) { use[i] = 0; break; }
                photo.add(q, &prof[static_cast<size_t>(o) * 3]);
            }
        if (!use[i]) continue;
        for (int o = 0; o < K; ++o) {
            float dc[3];
            for (int c = 0; c < 3; ++c) {
                const float* q = &prof[static_cast<size_t>(o) * 3 + c];
                dc[c] = (q[9] + 0.5f * q[12] - q[3] - 0.5f * q[0]) / (1.5f * T);
            }
            const float lum = 0.3f * dc[0] + 0.59f * dc[1] + 0.11f * dc[2], a = dc[0] - dc[1], b = dc[2] - dc[1];
            g[static_cast<size_t>(i) * K + o] = std::sqrt(lum * lum + 0.25f * (a * a + b * b));
        }
    }
    const int used = static_cast<int>(std::count(use.begin(), use.end(), 1));
    s.hidden = skin > M / 2;
    if (used < M / 4) return s;
    std::vector<float> all;
    for (int i = 0; i < M; ++i)
        if (use[i]) all.insert(all.end(), g.begin() + static_cast<long>(i) * K, g.begin() + static_cast<long>(i + 1) * K);
    std::nth_element(all.begin(), all.begin() + static_cast<long>(all.size() / 2), all.end());
    const float noise = 2.5f * all[all.size() / 2] + 2.0f;
    // Best path across the samples: strong edges, few jumps, close to where
    // the network put the side.
    std::vector<float> cost(static_cast<size_t>(M) * K), total(cost.size());
    std::vector<int8_t> back(cost.size(), 0);
    for (int i = 0; i < M; ++i)
        for (int o = 0; o < K; ++o) {
            const float v = g[static_cast<size_t>(i) * K + o], z = static_cast<float>(o - R) / R;
            cost[static_cast<size_t>(i) * K + o] = use[i] ? -v / (v + noise) + 0.16f * z * z : 0.02f * z * z;
        }
    for (int o = 0; o < K; ++o) total[o] = cost[o];
    for (int i = 1; i < M; ++i)
        for (int o = 0; o < K; ++o) {
            float best = 1e30f;
            int from = 0;
            for (int j = -2; j <= 2; ++j) {
                if (o + j < 0 || o + j >= K) continue;
                const float c = total[static_cast<size_t>(i - 1) * K + o + j] + 0.06f * j * j;
                if (c < best) { best = c; from = j; }
            }
            total[static_cast<size_t>(i) * K + o] = best + cost[static_cast<size_t>(i) * K + o];
            back[static_cast<size_t>(i) * K + o] = static_cast<int8_t>(from);
        }
    int o = static_cast<int>(std::min_element(total.end() - K, total.end()) - (total.end() - K));
    std::vector<double> off(M), w(M, 0.0);
    double strong = 0;
    for (int i = M - 1; i >= 0; --i) {
        const float* q = &g[static_cast<size_t>(i) * K];
        double sub = 0;
        if (o > 0 && o < K - 1) {
            const double a = q[o - 1], b = q[o], c = q[o + 1], d = a - 2 * b + c;
            if (d < -1e-3) sub = std::clamp(0.5 * (a - c) / d, -0.5, 0.5);
        }
        off[i] = (o - R + sub) * step;
        if (use[i]) { w[i] = q[o] / (q[o] + noise); strong += w[i]; }
        o += back[static_cast<size_t>(i) * K + o];
    }
    s.strength = strong / used;
    const auto near_skin = [&](V p) { return skin_near(hand, flip ? V{p.y / hx, p.x / hy} : V{p.x / hx, p.y / hy}, 5); };
    const auto t_of = [&](int i) { return 0.02 + 0.96 * i / (M - 1); };
    std::vector<V> seen;
    std::vector<double> weight;
    for (int i = 0; i < M; ++i)
        if (use[i]) { seen.push_back(mid[i] + out[i] * off[i]); weight.push_back(w[i]); }
    const double tol = std::max(1.0, 0.1 * reach);
    V at, dir;
    s.share = straight_line(seen, weight, tol, &at, &dir);
    s.a = at + dir * dot(line.front() - at, dir);
    s.b = at + dir * dot(line.back() - at, dir);
    if (s.strength < 0.42) return s;
    // Only a straight shift where a long piece is hidden: a free curve would
    // swing out there.
    int gap = 0, run = 0;
    for (int i = 0; i < M; ++i) {
        run = use[i] ? 0 : run + 1;
        gap = std::max(gap, run);
    }
    Poly fit;
    for (int round = 0; round < 3; ++round) {
        Fit f(used > M / 2 && gap < M / 5 ? 4 : 2);
        for (int i = 0; i < M; ++i) {
            const double t = t_of(i);
            const double r = round ? (off[i] - fit.at(t)) / std::max(1.0, 0.12 * reach) : 0;
            f.add(t, off[i], w[i] / (1 + r * r * r * r));
        }
        fit = f.solve();
    }
    for (int i = 0; i <= 8; ++i)
        if (!(std::fabs(fit.at(i / 8.0)) <= 1.25 * reach)) return s;
    s.by = fit;
    s.ok = true;
    // Straight, if a clear edge follows the line all along, but for what lies
    // next to a finger and for a dent as narrow as a finger. A bent side or a
    // corner that curls up leaves its best line at the ends.
    const int n = static_cast<int>(seen.size()), few = std::max(3, n / 10);
    std::vector<uint8_t> odd(seen.size(), 0);
    for (int i = 0; i < n; ++i) odd[i] = (std::fabs(cross(dir, seen[i] - at)) >= 1.3 * tol || weight[i] < 0.35) && !near_skin(seen[i]);
    const auto leaves = [&](int from) { return std::count(odd.begin() + from, odd.begin() + from + few, 1) * 2 > few; };
    int dent = 0, run_now = 0, all_odd = 0;
    for (const uint8_t off_line : odd) {
        run_now = off_line ? run_now + 1 : 0;
        dent = std::max(dent, run_now);
        all_odd += off_line;
    }
    s.straight = s.share > 0.5 && !leaves(0) && !leaves(n - few) && dent * 6 <= n && (all_odd - dent) * 10 <= n;
    return s;
}

}  // namespace

void refine_outline(const ImageView& photo, const float* maps, PageOutline* page) {
    if (!page->found || photo.empty()) return;
    const bool flip = photo.width > photo.height;
    const double hx = static_cast<double>(flip ? photo.height : photo.width) / MW, hy = static_cast<double>(flip ? photo.width : photo.height) / MH;
    const double unit = std::sqrt(hx * hy);
    if (unit < 4) return;  // the photo shows hardly more than the maps do
    const Sampler sampler(photo);
    static const int ends[4][2] = {{0, 1}, {1, 2}, {3, 2}, {0, 3}};
    std::vector<V> line[4];
    bool straight[4] = {false, false, false, false}, hidden[4] = {false, false, false, false};
    for (int s = 0; s < 4; ++s) {
        for (const PointF& p : page->side[s]) line[s].push_back({p.x, p.y});
        if (page->cut & (1 << s)) continue;
        const auto snap = [&](const std::vector<V>& l) { return snap_side(sampler, maps + 3 * MW * MH, l, 1.5 * unit, hx, hy, flip); };
        const auto between = [](V a, V b) {
            std::vector<V> l(kSidePoints);
            for (int i = 0; i < kSidePoints; ++i) l[static_cast<size_t>(i)] = a + (b - a) * (static_cast<double>(i) / (kSidePoints - 1));
            return l;
        };
        Shift m = snap(line[s]);
        if (!m.straight && m.share > 0.35) {
            // A good part lies on a straight line. Does that line follow an edge
            // all along, also where the network's outline was too far away?
            const Shift again = snap(between(m.a, m.b));
            if (again.ok && again.straight && again.strength > 0.9 * m.strength) m = again;
        }
        hidden[s] = m.hidden && !m.ok;
        if (!m.ok) continue;
        if (m.straight) {
            // The edge that can be seen is a straight line. A curve would only
            // follow noise, and the line tells how it goes on under a finger.
            straight[s] = true;
            line[s] = between(m.a, m.b);
            continue;
        }
        std::vector<V> moved(line[s]);
        for (int i = 0; i < kSidePoints; ++i) {
            const double t = static_cast<double>(i) / (kSidePoints - 1);
            const V d = along(line[s], t + 0.05) - along(line[s], t - 0.05);
            const double l = std::max(len(d), 1e-9);
            moved[i] = line[s][i] + V{d.y / l, -d.x / l} * m.by.at(t);
        }
        line[s] = moved;
    }
    const auto skin_at = [&](V p) { return skin_near(maps + 3 * MW * MH, flip ? V{p.y / hx, p.x / hy} : V{p.x / hx, p.y / hy}, 6); };
    // New corners where neighbouring sides meet.
    Quad q = page->quad;
    static const int meet[4][2] = {{3, 0}, {0, 1}, {1, 2}, {2, 3}};
    for (int c = 0; c < 4; ++c) {
        V at[2], dir[2];
        for (int k = 0; k < 2; ++k) {
            const int s = meet[c][k];
            const bool start = ends[s][0] == c;
            // The very end still leans towards the old corner: continue the
            // line, or the curve, through the points behind it.
            const auto on = [&](int i) { return line[s][static_cast<size_t>(start ? i : kSidePoints - 1 - i)]; };
            const V p = on(1), q3 = on(3), r = on(5);
            at[k] = p;
            dir[k] = p - on(4);
            if (len(p + r - q3 * 2) < 0.15 * unit) continue;
            at[k] = p * 1.875 + q3 * -1.25 + r * 0.375;
            dir[k] = p + q3 * -1.5 + r * 0.5;  // the slope there
        }
        bool ok;
        const V x = crossing(at[0], dir[0], at[1], dir[1], &ok);
        const V old{page->quad.p[c].x, page->quad.p[c].y};
        // Far away only under a finger, where the network had to guess.
        const bool sure = straight[meet[c][0]] && straight[meet[c][1]] && (skin_at(old) || (ok && skin_at(x)));
        if (ok && len(x - old) < (sure ? 12 : 4) * unit) q.p[c] = {static_cast<float>(x.x), static_cast<float>(x.y)};
        else if (skin_at(old))
            for (int k = 0; k < 2; ++k) {
                // At least onto the side that is known.
                if (!straight[meet[c][k]] || straight[meet[c][1 - k]]) continue;
                const V on = at[k] + dir[k] * (dot(old - at[k], dir[k]) / dot(dir[k], dir[k]));
                if (len(on - old) < 4 * unit) q.p[c] = {static_cast<float>(on.x), static_cast<float>(on.y)};
            }
    }
    if (!quad_is_convex(q)) return;
    page->quad = q;
    for (int s = 0; s < 4; ++s) {
        const V a{q.p[ends[s][0]].x, q.p[ends[s][0]].y}, b{q.p[ends[s][1]].x, q.p[ends[s][1]].y};
        const V da = a - line[s].front(), db = b - line[s].back();
        for (int i = 0; i < kSidePoints; ++i) {
            const double t = static_cast<double>(i) / (kSidePoints - 1);
            // The corner moves its own end of the side, not the middle.
            const double ka = std::max(0.0, 1 - 6 * t), kb = std::max(0.0, 6 * t - 5);
            const V p = line[s][i] + da * ka + db * kb;
            page->side[s][i] = {static_cast<float>(p.x), static_cast<float>(p.y)};
        }
    }
    // How far a side under fingers bulges is a guess, and does not make a page bent.
    if (page->bend > 0) page->bend = static_cast<float>(largest_bow(*page, hidden) / std::hypot(photo.width, photo.height));
}

}  // namespace aq
