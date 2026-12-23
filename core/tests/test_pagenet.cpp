#include <algorithm>
#include <cmath>
#include <cstdio>
#include <limits>
#include <vector>

#include "aquascan/curve.h"
#include "aquascan/geometry.h"
#include "aquascan/pagenet.h"
#include "aquascan/render.h"
#include "aquascan/scan_api.h"
#include "check.h"

namespace {

using aq::kMapHeight;
using aq::kMapWidth;
constexpr int kPlane = kMapWidth * kMapHeight;

unsigned g_seed = 1;
float rnd(float lo, float hi) {
    g_seed = g_seed * 1664525u + 1013904223u;
    return lo + (hi - lo) * static_cast<float>(g_seed >> 8) / 16777216.0f;
}

bool inside(const std::vector<aq::PointF>& ring, float x, float y) {
    bool in = false;
    for (size_t i = 0, j = ring.size() - 1; i < ring.size(); j = i++)
        if ((ring[i].y > y) != (ring[j].y > y) && x < (ring[j].x - ring[i].x) * (y - ring[i].y) / (ring[j].y - ring[i].y) + ring[i].x) in = !in;
    return in;
}

// What a perfect network answers for a page with this outline (in map pixels).
std::vector<float> ideal_maps(const std::vector<aq::PointF>& ring, const aq::Quad& corners) {
    std::vector<float> m(4 * kPlane, 0.0f);
    for (int y = 0; y < kMapHeight; ++y)
        for (int x = 0; x < kMapWidth; ++x) {
            int n = 0;
            for (int s = 0; s < 64; ++s) n += inside(ring, x + (s % 8 + 0.5f) / 8, y + (s / 8 + 0.5f) / 8);
            const int i = y * kMapWidth + x;
            m[i] = n / 64.0f;
            m[kPlane + i] = n > 0 && n < 64 ? 1.0f : 0.0f;
            for (const aq::PointF& c : corners.p) {
                const float d2 = (x + 0.5f - c.x) * (x + 0.5f - c.x) + (y + 0.5f - c.y) * (y + 0.5f - c.y);
                m[2 * kPlane + i] = std::max(m[2 * kPlane + i], std::exp(-d2 / 4.5f));
            }
        }
    return m;
}

std::vector<aq::PointF> ring_of(const aq::Quad& q) { return {q.p[0], q.p[1], q.p[2], q.p[3]}; }

double worst(const aq::Quad& a, const aq::Quad& b) {
    double w = 0;
    for (int i = 0; i < 4; ++i) w = std::max<double>(w, std::hypot(a.p[i].x - b.p[i].x, a.p[i].y - b.p[i].y));
    return w;
}

// Portrait pages turned by up to 30 degrees, in map pixels.
aq::Quad random_quad() {
    const float cx = rnd(40, 56), cy = rnd(54, 74), a = rnd(-0.5f, 0.5f), w = rnd(18, 30), h = rnd(26, 42);
    const float sx[4] = {-1, 1, 1, -1}, sy[4] = {-1, -1, 1, 1};
    aq::Quad q;
    for (int i = 0; i < 4; ++i) {
        const float x = sx[i] * w + rnd(-3, 3), y = sy[i] * h + rnd(-3, 3);
        q.p[i] = {cx + x * std::cos(a) - y * std::sin(a), cy + x * std::sin(a) + y * std::cos(a)};
    }
    return q;
}

// A sheet bent round a vertical axis, seen by a camera with focal length f.
struct Bent {
    double turn, pitch, bend, f, w = 210, h = 297, dist = 480;
    aq::PointF at(double u, double v) const {
        const double r = w / bend, th = (u - 0.5) * bend;
        double x = r * std::sin(th), z = r * (1 - std::cos(th)) - r * (1 - std::cos(bend / 2)) / 2, y = (v - 0.5) * h;
        double t = x * std::cos(turn) + z * std::sin(turn);
        z = -x * std::sin(turn) + z * std::cos(turn);
        x = t;
        t = y * std::cos(pitch) - z * std::sin(pitch);
        z = y * std::sin(pitch) + z * std::cos(pitch) + dist;
        return {static_cast<float>(1500 + f * x / z), static_cast<float>(2000 + f * t / z)};
    }
    aq::PageSides sides() const {
        aq::PageSides s;
        for (int i = 0; i < aq::kCurvePoints; ++i) {
            const double t = static_cast<double>(i) / (aq::kCurvePoints - 1);
            s.p[0][i] = at(t, 0);
            s.p[1][i] = at(1, t);
            s.p[2][i] = at(t, 1);
            s.p[3][i] = at(0, t);
        }
        return s;
    }
};

}  // namespace

TEST(pagenet_reads_corners_from_maps) {
    double sum = 0, w = 0;
    for (int i = 0; i < 60; ++i) {
        const aq::Quad q = random_quad();
        const auto maps = ideal_maps(ring_of(q), q);
        const aq::PageOutline p = aq::page_from_maps(maps.data(), 1, kMapWidth * 10, kMapHeight * 10);
        CHECK(p.found && p.cut == 0);
        aq::Quad want = q;
        for (auto& c : want.p) c = {c.x * 10, c.y * 10};
        const double e = worst(p.quad, want) / 10;
        sum += e / 60;
        w = std::max(w, e);
        CHECK_MSG(p.confidence > 0.8f, "confidence %.2f", p.confidence);
        CHECK(p.bend < 0.01f);
    }
    std::printf("    worst corner: %.2f map pixels on average, %.2f at most\n", sum, w);
    CHECK(w < 1.0);
}

