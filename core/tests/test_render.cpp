#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <limits>
#include <new>
#include <vector>

#include "aquascan/render.h"
#include "aquascan/scan_api.h"
#include "aquascan/warp.h"
#include "check.h"
#include "parallel.h"

namespace {

aq::Image noise(int w, int h, int ch, unsigned seed = 1) {
    aq::Image img(w, h, ch);
    unsigned s = seed;
    for (uint8_t& v : img.data) {
        s = s * 1664525u + 1013904223u;
        v = static_cast<uint8_t>(s >> 24);
    }
    return img;
}

aq_image_view view(const aq::Image& i) { return {i.data.data(), i.width, i.height, i.channels, static_cast<int>(i.stride())}; }

// Pinhole photo of a w x h sheet, tilted. Returns its corners in pixels.
aq::Quad shoot(double w, double h, double pitch, double yaw, double roll, double dist, double f, double cx, double cy) {
    aq::Quad q;
    const double sx[4] = {-1, 1, 1, -1}, sy[4] = {-1, -1, 1, 1};
    for (int i = 0; i < 4; ++i) {
        double x = sx[i] * w / 2, y = sy[i] * h / 2, z = 0;
        double t = x * std::cos(roll) - y * std::sin(roll);
        y = x * std::sin(roll) + y * std::cos(roll);
        x = t;
        t = y * std::cos(pitch) - z * std::sin(pitch);
        z = y * std::sin(pitch) + z * std::cos(pitch);
        y = t;
        t = x * std::cos(yaw) + z * std::sin(yaw);
        z = -x * std::sin(yaw) + z * std::cos(yaw);
        x = t;
        z += dist;
        q.p[i] = {static_cast<float>(cx + f * x / z), static_cast<float>(cy + f * y / z)};
    }
    return q;
}

}  // namespace

TEST(render_whole_photo_is_exact) {
    const aq::Image img = noise(130, 97, 3);
    for (int turns = 0; turns < 4; ++turns) {
        aq::RenderSpec s;
        s.turns = turns;
        const aq::PageDims d = aq::render_dims(img.width, img.height, 3, s);
        aq::Image out(d.width, d.height, d.channels);
        CHECK(aq::render_page(img, s, out));
        CHECK(out.data == aq::rotate90(img, turns).data);
    }
}

TEST(warp_identity_is_exact_and_turns_match_rotate) {
    // A quad equal to the photo must give back the photo, not a blurred copy.
    const aq::Image img = noise(203, 151, 3);
    const aq::Quad full{{{0, 0}, {203, 0}, {203, 151}, {0, 151}}};
    for (int turns = 0; turns < 4; ++turns) {
        const aq::Image want = aq::rotate90(img, turns);
        aq::Image out(want.width, want.height, 3);
        CHECK(aq::warp_with_mesh(img, aq::perspective_mesh(full, out.width, out.height, turns), out));
        int worst = 0;
        for (size_t i = 0; i < out.data.size(); ++i) worst = std::max(worst, std::abs(out.data[i] - want.data[i]));
        CHECK_MSG(worst <= 1, "turns %d: off by %d", turns, worst);
    }
}

TEST(warp_reads_rgba_like_rgb) {
    const aq::Image rgb = noise(160, 120, 3);
    aq::Image rgba(160, 120, 4);
    for (size_t i = 0; i < 160u * 120u; ++i) {
        for (int c = 0; c < 3; ++c) rgba.data[i * 4 + c] = rgb.data[i * 3 + c];
        rgba.data[i * 4 + 3] = 7;
    }
    const aq::Quad q{{{10, 8}, {150, 14}, {141, 110}, {6, 102}}};
    for (const auto& size : {std::pair<int, int>{140, 100}, {47, 33}}) {
        aq::Image a(size.first, size.second, 3), b(size.first, size.second, 3);
        const aq::WarpMesh m = aq::perspective_mesh(q, a.width, a.height);
        CHECK(aq::warp_with_mesh(rgb, m, a) && aq::warp_with_mesh(rgba, m, b));
        CHECK(a.data == b.data);
    }
}

