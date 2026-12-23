// SPDX-License-Identifier: GPL-3.0-or-later
#include "aquascan/curve.h"

#include <algorithm>
#include <array>
#include <cmath>

#include "aquascan/geometry.h"

namespace aq {

namespace {

struct V2 {
    double x = 0, y = 0;
};
V2 operator+(V2 a, V2 b) { return {a.x + b.x, a.y + b.y}; }
V2 operator-(V2 a, V2 b) { return {a.x - b.x, a.y - b.y}; }
V2 operator*(V2 a, double k) { return {a.x * k, a.y * k}; }
double dot(V2 a, V2 b) { return a.x * b.x + a.y * b.y; }
double cross(V2 a, V2 b) { return a.x * b.y - a.y * b.x; }
double norm(V2 a) { return std::sqrt(dot(a, a)); }

using Line = std::array<V2, kCurvePoints>;

constexpr int kNodes = 6;               // bend angles along the sheet
constexpr int kParams = 7 + kNodes;     // rotation 3, position 2, log distance, log width, angles
constexpr int kCells = 32;              // steps the bend is integrated in
using Params = std::array<double, kParams>;

// The sheet has height 1 and is bent along its width: position on the paper
// (u, v) -> space (X(u), v - 1/2, Z(u)), then a rigid move and a pinhole lens.
class Model {
public:
    Model(const Params& p, double focal, V2 centre) : f_(focal), c_(centre) {
        const double angle = std::sqrt(p[0] * p[0] + p[1] * p[1] + p[2] * p[2]);
        const double k = angle > 1e-12 ? 1 / angle : 0;
        const double x = p[0] * k, y = p[1] * k, z = p[2] * k, s = std::sin(angle), c = 1 - std::cos(angle);
        const double r[9] = {1 - c * (y * y + z * z), c * x * y - s * z, c * x * z + s * y,
                             c * x * y + s * z, 1 - c * (x * x + z * z), c * y * z - s * x,
                             c * x * z - s * y, c * y * z + s * x, 1 - c * (x * x + y * y)};
        std::copy(r, r + 9, r_);
        t_[0] = p[3];
        t_[1] = p[4];
        t_[2] = std::exp(p[5]);
        const double w = std::exp(p[6]) / kCells;
        X_[0] = Z_[0] = 0;
        double mx = 0, mz = 0;
        for (int i = 0; i < kCells; ++i) {
            const double at = (i + 0.5) / kCells * (kNodes - 1);
            const int n = std::min(static_cast<int>(at), kNodes - 2);
            const double th = p[7 + n] + (p[8 + n] - p[7 + n]) * (at - n);
            X_[i + 1] = X_[i] + w * std::cos(th);
            Z_[i + 1] = Z_[i] + w * std::sin(th);
            mx += X_[i + 1];
            mz += Z_[i + 1];
        }
        for (int i = 0; i <= kCells; ++i) { X_[i] -= mx / (kCells + 1); Z_[i] -= mz / (kCells + 1); }
    }