TEST(pagenet_reads_landscape_photos) {
    const aq::Quad q = random_quad();
    // The same page on a photo lying on its side: x and y swapped.
    const auto maps = ideal_maps(ring_of(q), q);
    const aq::PageOutline p = aq::page_from_maps(maps.data(), 1, kMapHeight * 10, kMapWidth * 10);
    CHECK(p.found);
    aq::PointF c[4];
    for (int i = 0; i < 4; ++i) c[i] = {q.p[i].y * 10, q.p[i].x * 10};
    CHECK(worst(p.quad, aq::order_corners(c)) < 10);
    for (int s = 0; s < 4; ++s) {
        static const int ends[4][2] = {{0, 1}, {1, 2}, {3, 2}, {0, 3}};
        CHECK(std::hypot(p.side[s][0].x - p.quad.p[ends[s][0]].x, p.side[s][0].y - p.quad.p[ends[s][0]].y) < 1);
        CHECK(std::hypot(p.side[s][16].x - p.quad.p[ends[s][1]].x, p.side[s][16].y - p.quad.p[ends[s][1]].y) < 1);
    }
}

TEST(pagenet_continues_corners_outside_the_photo) {
    const aq::Quad q{{{-5, 12}, {80, 20}, {76, 118}, {6, 110}}};
    const auto maps = ideal_maps(ring_of(q), q);
    const aq::PageOutline p = aq::page_from_maps(maps.data(), 1, kMapWidth, kMapHeight);
    CHECK(p.found);
    CHECK_MSG(worst(p.quad, q) < 2, "off by %.1f", worst(p.quad, q));
    CHECK(p.quad.p[0].x < -3);
}

TEST(pagenet_marks_sides_that_leave_the_photo) {
    const aq::Quad q{{{12, 20}, {84, 16}, {90, 180}, {4, 190}}};
    const auto maps = ideal_maps(ring_of(q), q);
    const aq::PageOutline p = aq::page_from_maps(maps.data(), 1, kMapWidth, kMapHeight);
    CHECK(p.found && p.cut == 4);
    CHECK(std::fabs(p.quad.p[2].y - kMapHeight) < 2 && std::fabs(p.quad.p[3].y - kMapHeight) < 2);
    CHECK(std::hypot(p.quad.p[0].x - 12, p.quad.p[0].y - 20) < 1.5);
}

TEST(a_side_is_followed_to_the_edge_of_the_photo) {
    // The page goes on past the right edge, and the network gives up on it a little before that.
    for (int gap = 6; gap <= 11; ++gap)
        for (int tilt = 0; tilt <= 30; tilt += 3) {
            const float drop = static_cast<float>(tilt), at_edge = 90 - drop * 86 / 110;
            const aq::Quad q{{{10, 20}, {120, 20}, {120, 90 - drop}, {10, 90}}};
            auto maps = ideal_maps(ring_of(q), q);
            for (int y = 0; y < kMapHeight; ++y)
                if (y > at_edge - gap) maps[y * kMapWidth + kMapWidth - 1] *= 0.6f;
            const aq::PageOutline p = aq::page_from_maps(maps.data(), 1, kMapWidth, kMapHeight);
            CHECK(p.found && p.cut == 2);
            CHECK_MSG(std::hypot(p.quad.p[2].x - kMapWidth, p.quad.p[2].y - at_edge) < 2, "gap %d, tilt %d: corner at %.1f,%.1f, not at 96,%.1f", gap, tilt, p.quad.p[2].x, p.quad.p[2].y, at_edge);
        }
}

TEST(turned_pages_that_run_out_of_the_photo_keep_their_corners) {
    // A sheet of A4 turned by 10 to 45 degrees, pushed over the photo's edge.
    int pages = 0;
    for (int deg = 10; deg <= 45; deg += 5)
        for (int cx = 20; cx <= 76; cx += 14)
            for (int cy = 30; cy <= 98; cy += 17) {
                const float a = deg / 57.29578f, w = 26, h = 36.8f, sx[4] = {-1, 1, 1, -1}, sy[4] = {-1, -1, 1, 1};
                aq::Quad q;
                float far = 0;
                for (int i = 0; i < 4; ++i) {
                    q.p[i] = {cx + sx[i] * w * std::cos(a) - sy[i] * h * std::sin(a), cy + sx[i] * w * std::sin(a) + sy[i] * h * std::cos(a)};
                    far = std::max({far, -q.p[i].x, q.p[i].x - kMapWidth, -q.p[i].y, q.p[i].y - kMapHeight});
                }
                if (far <= 0 || far > 17) continue;
                ++pages;
                const auto maps = ideal_maps(ring_of(q), q);
                const aq::PageOutline p = aq::page_from_maps(maps.data(), 1, kMapWidth, kMapHeight);
                CHECK(p.found && p.bend < 0.004f);
                for (const aq::PointF& c : q.p) {
                    if (c.x < 2 || c.y < 2 || c.x > kMapWidth - 2 || c.y > kMapHeight - 2) continue;
                    float near = 1e9f;
                    for (const aq::PointF& f : p.quad.p) near = std::min(near, std::hypot(f.x - c.x, f.y - c.y));
                    CHECK(near < 2);
                }
            }
    CHECK(pages > 60);
}

TEST(a_corner_far_outside_does_not_cost_the_sides_that_lead_there) {
    // Both sides of the corner leave through the right edge, and meet up to 30 map pixels behind it.
    for (int out = 14; out <= 30; out += 2) {
        const aq::Quad q{{{30, 30}, {68, 14}, {96.0f + out, 72}, {58, 100}}};
        const auto maps = ideal_maps(ring_of(q), q);
        const aq::PageOutline p = aq::page_from_maps(maps.data(), 1, kMapWidth, kMapHeight);
        CHECK(p.found);
        CHECK_MSG(worst(p.quad, q) < 3, "corner %d outside: off by %.1f", out, worst(p.quad, q));
    }
}

