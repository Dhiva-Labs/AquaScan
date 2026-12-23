#include <cmath>

#include "aquascan/geometry.h"
#include "aquascan/imgproc.h"
#include "check.h"
#include "synth.h"

namespace {

// Flat page photo with a strong shadow, already "cropped" (page fills frame).
aq::Image shadowed_page(bool color) {
    aqt::Scene s;
    s.width = 800;
    s.height = 1000;
    s.color = color;
    s.shadow = 0.7f;
    s.page.p[0] = {-1, -1};
    s.page.p[1] = {801, -1};
    s.page.p[2] = {801, 1001};
    s.page.p[3] = {-1, 1001};
    return aqt::render(s);
}

// Mean and spread of paper brightness, sampled in the left and right margins
// (no text there), which the synthetic shadow darkens differently.
void paper_stats(const aq::Image& img, float* left, float* right) {
    const aq::Image g = aq::to_gray(img);
    double l = 0, r = 0;
    int n = 0;
    for (int y = 50; y < g.height - 50; y += 7) {
        l += g.at(30, y);
        r += g.at(g.width - 30, y);
        ++n;
    }
    *left = static_cast<float>(l / n);
    *right = static_cast<float>(r / n);
}

}  // namespace

TEST(lighten_removes_shadow) {
    const aq::Image src = shadowed_page(true);
    float l0, r0, l1, r1;
    paper_stats(src, &l0, &r0);
    const aq::Image out = aq::apply_filter(src, aq::Filter::Lighten);
    paper_stats(out, &l1, &r1);
    CHECK_MSG(std::fabs(l0 - r0) > 60, "test scene should be shadowed: %.1f vs %.1f", l0, r0);
    CHECK_MSG(std::fabs(l1 - r1) < 15, "shadow left after filter: %.1f vs %.1f", l1, r1);
    CHECK(out.channels == 3);
}

TEST(lighting_correction_leaves_no_seam) {
    // Paper in a shadow that gets darker towards the left.
    aq::Image img(2000, 1400, 1);
    for (int y = 0; y < img.height; ++y)
        for (int x = 0; x < img.width; ++x) img.at(x, y) = static_cast<uint8_t>(std::min(230, 50 + x * 2 / 3));
    aq::filter_in_place(img, aq::Filter::Grayscale);
    int step = 0;
    for (int x = 1; x < img.width; ++x) step = std::max(step, std::abs(img.at(x, 700) - img.at(x - 1, 700)));
    CHECK(step <= 5);
}

TEST(black_white_is_binary_and_keeps_text) {
    const aq::Image src = shadowed_page(false);
    const aq::Image bw = aq::apply_filter(src, aq::Filter::BlackWhite);
    CHECK(bw.channels == 1);
    int black = 0, other = 0;
    for (uint8_t v : bw.data) {
        if (v == 0) ++black;
        else if (v != 255) ++other;
    }
    CHECK(other == 0);
    const double share = static_cast<double>(black) / bw.data.size();
    // Text covers roughly 10-25% of the synthetic page; shadow must not turn
    // the dark side black.
    CHECK_MSG(share > 0.05 && share < 0.35, "black share %.3f", share);
    float l, r;
    paper_stats(bw, &l, &r);
    CHECK_MSG(l > 240 && r > 240, "margins not white: %.1f %.1f", l, r);
}

TEST(enhance_whitens_paper) {
    const aq::Image src = shadowed_page(true);
    const aq::Image out = aq::apply_filter(src, aq::Filter::Enhance);
    float l, r;
    paper_stats(out, &l, &r);
    CHECK_MSG(l > 235 && r > 235, "paper not white: %.1f %.1f", l, r);
}

TEST(grayscale_has_one_channel) {
    const aq::Image out = aq::apply_filter(shadowed_page(true), aq::Filter::Grayscale);
    CHECK(out.channels == 1);
}

TEST(resize_and_rotate) {
    aq::Image img(400, 300, 3);
    for (size_t i = 0; i < img.data.size(); ++i) img.data[i] = static_cast<uint8_t>(i * 7);
    float s = 0;
    const aq::Image small = aq::resize_to_max(img, 100, &s);
    CHECK(small.width == 100 && small.height == 75);
    CHECK(std::fabs(s - 0.25f) < 1e-6);
    const aq::Image r = aq::rotate90(img, 1);
    CHECK(r.width == 300 && r.height == 400);
    // Top-left pixel moves to top-right after one clockwise turn.
    CHECK(r.at(299, 0, 0) == img.at(0, 0, 0));
    const aq::Image back = aq::rotate90(r, -1);
    CHECK(back.data == img.data);
}