    // Column i of the integration grid at height v.
    V2 node(int i, double v, double* depth = nullptr) const { return project(X_[i], v - 0.5, Z_[i], depth); }
    V2 at(double u, double v, double* depth = nullptr) const {
        const double g = std::clamp(u, 0.0, 1.0) * kCells;
        const int i = std::min(static_cast<int>(g), kCells - 1);
        const double k = g - i;
        return project(X_[i] + (X_[i + 1] - X_[i]) * k, v - 0.5, Z_[i] + (Z_[i + 1] - Z_[i]) * k, depth);
    }

private:
    V2 project(double x, double y, double z, double* depth) const {
        const double a = r_[0] * x + r_[1] * y + r_[2] * z + t_[0], b = r_[3] * x + r_[4] * y + r_[5] * z + t_[1];
        const double d = std::max(r_[6] * x + r_[7] * y + r_[8] * z + t_[2], 1e-3);
        if (depth) *depth = d;
        return {f_ * a / d + c_.x, f_ * b / d + c_.y};
    }
    double f_;
    V2 c_;
    double r_[9], t_[3], X_[kCells + 1], Z_[kCells + 1];
};

// Signed distance from q to a chain of points.
template <typename At>
double chain_distance(V2 q, int n, const At& at) {
    double best = 1e300, side = 0;
    V2 a = at(0);
    for (int i = 1; i < n; ++i) {
        const V2 b = at(i), d = b - a, w = q - a;
        const double t = std::clamp(dot(w, d) / std::max(dot(d, d), 1e-12), 0.0, 1.0);
        const V2 e = w - d * t;
        const double m = dot(e, e);
        if (m < best) { best = m; side = cross(d, w); }
        a = b;
    }
    return side < 0 ? -std::sqrt(best) : std::sqrt(best);
}

// The four sides as seen by the model: v = 0, v = 1, u = 0, u = 1.
struct Observed {
    Line side[4];
};

constexpr int kResiduals = 4 * kCurvePoints + 8 + (kNodes - 2) + 1 + kNodes;

void residuals(const Params& p, const Observed& o, double focal, V2 centre, double unit, double* r) {
    const Model m(p, focal, centre);
    std::array<V2, kCells + 1> top, bottom;
    for (int i = 0; i <= kCells; ++i) { top[i] = m.node(i, 0); bottom[i] = m.node(i, 1); }
    int n = 0;
    for (const V2& q : o.side[0]) r[n++] = chain_distance(q, kCells + 1, [&](int i) { return top[i]; }) / unit;
    for (const V2& q : o.side[1]) r[n++] = chain_distance(q, kCells + 1, [&](int i) { return bottom[i]; }) / unit;
    const V2 left[2] = {top[0], bottom[0]}, right[2] = {top[kCells], bottom[kCells]};
    for (const V2& q : o.side[2]) r[n++] = chain_distance(q, 2, [&](int i) { return left[i]; }) / unit;
    for (const V2& q : o.side[3]) r[n++] = chain_distance(q, 2, [&](int i) { return right[i]; }) / unit;
    const V2 corner[4][2] = {{top[0], o.side[0].front()}, {top[kCells], o.side[0].back()}, {bottom[0], o.side[1].front()}, {bottom[kCells], o.side[1].back()}};
    for (const auto& c : corner) {
        r[n++] = (c[0].x - c[1].x) / unit;
        r[n++] = (c[0].y - c[1].y) / unit;
    }
    // Paper prefers gentle bends.
    const double* th = &p[7];
    double mean = 0;
    for (int i = 0; i < kNodes; ++i) mean += th[i] / kNodes;
    for (int i = 0; i + 2 < kNodes; ++i) r[n++] = 2 * (th[i] - 2 * th[i + 1] + th[i + 2]);
    r[n++] = 20 * mean;
    for (int i = 0; i < kNodes; ++i) r[n++] = 0.3 * th[i];
}

double sum2(const double* r) {
    double s = 0;
    for (int i = 0; i < kResiduals; ++i) s += r[i] * r[i];
    return s;
}

// Levenberg-Marquardt. Returns the squared error.
double fit(const Observed& o, double focal, V2 centre, double unit, Params* p) {
    double r[kResiduals], q[kResiduals], J[kResiduals][kParams];
    residuals(*p, o, focal, centre, unit, r);
    double e = sum2(r), mu = 1e-2;
    for (int round = 0; round < 30; ++round) {
        for (int k = 0; k < kParams; ++k) {
            Params t = *p;
            t[k] += 1e-5;
            residuals(t, o, focal, centre, unit, q);
            for (int i = 0; i < kResiduals; ++i) J[i][k] = (q[i] - r[i]) / 1e-5;
        }
        double A[kParams][kParams] = {}, g[kParams] = {};
        for (int i = 0; i < kResiduals; ++i)
            for (int a = 0; a < kParams; ++a) {
                g[a] += J[i][a] * r[i];
                for (int b = 0; b <= a; ++b) A[a][b] += J[i][a] * J[i][b];
            }
        bool better = false;
        double gain = 0;
        for (int attempt = 0; attempt < 8 && !better; ++attempt) {
            double L[kParams][kParams] = {}, x[kParams];
            bool ok = true;
            for (int a = 0; a < kParams && ok; ++a)
                for (int b = 0; b <= a; ++b) {
                    double s = A[a][b] + (a == b ? mu * (A[a][a] + 1e-9) : 0);
                    for (int c = 0; c < b; ++c) s -= L[a][c] * L[b][c];
                    if (a == b) {
                        if (!(s > 0)) { ok = false; break; }
                        L[a][a] = std::sqrt(s);
                    } else {
                        L[a][b] = s / L[b][b];
                    }
                }
            if (!ok) { mu = std::max(mu, 1e-9) * 10; continue; }
            for (int a = 0; a < kParams; ++a) {
                double s = -g[a];
                for (int c = 0; c < a; ++c) s -= L[a][c] * x[c];
                x[a] = s / L[a][a];
            }
            for (int a = kParams - 1; a >= 0; --a) {
                double s = x[a];
                for (int c = a + 1; c < kParams; ++c) s -= L[c][a] * x[c];
                x[a] = s / L[a][a];
            }
            Params t = *p;
            for (int a = 0; a < kParams; ++a) t[a] += x[a];
            residuals(t, o, focal, centre, unit, q);
            const double e2 = sum2(q);
            if (std::isfinite(e2) && e2 < e) {
                better = true;
                gain = (e - e2) / e;
                *p = t;
                e = e2;
                std::copy(q, q + kResiduals, r);
                mu = std::max(mu / 5, 1e-9);
            } else {
                mu *= 4;
            }
        }
        if (!better || gain < 1e-5) break;
    }
    return e;
}

double length_of(const Line& l) { return norm(l.back() - l.front()); }

double bow(const Line& l) {
    const V2 d = l.back() - l.front();
    double w = 0;
    for (const V2& p : l) w = std::max(w, std::fabs(cross(d, p - l.front())));
    return w / std::max(dot(d, d), 1e-9);
}

Line reversed(Line l) {
    std::reverse(l.begin(), l.end());
    return l;
}

// Offset along the model side's normal that lands on the seen side, at evenly
// spaced paper positions.
template <typename At>
std::array<V2, kCurvePoints> left_over(const At& model, const Line& seen, double cap) {
    std::array<V2, kCurvePoints> m, out;
    std::array<double, kCurvePoints> d;
    for (int i = 0; i < kCurvePoints; ++i) m[i] = model(static_cast<double>(i) / (kCurvePoints - 1));
    for (int i = 0; i < kCurvePoints; ++i) d[i] = -chain_distance(m[i], kCurvePoints, [&](int k) { return seen[k]; });
    for (int i = 0; i < kCurvePoints; ++i) {
        const int a = std::max(0, i - 1), b = std::min(kCurvePoints - 1, i + 1);
        const double s = std::clamp((d[a] + 2 * d[i] + d[b]) / 4, -cap, cap);
        const V2 t = m[b] - m[a];
        const double l = std::max(norm(t), 1e-9);
        // chain_distance is positive to the right of the walk (y points down).
        out[i] = V2{-t.y / l, t.x / l} * s;
    }
    return out;
}

V2 blend(const std::array<V2, kCurvePoints>& a, double t) {
    const double f = std::clamp(t, 0.0, 1.0) * (kCurvePoints - 1);
    const int i = std::min(static_cast<int>(f), kCurvePoints - 2);
    return a[i] + (a[i + 1] - a[i]) * (f - i);
}

// True when no part of the grid is folded over or crushed.
bool lies_flat(const std::vector<PointF>& g) {
    constexpr int N = SheetMap::kGrid;
    std::vector<double> area;
    area.reserve((N - 1) * (N - 1));
    for (int j = 0; j + 1 < N; ++j)
        for (int i = 0; i + 1 < N; ++i) {
            const PointF &a = g[j * N + i], &b = g[j * N + i + 1], &c = g[(j + 1) * N + i], &d = g[(j + 1) * N + i + 1];
            for (const PointF& p : {a, b, c, d})
                if (!std::isfinite(p.x) || !std::isfinite(p.y)) return false;
            area.push_back(0.5 * (static_cast<double>(d.x - a.x) * (c.y - b.y) - static_cast<double>(d.y - a.y) * (c.x - b.x)));
        }
    std::vector<double> s(area);
    std::nth_element(s.begin(), s.begin() + static_cast<long>(s.size() / 2), s.end());
    const double mid = s[s.size() / 2];
    if (!(mid > 0)) return false;
    for (double a : area)
        if (a < 0.04 * mid) return false;
    return true;
}

// For sides that no single bend explains: spreads what each side is off the
// straight page over the inside. The sides come out straight, the inside is
// nearly right.
bool spread_sides(const Line s[4], SheetMap* out) {
    const PointF unit[4] = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
    PointF quad[4];
    const V2 corner[4] = {(s[0].front() + s[3].front()) * 0.5, (s[0].back() + s[1].front()) * 0.5,
                          (s[2].back() + s[1].back()) * 0.5, (s[2].front() + s[3].back()) * 0.5};
    for (int i = 0; i < 4; ++i) quad[i] = {static_cast<float>(corner[i].x), static_cast<float>(corner[i].y)};
    Homography h;
    if (!solve_homography(unit, quad, &h)) return false;
    constexpr int N = SheetMap::kGrid;
    const auto flat = [&](double x, double y) {
        const PointF p = h.apply({static_cast<float>(x), static_cast<float>(y)});
        return V2{p.x, p.y};
    };
    std::array<V2, N> off[4];  // along each side: seen minus flat
    double length[4];
    for (int k = 0; k < 4; ++k) {
        std::array<double, kCurvePoints> way{};
        for (size_t i = 1; i < way.size(); ++i) way[i] = way[i - 1] + norm(s[k][i] - s[k][i - 1]);
        length[k] = way.back();
        const auto on = [&](double t) { return k == 0 ? flat(t, 0) : k == 1 ? flat(1, t) : k == 2 ? flat(t, 1) : flat(0, t); };
        const V2 from = on(0);
        const double chord = std::max(norm(on(1) - from), 1e-9);
        for (int i = 0; i < N; ++i) {
            const V2 p = on(static_cast<double>(i) / (N - 1));
            const double want = std::clamp(norm(p - from) / chord, 0.0, 1.0) * length[k];
            size_t j = 1;
            while (j + 1 < way.size() && way[j] < want) ++j;
            const double t = std::clamp((want - way[j - 1]) / std::max(way[j] - way[j - 1], 1e-9), 0.0, 1.0);
            off[k][static_cast<size_t>(i)] = s[k][j - 1] + (s[k][j] - s[k][j - 1]) * t - p;
        }
    }
    std::vector<PointF> g(static_cast<size_t>(N) * N);
    for (size_t j = 0; j < N; ++j)
        for (size_t i = 0; i < N; ++i) {
            const double x = static_cast<double>(i) / (N - 1), y = static_cast<double>(j) / (N - 1);
            const V2 p = flat(x, y) + off[0][i] * (1 - y) + off[2][i] * y + off[3][j] * (1 - x) + off[1][j] * x;
            g[j * N + i] = {static_cast<float>(p.x), static_cast<float>(p.y)};
        }
    if (!lies_flat(g)) return false;
    out->node = std::move(g);
    out->aspect = (length[0] + length[2]) / std::max(length[1] + length[3], 1e-9);
    return true;
}

// The camera pose and the bend whose picture matches the sides.
SheetMap bent_one_way(const Line s[4], int photo_width, int photo_height, double focal_px) {
    SheetMap out;
    const Line &top = s[0], &right = s[1], &bottom = s[2], &left = s[3];
    const double diag = std::hypot(photo_width, photo_height), unit = diag / 1000;
    const V2 centre{photo_width / 2.0, photo_height / 2.0};

    // The straighter pair of sides runs along the bend, so the sheet is bent
    // along the other pair. Close calls try both.
    const double across = bow(left) + bow(right), along = bow(top) + bow(bottom);
    double best = 1e300;
    Params p{};
    bool turned = false;
    Observed seen{};
    for (const bool turn : {false, true}) {
        if (turn ? along > 2.5 * across : across > 2.5 * along) continue;
        Observed o;
        if (turn) o = {{right, left, reversed(top), reversed(bottom)}};
        else o = {{top, bottom, left, right}};
        const double h = (length_of(o.side[2]) + length_of(o.side[3])) / 2, w = (length_of(o.side[0]) + length_of(o.side[1])) / 2;
        V2 mid{};
        for (const Line& l : o.side) mid = mid + (l.front() + l.back()) * 0.125;
        const V2 up = o.side[1].front() + o.side[1].back() - o.side[0].front() - o.side[0].back();
        for (const double b : {-0.3, 0.3}) {
            Params t{};
            t[2] = std::atan2(-up.x, up.y);
            t[3] = (mid.x - centre.x) / h;
            t[4] = (mid.y - centre.y) / h;
            t[5] = std::log(focal_px / h);
            t[6] = std::log(w / h);
            for (int i = 0; i < kNodes; ++i) t[7 + i] = b * (2.0 * i / (kNodes - 1) - 1);
            const double e = fit(o, focal_px, centre, unit, &t);
            if (e < best) { best = e; p = t; turned = turn; seen = o; }
        }
    }
    if (!std::isfinite(best) || best >= 1e300) return out;
    for (int i = 0; i < kNodes; ++i)
        if (!(std::fabs(p[7 + i]) < 1.35)) return out;
    const Model m(p, focal_px, centre);
    double r[kResiduals], rms = 0;
    residuals(p, seen, focal_px, centre, unit, r);
    for (int i = 0; i < 4 * kCurvePoints; ++i) rms += r[i] * r[i];
    out.misfit = std::sqrt(rms / (4 * kCurvePoints)) / 1000;
    const double w = std::exp(p[6]);
    if (!(w > 0.05 && w < 20)) return out;
    out.aspect = turned ? 1 / w : w;

    const double cap = 0.02 * diag;
    const auto t = left_over([&](double x) { return m.at(x, 0); }, seen.side[0], cap);
    const auto b = left_over([&](double x) { return m.at(x, 1); }, seen.side[1], cap);
    const auto l = left_over([&](double x) { return m.at(0, x); }, seen.side[2], cap);
    const auto q = left_over([&](double x) { return m.at(1, x); }, seen.side[3], cap);
    constexpr int N = SheetMap::kGrid;
    std::vector<PointF> plain(static_cast<size_t>(N) * N), fixed(plain.size());
    for (int j = 0; j < N; ++j)
        for (int i = 0; i < N; ++i) {
            const double x = static_cast<double>(i) / (N - 1), y = static_cast<double>(j) / (N - 1);
            const double u = turned ? y : x, v = turned ? 1 - x : y;
            double depth;
            const V2 a = m.at(u, v, &depth);
            if (depth < 0.05) return out;
            const V2 c = a + blend(t, u) * (1 - v) + blend(b, u) * v + blend(l, v) * (1 - u) + blend(q, v) * u;
            plain[static_cast<size_t>(j) * N + i] = {static_cast<float>(a.x), static_cast<float>(a.y)};
            fixed[static_cast<size_t>(j) * N + i] = {static_cast<float>(c.x), static_cast<float>(c.y)};
        }
    if (lies_flat(fixed)) out.node = std::move(fixed);
    else if (out.misfit < 0.006 && lies_flat(plain)) out.node = std::move(plain);
    return out;
}

}  // namespace

PointF SheetMap::at(double x, double y) const {
    // Cubic between the nodes would be nicer, but 33 nodes per side leave
    // less than a hundredth of a percent to gain.
    const double gx = std::clamp(x, 0.0, 1.0) * (kGrid - 1), gy = std::clamp(y, 0.0, 1.0) * (kGrid - 1);
    const int i = std::min(static_cast<int>(gx), kGrid - 2), j = std::min(static_cast<int>(gy), kGrid - 2);
    const double u = gx - i, v = gy - j;
    const PointF &a = node[static_cast<size_t>(j) * kGrid + i], &b = node[static_cast<size_t>(j) * kGrid + i + 1];
    const PointF &c = node[static_cast<size_t>(j + 1) * kGrid + i], &d = node[static_cast<size_t>(j + 1) * kGrid + i + 1];
    return {static_cast<float>((a.x * (1 - u) + b.x * u) * (1 - v) + (c.x * (1 - u) + d.x * u) * v),
            static_cast<float>((a.y * (1 - u) + b.y * u) * (1 - v) + (c.y * (1 - u) + d.y * u) * v)};
}

SheetMap flatten_sheet(const PageSides& sides, int photo_width, int photo_height, double focal_px) {
    SheetMap out;
    if (photo_width <= 0 || photo_height <= 0 || !(focal_px > 0)) return out;
    const double limit = 4.0 * std::max(photo_width, photo_height);
    Line s[4];
    for (int k = 0; k < 4; ++k)
        for (int i = 0; i < kCurvePoints; ++i) {
            const PointF& p = sides.p[k][i];
            if (!std::isfinite(p.x) || !std::isfinite(p.y) || std::fabs(p.x) > limit || std::fabs(p.y) > limit) return out;
            s[k][i] = {p.x, p.y};
        }
    for (const Line& l : s)
        if (length_of(l) < 8) return out;
    out = bent_one_way(s, photo_width, photo_height, focal_px);
    if (out.empty()) spread_sides(s, &out);
    return out;
}

WarpMesh sheet_mesh(const SheetMap& sheet, int out_w, int out_h, int turns) {
    WarpMesh m;
    if (sheet.empty() || out_w <= 0 || out_h <= 0) return m;
    turns = ((turns % 4) + 4) % 4;
    m.out_width = out_w;
    m.out_height = out_h;
    m.step = std::max(out_w, out_h) <= 512 ? 8 : 16;
    m.cols = (out_w + m.step - 1) / m.step + 1;
    m.rows = (out_h + m.step - 1) / m.step + 1;
    m.node.resize(static_cast<size_t>(m.cols) * m.rows);
    for (int j = 0; j < m.rows; ++j)
        for (int i = 0; i < m.cols; ++i) {
            // The last nodes lie past the page's edge: continue in a straight line.
            const double x = static_cast<double>(i) * m.step / out_w, y = static_cast<double>(j) * m.step / out_h;
            const double px = turns == 0 ? x : turns == 1 ? y : turns == 2 ? 1 - x : 1 - y;
            const double py = turns == 0 ? y : turns == 1 ? 1 - x : turns == 2 ? 1 - y : x;
            const double cx = std::clamp(px, 0.0, 1.0), cy = std::clamp(py, 0.0, 1.0);
            PointF p = sheet.at(cx, cy);
            if (cx != px || cy != py) {
                const PointF in = sheet.at(2 * cx - px, 2 * cy - py);
                p = {2 * p.x - in.x, 2 * p.y - in.y};
            }
            m.node[static_cast<size_t>(j) * m.cols + i] = p;
        }
    return m;
}

}  // namespace aq