TEST(rounded_ends_at_the_edge_of_the_photo_are_not_a_bend) {
    // A flat page whose bottom side leaves the photo at a small angle, as the network drew it:
    // the side fades into the photo's edge.
    const aq::Quad q{{{29.3f, 28.6f}, {88.6f, 43.0f}, {75.2f, 132.3f}, {7.5f, 122.8f}}};
    const std::vector<aq::PointF> ring{q.p[0], q.p[1], {76.2f, 127.9f}, {43.6f, 127.9f}, {43.4f, 127.4f}, {41.6f, 127.2f}, {32.2f, 126.8f},
                                       {30.4f, 125.9f}, {25.6f, 125.7f}, {23.6f, 124.9f}, {19.2f, 124.8f}, {16.7f, 123.9f}, {11.6f, 123.7f}, q.p[3]};
    const auto maps = ideal_maps(ring, q);
    const aq::PageOutline p = aq::page_from_maps(maps.data(), 1, kMapWidth, kMapHeight);
    CHECK(p.found && p.cut == 4);
    CHECK_MSG(worst(p.quad, q) < 3, "off by %.1f", worst(p.quad, q));
    CHECK_MSG(p.bend < 0.006f, "bend %.4f", p.bend);
}

TEST(a_side_that_bulges_out_of_the_photo_stays_one_side) {
    for (const float bulge : {4.0f, 7.0f, 10.0f, 14.0f}) {
        const aq::Quad q{{{10, 20}, {88, 20}, {88, 108}, {10, 108}}};
        std::vector<aq::PointF> ring{q.p[0]};
        for (int i = 0; i <= 40; ++i) ring.push_back({88 + bulge * 4 * (i / 40.0f) * (1 - i / 40.0f), 20 + 88 * i / 40.0f});
        for (int i = 0; i <= 40; ++i) ring.push_back({10 + bulge * 4 * (i / 40.0f) * (1 - i / 40.0f), 108 - 88 * i / 40.0f});
        const auto maps = ideal_maps(ring, q);
        const aq::PageOutline p = aq::page_from_maps(maps.data(), 1, kMapWidth, kMapHeight);
        CHECK(p.found && worst(p.quad, q) < 1.5);
        CHECK(std::fabs(p.side[1][aq::kSidePoints / 2].x - (88 + bulge)) < 1.5);
        CHECK((p.cut & ~2) == 0 && (p.cut != 0) == (bulge > 8));
    }
}

TEST(pagenet_finds_nothing_when_there_is_nothing) {
    std::vector<float> maps(4 * kPlane, 0.02f);
    CHECK(!aq::page_from_maps(maps.data(), 1, 1000, 1000).found);
    const aq::Quad q = random_quad();
    maps = ideal_maps(ring_of(q), q);
    CHECK(aq::page_from_maps(maps.data(), 0.9f, 1000, 1000).found);
    CHECK(!aq::page_from_maps(maps.data(), 0.1f, 1000, 1000).found);
    CHECK(!aq::page_from_maps(maps.data(), std::numeric_limits<float>::quiet_NaN(), 1000, 1000).found);
    maps[77] = std::numeric_limits<float>::quiet_NaN();
    CHECK(!aq::page_from_maps(maps.data(), 1, 1000, 1000).found);
}

TEST(pagenet_survives_any_maps) {
    std::vector<float> maps(4 * kPlane);
    aq::Image photo(200, 150, 3);
    for (uint8_t& v : photo.data) v = static_cast<uint8_t>(rnd(0, 255));
    aq_page out;
    for (int i = 0; i < 120; ++i) {
        const int cell = 1 << (i % 6);
        const float level = rnd(0.2f, 0.8f);
        for (int c = 0; c < 4; ++c) {
            std::vector<float> coarse(static_cast<size_t>(kMapWidth / cell + 1) * (kMapHeight / cell + 1));
            for (float& v : coarse) v = rnd(0, 1) < level ? rnd(0.5f, 1) : rnd(0, 0.5f);
            for (int y = 0; y < kMapHeight; ++y)
                for (int x = 0; x < kMapWidth; ++x) maps[(c * kMapHeight + y) * kMapWidth + x] = coarse[y / cell * (kMapWidth / cell + 1) + x / cell];
        }
        const int rc = aq_page_find({photo.data.data(), 200, 150, 3, 600}, maps.data(), 1, 1, &out);
        CHECK(rc == AQ_OK || rc == AQ_ERR_NOT_FOUND);
        if (rc == AQ_OK)
            for (float v : out.quad) CHECK(std::isfinite(v) && std::fabs(v) < 1000);
    }
}

TEST(refine_moves_the_outline_onto_the_paper) {
    // Dark table, bright page; the maps are half a map pixel off.
    aq::Image photo(768, 1024, 3);
    const aq::Quad truth{{{130, 160}, {640, 118}, {668, 880}, {96, 900}}};
    const auto ring = ring_of(truth);
    for (int y = 0; y < 1024; ++y)
        for (int x = 0; x < 768; ++x) {
            const bool in = inside(ring, x + 0.5f, y + 0.5f);
            const bool text = in && y % 24 < 5 && x % 90 < 70;
            for (int c = 0; c < 3; ++c) photo.at(x, y, c) = static_cast<uint8_t>((in ? (text ? 90 : 215) : 95) + rnd(-8, 8));
        }
    aq::Quad off;
    for (int i = 0; i < 4; ++i) off.p[i] = {truth.p[i].x / 8 + 0.5f, truth.p[i].y / 8 - 0.45f};
    const auto maps = ideal_maps(ring_of(off), off);
    aq::PageOutline p = aq::page_from_maps(maps.data(), 1, 768, 1024);
    CHECK(p.found);
    const double before = worst(p.quad, truth);
    aq::refine_outline(photo, maps.data(), &p);
    const double after = worst(p.quad, truth);
    std::printf("    corners off by %.1f pixels before, %.1f after\n", before, after);
    CHECK(after < 1.2 && after < before / 3);
}