TEST(warp_same_result_on_any_number_of_cores) {
    const aq::Image img = noise(700, 900, 3);
    aq::RenderSpec s;
    s.has_quad = true;
    s.quad = {{{40, 30}, {650, 60}, {600, 860}, {70, 820}}};
    for (int f = 0; f <= 4; ++f) {
        s.filter = static_cast<aq::Filter>(f);
        const aq::PageDims d = aq::render_dims(700, 900, 3, s);
        aq::Image one(d.width, d.height, d.channels), many = one;
        aq::set_worker_threads(1);
        CHECK(aq::render_page(img, s, one));
        aq::set_worker_threads(5);
        CHECK(aq::render_page(img, s, many));
        aq::set_worker_threads(0);
        CHECK_MSG(one.data == many.data, "filter %d", f);
    }
}

TEST(warp_outside_the_photo_is_white) {
    aq::Image img(100, 100, 3);
    std::fill(img.data.begin(), img.data.end(), uint8_t{40});
    const aq::Quad q{{{-30, 0}, {70, 0}, {70, 100}, {-30, 100}}};
    aq::Image out(100, 100, 3);
    CHECK(aq::warp_with_mesh(img, aq::perspective_mesh(q, 100, 100), out));
    CHECK(out.at(5, 50, 0) == 255 && out.at(25, 50, 1) == 255);
    CHECK(out.at(40, 50, 2) == 40);
}

TEST(shrinking_warp_averages_instead_of_aliasing) {
    // One-pixel checkerboard: any skipped pixel would show as pure 0 or 255.
    aq::Image img(800, 800, 1);
    for (int y = 0; y < 800; ++y)
        for (int x = 0; x < 800; ++x) img.at(x, y) = ((x ^ y) & 1) ? 255 : 0;
    const aq::Quad full{{{0, 0}, {800, 0}, {800, 800}, {0, 800}}};
    const aq::Image out = aq::warp_perspective(img, full, 200, 200);
    int lo = 255, hi = 0;
    for (uint8_t v : out.data) { lo = std::min<int>(lo, v); hi = std::max<int>(hi, v); }
    CHECK_MSG(lo > 110 && hi < 145, "range %d..%d", lo, hi);
}

TEST(page_keeps_the_proportions_of_the_sheet) {
    const double f = 0.75 * 4000;
    double worst = 0, worst_old = 0;
    for (double pitch : {0.0, 0.3, 0.6, -0.5})
        for (double yaw : {0.0, 0.35, -0.5})
            for (double roll : {0.0, 0.4}) {
                aq::RenderSpec s;
                s.has_quad = true;
                s.quad = shoot(210, 297, pitch, yaw, roll, 420, f, 1500, 2000);
                const aq::PageDims d = aq::render_dims(3000, 4000, 3, s);
                CHECK(d.width > 0);
                worst = std::max(worst, std::fabs(static_cast<double>(d.height) / d.width / (297.0 / 210) - 1));
                int w, h;
                aq::quad_output_size(s.quad, &w, &h);
                worst_old = std::max(worst_old, std::fabs(static_cast<double>(h) / w / (297.0 / 210) - 1));
            }
    std::printf("    A4 proportions off by at most %.2f%% (longest edges alone: %.1f%%)\n", worst * 100, worst_old * 100);
    CHECK(worst < 0.01);
}

TEST(page_never_has_more_pixels_than_the_photo) {
    aq::RenderSpec s;
    s.has_quad = true;
    s.quad = {{{0, 0}, {3000, 900}, {3000, 3100}, {0, 4000}}};
    const aq::PageDims d = aq::render_dims(3000, 4000, 3, s);
    CHECK(d.width > 0 && static_cast<double>(d.width) * d.height <= 12.01e6);
}

TEST(blank_pages_stay_white_in_every_filter) {
    for (int level : {255, 240, 200}) {
        aq::Image img(300, 1200, 3);
        std::fill(img.data.begin(), img.data.end(), static_cast<uint8_t>(level));
        for (int f = 1; f <= 4; ++f) {
            const aq::Image out = aq::apply_filter(img, static_cast<aq::Filter>(f));
            const auto lo = *std::min_element(out.data.begin(), out.data.end());
            CHECK_MSG(lo >= 250, "filter %d turns a blank page (%d) to %d", f, level, lo);
        }
    }
}

