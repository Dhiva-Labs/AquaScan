#include <cmath>

#include "aquascan/geometry.h"
#include "check.h"

using aq::PointF;

TEST(homography_maps_corners) {
    const PointF src[4] = {{12, 30}, {580, 8}, {640, 470}, {20, 410}};
    const PointF dst[4] = {{0, 0}, {500, 0}, {500, 700}, {0, 700}};
    aq::Homography h;
    CHECK(aq::solve_homography(src, dst, &h));
    for (int i = 0; i < 4; ++i) {
        const PointF p = h.apply(src[i]);
        CHECK_MSG(std::fabs(p.x - dst[i].x) < 1e-3 && std::fabs(p.y - dst[i].y) < 1e-3, "corner %d -> %f,%f", i, p.x,
                  p.y);
    }
    // Inverse round trip on an interior point.
    aq::Homography inv;
    CHECK(aq::solve_homography(dst, src, &inv));
    const PointF q = inv.apply(h.apply({300, 200}));
    CHECK(std::fabs(q.x - 300) < 1e-2 && std::fabs(q.y - 200) < 1e-2);
}

TEST(homography_rejects_degenerate) {
    const PointF src[4] = {{0, 0}, {1, 1}, {2, 2}, {3, 3}};
    const PointF dst[4] = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
    aq::Homography h;
    CHECK(!aq::solve_homography(src, dst, &h));
}

TEST(order_corners_any_input_order) {
    const PointF tl{100, 120}, tr{900, 80}, br{950, 700}, bl{60, 660};
    const PointF orders[3][4] = {{br, tl, bl, tr}, {bl, br, tr, tl}, {tr, bl, tl, br}};
    for (const auto& o : orders) {
        const aq::Quad q = aq::order_corners(o);
        CHECK(q.p[0].x == tl.x && q.p[0].y == tl.y);
        CHECK(q.p[1].x == tr.x && q.p[1].y == tr.y);
        CHECK(q.p[2].x == br.x && q.p[2].y == br.y);
        CHECK(q.p[3].x == bl.x && q.p[3].y == bl.y);
    }
}

TEST(output_size_uses_longest_edges) {
    aq::Quad q;
    q.p[0] = {0, 0};
    q.p[1] = {400, 0};
    q.p[2] = {380, 600};
    q.p[3] = {20, 590};
    int w = 0, h = 0;
    aq::quad_output_size(q, &w, &h);
    CHECK(w == 400);
    CHECK(h == 600);
    CHECK(aq::quad_is_convex(q));
}

TEST(warp_flattens_known_region) {
    // Left half dark, right half light; warp a skewed quad around the
    // whole image and check the halves survive.
    aq::Image img(200, 100, 1);
    for (int y = 0; y < 100; ++y)
        for (int x = 0; x < 200; ++x) img.at(x, y) = x < 100 ? 20 : 220;
    aq::Quad q;
    q.p[0] = {0, 0};
    q.p[1] = {200, 0};
    q.p[2] = {200, 100};
    q.p[3] = {0, 100};
    const aq::Image out = aq::warp_perspective(img, q, 100, 50);
    CHECK(out.width == 100 && out.height == 50);
    CHECK(out.at(10, 25) < 40);
    CHECK(out.at(90, 25) > 200);
}