TEST(refine_keeps_the_corners_of_bent_pages) {
    // Top and bottom hang down in the middle, more and more.
    double before = 0, after = 0;
    for (const float sag : {30.0f, 60.0f, 90.0f, -60.0f}) {
        const auto edge = [&](float x, float y) { const float u = (x - 122) / 520; return y + 4 * sag * u * (1 - u); };
        const aq::Quad truth{{{122, 130}, {642, 130}, {642, 870}, {122, 870}}};
        std::vector<aq::PointF> ring;
        for (int i = 0; i <= 40; ++i) ring.push_back({122 + 13.0f * i, edge(122 + 13.0f * i, 130)});
        for (int i = 40; i >= 0; --i) ring.push_back({122 + 13.0f * i, edge(122 + 13.0f * i, 870)});
        aq::Image photo(768, 1024, 3);
        for (int y = 0; y < 1024; ++y)
            for (int x = 0; x < 768; ++x) {
                const float at = x + 0.5f;
                const bool in = at > 122 && at < 642 && y + 0.5f > edge(at, 130) && y + 0.5f < edge(at, 870);
                for (int c = 0; c < 3; ++c) photo.at(x, y, c) = static_cast<uint8_t>((in ? 220 : 100) + rnd(-8, 8));
            }
        for (aq::PointF& q : ring) q = {q.x / 8 + 0.4f, q.y / 8 - 0.3f};
        const aq::Quad off{{ring[0], ring[40], ring[41], ring[81]}};
        const auto maps = ideal_maps(ring, off);
        aq::PageOutline p = aq::page_from_maps(maps.data(), 1, 768, 1024);
        CHECK(p.found && p.bend > 0.01f);
        before = std::max(before, worst(p.quad, truth));
        aq::refine_outline(photo, maps.data(), &p);
        after = std::max(after, worst(p.quad, truth));
        for (const int side : {0, 2})
            for (const aq::PointF& q : p.side[side]) CHECK_MSG(std::fabs(q.y - edge(q.x, side ? 870 : 130)) < 2, "sag %.0f: %.1f off at %.0f", sag, q.y - edge(q.x, side ? 870 : 130), q.x);
    }
    std::printf("    corners off by at most %.1f pixels before, %.1f after\n", before, after);
    CHECK(after < 2.5);
}

// A finger: everything within `r` of the line from (x0, y0) to (x1, y1), in photo pixels.
struct Finger {
    float x0, y0, x1, y1, r;
    bool covers(float x, float y, float more = 0) const {
        const float dx = x1 - x0, dy = y1 - y0, t = std::clamp(((x - x0) * dx + (y - y0) * dy) / (dx * dx + dy * dy), 0.0f, 1.0f);
        return std::hypot(x - x0 - t * dx, y - y0 - t * dy) < r + more;
    }
};

TEST(a_finger_on_the_edge_does_not_bend_the_page) {
    // Flat pages and bent ones, 768 x 1024. Under the finger the network's
    // outline bulges, or cuts off the corner.
    const auto look = [](float sag, const std::vector<Finger>& fingers, float bulge, const char* what, bool corner, bool noticed = true) {
        const auto edge = [&](float x, float y) { const float u = (x - 122) / 520; return y + 4 * sag * u * (1 - u); };
        const aq::Quad truth{{{122, 130}, {642, 130}, {642, 870}, {122, 870}}};
        const auto on_page = [&](float x, float y) { return x > 122 && x < 642 && y > edge(x, 130) && y < edge(x, 870); };
        const auto under = [&](float x, float y, float more) {
            return std::any_of(fingers.begin(), fingers.end(), [&](const Finger& f) { return f.covers(x, y, more); });
        };
        aq::Image photo(768, 1024, 3);
        for (int y = 0; y < 1024; ++y)
            for (int x = 0; x < 768; ++x) {
                const bool skin = under(x + 0.5f, y + 0.5f, 0), in = on_page(x + 0.5f, y + 0.5f);
                const int rgb[3] = {skin ? 205 : in ? 225 : 110, skin ? 150 : in ? 225 : 90, skin ? 125 : in ? 220 : 70};
                for (int c = 0; c < 3; ++c) photo.at(x, y, c) = static_cast<uint8_t>(rgb[c] + rnd(-8, 8));
            }
        std::vector<float> maps(4 * kPlane, 0.0f);
        for (int y = 0; y < kMapHeight; ++y)
            for (int x = 0; x < kMapWidth; ++x) {
                int n = 0, skin = 0;
                for (int s = 0; s < 64; ++s) {
                    const float px = 8 * (x + (s % 8 + 0.5f) / 8), py = 8 * (y + (s / 8 + 0.5f) / 8);
                    const bool f = under(px, py, 0);
                    skin += f;
                    // Grows or shrinks towards the middle of the page.
                    const float k = under(px, py, 12) ? 1 + bulge / 300 : 1;
                    n += on_page(382 + (px - 382) / k, 500 + (py - 500) / k);
                }
                const int i = y * kMapWidth + x;
                maps[i] = n / 64.0f;
                maps[kPlane + i] = n > 0 && n < 64 ? 1.0f : 0.0f;
                maps[3 * kPlane + i] = noticed ? skin / 64.0f : 0.0f;
                for (const aq::PointF& c : truth.p) {
                    const float dx = x + 0.5f - c.x / 8, dy = y + 0.5f - c.y / 8, heat = std::exp(-(dx * dx + dy * dy) / 4.5f);
                    if (!under(c.x, c.y, 0)) maps[2 * kPlane + i] = std::max(maps[2 * kPlane + i], heat);
                }
            }
        aq::PageOutline p = aq::page_from_maps(maps.data(), 1, 768, 1024);
        CHECK_MSG(p.found, "%s", what);
        aq::refine_outline(photo, maps.data(), &p);
        double off = 0;
        for (const int side : {0, 2})
            for (const aq::PointF& q : p.side[side]) off = std::max(off, std::fabs(static_cast<double>(q.y) - edge(q.x, side ? 870 : 130)));
        for (const int side : {1, 3})
            for (const aq::PointF& q : p.side[side]) off = std::max(off, std::fabs(static_cast<double>(q.x) - (side == 1 ? 642 : 122)));
        std::printf("    %s: bend %.4f, corners off by %.1f, sides by %.1f\n", what, p.bend, worst(p.quad, truth), off);
        CHECK_MSG(sag == 0 ? p.bend < 0.002f : p.bend > 0.01f, "%s: bend %.4f", what, p.bend);
        CHECK_MSG(worst(p.quad, truth) < (corner ? 6 : 3), "%s: corners off by %.1f", what, worst(p.quad, truth));
        if (sag == 0) CHECK_MSG(off < (corner ? 6 : 3), "%s: sides off by %.1f", what, off);
        else CHECK_MSG(off < 12, "%s: sides off by %.1f", what, off);
    };
    const Finger right{800, 480, 590, 500, 45}, left{-40, 560, 180, 540, 50}, below{380, 1060, 400, 800, 42}, top_left{-20, 40, 170, 180, 45};
    look(0, {right}, 22, "flat, finger on the right", false);
    look(0, {right}, -22, "flat, finger on the right, cut in", false);
    look(0, {right, left}, 18, "flat, thumbs on both sides", false);
    look(0, {below, left}, 26, "flat, fingers below and on the left", false);
    look(0, {top_left}, -30, "flat, finger over a corner", true);
    look(0, {right}, 22, "flat, finger the network missed", false, false);
    look(0, {below, left}, -26, "flat, two fingers the network missed", false, false);
    look(45, {right}, 18, "bent, finger on a straight side", false);
    look(45, {below}, 18, "bent, finger on a bent side", false);
    look(-45, {right, left}, -18, "bent the other way, thumbs on both sides", false);
}