TEST(render_api_rejects_bad_input) {
    const aq::Image img = noise(64, 48, 3);
    std::vector<uint8_t> dst(64 * 48 * 3);
    int size[3];
    const float nan = std::numeric_limits<float>::quiet_NaN();
    float good[8] = {4, 4, 60, 4, 60, 44, 4, 44};
    float bad_nan[8] = {4, 4, 60, 4, nan, 44, 4, 44};
    float far[8] = {4, 4, 1e30f, 4, 60, 44, 4, 44};
    aq_page_spec s{good, 0, AQ_FILTER_ORIGINAL, 0, nullptr};
    CHECK(aq_render_size(64, 48, 3, &s, size) == AQ_OK);
    CHECK(aq_render_page(view(img), &s, dst.data(), dst.size()) == AQ_OK);
    CHECK(aq_render_page(view(img), &s, dst.data(), 100) == AQ_ERR_ARG);
    CHECK(aq_render_page(view(img), nullptr, dst.data(), dst.size()) == AQ_ERR_ARG);
    CHECK(aq_render_page({nullptr, 64, 48, 3, 192}, &s, dst.data(), dst.size()) == AQ_ERR_ARG);
    for (float* q : {bad_nan, far}) {
        s.quad = q;
        CHECK(aq_render_size(64, 48, 3, &s, size) == AQ_ERR_ARG);
        CHECK(aq_render_page(view(img), &s, dst.data(), dst.size()) == AQ_ERR_ARG);
    }
    s.quad = nullptr;
    s.filter = 9;
    CHECK(aq_render_page(view(img), &s, dst.data(), dst.size()) == AQ_ERR_ARG);
    CHECK(aq_warp_into(view(img), good, 1 << 20, 1 << 20, dst.data(), dst.size()) == AQ_ERR_ARG);
    CHECK(aq_shrink_into(view(img), 65, 48, 3, dst.data(), dst.size()) == AQ_ERR_ARG);
    CHECK(aq_place_rows(view(img), 1, 48, 0, dst.data(), dst.size()) == AQ_ERR_ARG);
}

TEST(crops_that_are_no_sheet_show_the_box_around_them) {
    // What the crop screen can produce: crossed, dented, and corners on one
    // line or on top of each other.
    const aq::Image img = noise(64, 48, 3);
    const float shapes[5][8] = {{4, 4, 60, 44, 60, 4, 4, 44}, {40, 30, 60, 4, 60, 44, 4, 44}, {4, 4, 30, 24, 56, 44, 17, 14},
                                {60, 44, 60, 4, 60, 44, 4, 44}, {4, 4, 4, 4, 4, 4, 4, 4}};
    const int want[5][2] = {{56, 40}, {56, 40}, {52, 40}, {56, 40}, {2, 2}};
    for (int i = 0; i < 5; ++i) {
        const aq_page_spec s{shapes[i], 0, AQ_FILTER_ORIGINAL, 0, nullptr};
        int size[3];
        CHECK(aq_render_size(64, 48, 3, &s, size) == AQ_OK);
        CHECK(std::abs(size[0] - want[i][0]) <= 2 && std::abs(size[1] - want[i][1]) <= 2);
        std::vector<uint8_t> dst(static_cast<size_t>(size[0]) * size[1] * 3);
        CHECK(aq_render_page(view(img), &s, dst.data(), dst.size()) == AQ_OK);
    }
}

TEST(lack_of_memory_on_any_thread_reaches_the_caller) {
    aq::set_worker_threads(4);
    for (int bad = 0; bad < 640; bad += 64) {
        std::atomic<int> done{0};
        bool caught = false;
        try {
            aq::parallel_blocks(640, 16, [&](int a, int b) {
                if (a <= bad && bad < b) throw std::bad_alloc();
                done += b - a;
            });
        } catch (const std::bad_alloc&) {
            caught = true;
        }
        CHECK(caught && done < 640);
    }
    aq::set_worker_threads(0);
}

TEST(strips_put_together_equal_the_whole_photo) {
    aq::Image rgba = noise(90, 70, 4);
    aq::Image rgb(90, 70, 3);
    for (size_t i = 0; i < 90u * 70u; ++i)
        for (int c = 0; c < 3; ++c) rgb.data[i * 3 + c] = rgba.data[i * 4 + c];
    for (int turns = 0; turns < 4; ++turns) {
        std::vector<uint8_t> dst(90 * 70 * 3);
        for (int y = 0; y < 70; y += 32) {
            const int n = std::min(32, 70 - y);
            CHECK(aq_place_rows({rgba.row(y), 90, n, 4, 360}, y, 70, turns, dst.data(), dst.size()) == AQ_OK);
        }
        CHECK(dst == aq::rotate90(rgb, turns).data);
    }
}