TEST(sides_that_really_bend_are_not_straightened) {
    // No finger here: a top edge that hangs down a little, a corner that curls
    // up, and a ridge across the sheet. 768 x 1024 pixels.
    struct Case {
        const char* what;
        float arch, curl, ridge;
        double corners;
    };
    for (const Case& c : {Case{"arched a little", 12, 0, 0, 3}, Case{"arched more", 24, 0, 0, 3}, Case{"curled corner", 0, 40, 0, 30}, Case{"small curl", 0, 15, 0, 13}, Case{"ridge", 0, 0, 16, 3}}) {
        // Points along the outline, clockwise from the top left corner.
        std::vector<aq::PointF> ring;
        const auto bend_in = [](float t) { const float z = std::max(0.0f, t); return z * z; };
        const auto wave = [&](float t) { const float z = (t - 0.5f) / 0.15f; return c.ridge * std::exp(-z * z); };
        for (int i = 0; i <= 40; ++i) {
            const float t = i / 40.0f;
            ring.push_back({122 + (520 - c.curl) * t, 130 + 4 * c.arch * t * (1 - t) + c.curl * bend_in((520 * t - 440) / 80)});
        }
        for (int i = 1; i <= 40; ++i) {
            const float t = i / 40.0f;
            ring.push_back({642 - c.curl * bend_in((80 - 740 * t) / 80) + wave(t), 130 + c.curl + (740 - c.curl) * t});
        }
        for (int i = 1; i <= 40; ++i) ring.push_back({642 - 13.0f * i, 870});
        for (int i = 1; i < 40; ++i) ring.push_back({122 + wave(1 - i / 40.0f), 870 - 18.5f * i});
        const aq::Quad truth{{ring[0], ring[40], ring[80], ring[120]}};
        aq::Image photo(768, 1024, 3);
        for (int y = 0; y < 1024; ++y)
            for (int x = 0; x < 768; ++x) {
                const bool in = inside(ring, x + 0.5f, y + 0.5f);
                for (int k = 0; k < 3; ++k) photo.at(x, y, k) = static_cast<uint8_t>((in ? 225 : 100) + rnd(-8, 8));
            }
        std::vector<aq::PointF> small(ring);
        for (aq::PointF& q : small) q = {q.x / 8, q.y / 8};
        const auto maps = ideal_maps(small, {{small[0], small[40], small[80], small[120]}});
        aq::PageOutline p = aq::page_from_maps(maps.data(), 1, 768, 1024);
        CHECK(p.found);
        aq::refine_outline(photo, maps.data(), &p);
        std::printf("    %s: bend %.4f, corners off by %.1f\n", c.what, p.bend, worst(p.quad, truth));
        CHECK_MSG(p.bend > 0.004f, "%s: bend %.4f", c.what, p.bend);
        CHECK_MSG(worst(p.quad, truth) < c.corners, "%s: corners off by %.1f", c.what, worst(p.quad, truth));
    }
}

TEST(a_clear_corner_at_the_photos_border_stays_where_it_is) {
    // The sides curl next to the corner, so that their straight parts seem to
    // meet outside the photo. 768 x 1024 pixels.
    struct Case {
        const char* what;
        aq::PointF meet, corner;  // where the straight parts meet, and the corner
    };
    for (const Case& c : {Case{"in view", {-44, 80}, {5, 110}}, Case{"at the border", {-40, 70}, {1, 104}}}) {
        const aq::PointF q[4] = {c.meet, {600, 30}, {740, 900}, {120, 985}};
        std::vector<aq::PointF> ring;
        for (int s = 0; s < 4; ++s)
            for (int i = 0; i < 40; ++i) {
                const float t = i / 40.0f, l = s == 0 ? t * 640 : s == 3 ? (1 - t) * 920 : 1e9f, z = std::max(0.0f, 1 - l / 150);
                ring.push_back({q[s].x * (1 - t) + q[(s + 1) & 3].x * t + (c.corner.x - c.meet.x) * z * z, q[s].y * (1 - t) + q[(s + 1) & 3].y * t + (c.corner.y - c.meet.y) * z * z});
            }
        std::vector<aq::PointF> small(ring);
        for (aq::PointF& p : small) p = {p.x / 8, p.y / 8};
        const auto maps = ideal_maps(small, {{small[0], small[40], small[80], small[120]}});
        const aq::PageOutline p = aq::page_from_maps(maps.data(), 1, 768, 1024);
        CHECK(p.found);
        CHECK_MSG(worst(p.quad, {{ring[0], ring[40], ring[80], ring[120]}}) < 16, "%s: corner at %.0f, %.0f", c.what, p.quad.p[0].x, p.quad.p[0].y);
    }
}

TEST(a_flat_pages_corner_outside_the_photo_stays_outside) {
    // The corner on the right lies 4.6 map pixels outside, and the network
    // shows a corner where the side leaves the photo.
    const aq::Quad page{{{28.5f, 5.5f}, {100.6f, 16.9f}, {76.7f, 120.1f}, {2.5f, 106}}};
    for (const float heat : {0.6f, 0.9f}) {
        auto maps = ideal_maps(ring_of(page), page);
        for (int y = 0; y < kMapHeight; ++y)
            for (int x = 0; x < kMapWidth; ++x) {
                const float dx = x + 0.5f - 95.3f, dy = y + 0.5f - 20.3f;
                float& c = maps[2 * kPlane + y * kMapWidth + x];
                c = std::max(c, heat * std::exp(-(dx * dx + dy * dy) / 4.5f));
            }
        const aq::PageOutline p = aq::page_from_maps(maps.data(), 1, kMapWidth, kMapHeight);
        CHECK(p.found && p.cut);
        CHECK_MSG(worst(p.quad, page) < 1, "heat %.1f: off by %.1f", heat, worst(p.quad, page));
    }
}

TEST(a_page_that_leaves_the_photo_is_not_clipped_at_its_border) {
    // Sides that arch, and a network that is a little less sure right at the border.
    const aq::Quad page{{{2, 5}, {95, 2}, {100, 126}, {4, 129}}};
    std::vector<aq::PointF> ring;
    for (int s = 0; s < 4; ++s)
        for (int i = 0; i < 40; ++i) {
            const float t = i / 40.0f, z = s ? 1 - t : t;
            const float up = s & 1 ? 0 : -16 * z * (1 - z) - 18 * z * (1 - z) * (1 - 2 * z);
            const aq::PointF a = page.p[s], b = page.p[(s + 1) & 3];
            ring.push_back({a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t + up});
        }
    auto maps = ideal_maps(ring, page);
    for (int y = 0; y < kMapHeight; ++y)
        for (int x = 0; x < kMapWidth; ++x) {
            const int i = y * kMapWidth + x;
            if (!x || !y || x == kMapWidth - 1 || y == kMapHeight - 1) maps[i] *= 0.95f;
            maps[kPlane + i] *= 0.9f;
        }
    const aq::PageOutline p = aq::page_from_maps(maps.data(), 1, kMapWidth, kMapHeight);
    CHECK(p.found && p.cut);
    CHECK_MSG(worst(p.quad, page) < 2.5, "off by %.1f", worst(p.quad, page));
}

TEST(a_strip_of_table_next_to_the_page_is_left_out) {
    // The network is almost sure that the strip on the right belongs to the
    // page, but sees the page's edge in between. In map pixels.
    const aq::Quad page{{{12, 14}, {68, 17}, {66, 108}, {10, 104}}};
    const std::vector<aq::PointF> strip = {{68, 17}, {84, 10}, {83, 118}, {66, 108}};
    auto maps = ideal_maps(ring_of(page), page);
    for (int y = 0; y < kMapHeight; ++y)
        for (int x = 0; x < kMapWidth; ++x)
            if (inside(strip, x + 0.5f, y + 0.5f)) maps[y * kMapWidth + x] = std::max(maps[y * kMapWidth + x], 0.7f);
    const aq::PageOutline p = aq::page_from_maps(maps.data(), 1, kMapWidth, kMapHeight);
    CHECK(p.found);
    CHECK_MSG(worst(p.quad, page) < 1.5, "off by %.1f", worst(p.quad, page));
    CHECK_MSG(p.confidence > 0.8f, "confidence %.2f", p.confidence);
    // Without that edge the strip stays, and the outline is trusted less.
    for (int i = 0; i < kPlane; ++i) {
        const int x = i % kMapWidth;
        if (x > 60) maps[kPlane + i] = 0;
    }
    const aq::PageOutline q = aq::page_from_maps(maps.data(), 1, kMapWidth, kMapHeight);
    CHECK_MSG(q.confidence < p.confidence - 0.1f, "confidence %.2f", q.confidence);
}

TEST(a_large_picture_on_the_page_is_not_cut_off) {
    // The network is a little less sure of the page where a dark picture is
    // printed on it, and sees the picture's edge as well as the page's.
    const aq::Quad page{{{12, 14}, {80, 17}, {78, 108}, {10, 104}}};
    const std::vector<aq::PointF> picture = {{12, 14}, {42, 15.3f}, {40, 105.8f}, {10, 104}};
    auto maps = ideal_maps(ring_of(page), page);
    for (int y = 0; y < kMapHeight; ++y)
        for (int x = 0; x < kMapWidth; ++x) {
            const int i = y * kMapWidth + x;
            if (!inside(picture, x + 0.5f, y + 0.5f)) continue;
            maps[i] = std::min(maps[i], 0.7f);
            if (x < 38) maps[kPlane + i] *= 0.3f;
            else maps[kPlane + i] = 1;
        }
    const aq::PageOutline p = aq::page_from_maps(maps.data(), 1, kMapWidth, kMapHeight);
    CHECK(p.found);
    CHECK_MSG(worst(p.quad, page) < 2.5, "off by %.1f", worst(p.quad, page));
}

TEST(half_a_page_is_never_sure) {
    // A picture on the upper part of the page with a very dark patch: the
    // outline of the whole page looks odd, the one of the lower part does not.
    const aq::Quad page{{{12, 14}, {80, 17}, {78, 108}, {10, 104}}};
    auto maps = ideal_maps(ring_of(page), page);
    for (int y = 0; y < kMapHeight; ++y)
        for (int x = 0; x < kMapWidth; ++x) {
            const int i = y * kMapWidth + x;
            if (y < 60) maps[i] *= 0.7f;
            if (y < 60 && x >= 28 && x < 60) maps[i] *= 0.3f;
            if ((y == 59 || y == 60) && x > 11 && x < 79) maps[kPlane + i] = 1;
        }
    const aq::PageOutline p = aq::page_from_maps(maps.data(), 1, kMapWidth, kMapHeight);
    CHECK_MSG(!p.found || p.confidence < 0.3f || worst(p.quad, page) < 3, "confidence %.2f, off by %.1f", p.confidence, worst(p.quad, page));
}

TEST(page_input_is_normalised_and_transposed) {
    aq::Image img(400, 300, 3);
    for (int y = 0; y < 300; ++y)
        for (int x = 0; x < 400; ++x) { img.at(x, y, 0) = x < 200 ? 255 : 0; img.at(x, y, 1) = y < 150 ? 255 : 0; img.at(x, y, 2) = 128; }
    std::vector<float> in(AQ_PAGE_INPUT_FLOATS);
    CHECK(aq_page_input({img.data.data(), 400, 300, 3, 1200}, in.data()) == AQ_OK);
    const int plane = aq::kNetWidth * aq::kNetHeight;
    const auto at = [&](int c, int x, int y) { return in[static_cast<size_t>(c) * plane + y * aq::kNetWidth + x]; };
    // Landscape photo: x of the photo runs down the input.
    CHECK(at(0, 90, 20) > 1.9f && at(0, 90, 230) < -1.9f);
    CHECK(at(1, 20, 90) > 1.9f && at(1, 170, 90) < -1.9f);
    CHECK(std::fabs(at(2, 50, 50)) < 0.02f);
}

TEST(bent_sheets_are_flattened) {
    double bent_worst = 0, flat_worst = 0;
    for (const double bend : {0.5, 1.0, -0.8})
        for (const double turn : {0.0, 0.35, -0.3})
            for (const double pitch : {0.0, 0.4}) {
                const Bent b{turn, pitch, bend, 3000};
                const aq::PageSides s = b.sides();
                const aq::SheetMap m = aq::flatten_sheet(s, 3000, 4000, 3000);
                CHECK(!m.empty());
                CHECK_MSG(std::fabs(m.aspect * 297 / 210 - 1) < 0.02, "proportions off by %.1f%%", 100 * (m.aspect * 297 / 210 - 1));
                aq::Homography h;
                const aq::PointF unit[4] = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
                const aq::PointF c[4] = {b.at(0, 0), b.at(1, 0), b.at(1, 1), b.at(0, 1)};
                CHECK(aq::solve_homography(unit, c, &h));
                const double height = std::hypot(c[3].x - c[0].x, c[3].y - c[0].y);
                for (double u : {0.0, 0.25, 0.5, 0.8, 1.0})
                    for (double v : {0.0, 0.3, 0.5, 1.0}) {
                        const aq::PointF t = b.at(u, v), a = m.at(u, v), f = h.apply({static_cast<float>(u), static_cast<float>(v)});
                        bent_worst = std::max(bent_worst, std::hypot(a.x - t.x, a.y - t.y) / height);
                        flat_worst = std::max(flat_worst, std::hypot(f.x - t.x, f.y - t.y) / height);
                    }
            }
    std::printf("    bent pages off by at most %.2f%% of the height (as a flat page: %.1f%%)\n", bent_worst * 100, flat_worst * 100);
    CHECK(bent_worst < 0.01);
}

TEST(sides_that_no_bend_explains_still_come_out_straight) {
    // Both ends hang down alike and the page gets no narrower: paper seen by a
    // lens cannot look like this, a crumpled or badly outlined page can.
    aq::PageSides s;
    const auto sag = [](float t) { return 4 * 160 * t * (1 - t); };
    for (int i = 0; i < aq::kCurvePoints; ++i) {
        const float t = static_cast<float>(i) / (aq::kCurvePoints - 1);
        s.p[0][i] = {190 + 820 * t, 170 + sag(t)};
        s.p[1][i] = {1010, 170 + 1160 * t};
        s.p[2][i] = {190 + 820 * t, 1330 + sag(t)};
        s.p[3][i] = {190, 170 + 1160 * t};
    }
    const aq::SheetMap m = aq::flatten_sheet(s, 1200, 1600, 1200);
    CHECK(!m.empty());
    CHECK(m.aspect > 0.65 && m.aspect < 0.85);
    for (int i = 0; i <= 16; ++i)
        for (const float v : {0.0f, 0.4f, 1.0f}) {
            const aq::PointF p = m.at(i / 16.0, v);
            const float t = (p.x - 190) / 820;
            CHECK_MSG(std::fabs(p.y - (170 + 1160 * v + sag(t))) < 6, "%.1f off at %d", p.y - (170 + 1160 * v + sag(t)), i);
        }
}

TEST(sheets_bent_the_other_way_and_turned_pages) {
    // Turn the photo of a bent sheet by a quarter: now top and bottom are the straight sides.
    const Bent b{0.2, 0.3, 0.9, 3000};
    const aq::PageSides s = b.sides();
    aq::PageSides r;
    const auto turn = [](aq::PointF p) { return aq::PointF{4000 - p.y, p.x}; };
    for (int i = 0; i < aq::kCurvePoints; ++i) {
        r.p[0][i] = turn(s.p[3][aq::kCurvePoints - 1 - i]);  // old left side, bottom to top
        r.p[1][i] = turn(s.p[0][i]);
        r.p[2][i] = turn(s.p[1][aq::kCurvePoints - 1 - i]);
        r.p[3][i] = turn(s.p[2][i]);
    }
    const aq::SheetMap m = aq::flatten_sheet(r, 4000, 3000, 3000);
    CHECK(!m.empty());
    CHECK(std::fabs(m.aspect * 210 / 297 - 1) < 0.02);
    const aq::PointF want = turn(b.at(0.3, 0.6)), got = m.at(0.4, 0.3);
    CHECK_MSG(std::hypot(want.x - got.x, want.y - got.y) < 20, "off by %.1f", std::hypot(want.x - got.x, want.y - got.y));
}

TEST(bent_page_renders_straight_lines) {
    // A sheet with a ruled grid, bent: after flattening every line is straight.
    const Bent b{0.25, 0.2, 0.9, 750, 210, 297, 480};
    aq::Image photo(750, 1000, 1);
    std::fill(photo.data.begin(), photo.data.end(), uint8_t{60});
    const auto shift = [&](double u, double v) { const aq::PointF p = b.at(u, v); return aq::PointF{p.x - 1500 + 375, p.y - 2000 + 500}; };
    for (int j = 0; j <= 3000; ++j)
        for (int i = 0; i <= 2200; ++i) {
            const double u = i / 2200.0, v = j / 3000.0;
            const aq::PointF p = shift(u, v);
            const int x = static_cast<int>(p.x), y = static_cast<int>(p.y);
            if (x < 0 || y < 0 || x >= 750 || y >= 1000) continue;
            photo.at(x, y) = std::fabs(std::fmod(v * 10 + 0.5, 1.0) - 0.5) < 0.06 ? 20 : 230;
        }
    aq::RenderSpec spec;
    spec.has_quad = spec.has_sides = true;
    spec.sides = b.sides();
    for (auto& side : spec.sides.p)
        for (auto& p : side) p = {p.x - 1500 + 375, p.y - 2000 + 500};
    spec.quad = {{spec.sides.p[0][0], spec.sides.p[0][16], spec.sides.p[2][16], spec.sides.p[2][0]}};
    double bow[2];
    for (int bent = 0; bent < 2; ++bent) {
        spec.has_sides = bent;
        const aq::PageDims d = aq::render_dims(750, 1000, 1, spec);
        CHECK(d.width > 0);
        aq::Image out(d.width, d.height, 1);
        CHECK(aq::render_page(photo, spec, out));
        // Follow the line in the middle of the page across the sheet.
        double lo = 1e9, hi = -1e9;
        for (int x = d.width / 20; x < d.width * 19 / 20; x += 7) {
            double sum = 0, w = 0;
            for (int y = d.height * 46 / 100; y < d.height * 54 / 100; ++y) { const double k = 255 - out.at(x, y); if (k > 90) { sum += k * y; w += k; } }
            if (w > 0) { lo = std::min(lo, sum / w); hi = std::max(hi, sum / w); }
        }
        bow[bent] = (hi - lo) / d.height;
    }
    std::printf("    a line across the page bends by %.2f%% of the height, %.2f%% after flattening\n", bow[0] * 100, bow[1] * 100);
    CHECK(bow[1] < 0.004 && bow[1] < bow[0] / 3);
}

TEST(flattening_survives_any_sides) {
    for (int i = 0; i < 120; ++i) {
        aq::PageSides s;
        const aq::Quad q{{{rnd(0, 400), rnd(0, 400)}, {rnd(600, 1000), rnd(0, 400)}, {rnd(600, 1000), rnd(600, 1000)}, {rnd(0, 400), rnd(600, 1000)}}};
        static const int ends[4][2] = {{0, 1}, {1, 2}, {3, 2}, {0, 3}};
        const float wild = rnd(0, 1) < 0.5f ? 200.0f : 20.0f;
        for (int k = 0; k < 4; ++k) {
            const aq::PointF a = q.p[ends[k][0]], c = q.p[ends[k][1]];
            const float bx = rnd(-wild, wild), by = rnd(-wild, wild), j = rnd(0, 6);
            for (int t = 0; t < aq::kCurvePoints; ++t) {
                const float f = static_cast<float>(t) / (aq::kCurvePoints - 1), g = 4 * f * (1 - f);
                s.p[k][t] = {a.x + (c.x - a.x) * f + bx * g + rnd(-j, j), a.y + (c.y - a.y) * f + by * g + rnd(-j, j)};
            }
        }
        const aq::SheetMap m = aq::flatten_sheet(s, 1000, 1000, rnd(0, 1) < 0.1f ? 1e-3 : 750);
        if (m.empty()) continue;
        CHECK(m.aspect > 0.04 && m.aspect < 25);
        const aq::WarpMesh mesh = aq::sheet_mesh(m, 300, 400, i & 3);
        for (const aq::PointF& p : mesh.node) CHECK(std::isfinite(p.x) && std::fabs(p.x) < 5000 && std::isfinite(p.y) && std::fabs(p.y) < 5000);
    }
}
