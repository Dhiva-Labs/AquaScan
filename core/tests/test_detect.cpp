#include <cstdio>

#include "aquascan/detect.h"
#include "check.h"
#include "synth.h"

namespace {

aq::Quad quad(float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3) {
    aq::Quad q;
    q.p[0] = {x0, y0};
    q.p[1] = {x1, y1};
    q.p[2] = {x2, y2};
    q.p[3] = {x3, y3};
    return q;
}

void expect_found(const aqt::Scene& s, float tolerance, const char* label) {
    const aq::Image img = aqt::render(s);
    const aq::DetectResult r = aq::detect_document(img);
    CHECK_MSG(r.found, "%s: no document found", label);
    if (!r.found) return;
    const float err = aqt::corner_error(r.quad, s.page, s.width, s.height);
    CHECK_MSG(err < tolerance, "%s: corner error %.4f of diagonal (limit %.4f)", label, err, tolerance);
    if (err >= tolerance)
        for (int i = 0; i < 4; ++i)
            std::printf("    corner %d: got %.0f,%.0f want %.0f,%.0f\n", i, r.quad.p[i].x, r.quad.p[i].y, s.page.p[i].x,
                        s.page.p[i].y);
    std::printf("    %s: corner error %.2f%% of diagonal, confidence %.2f\n", label, err * 100, r.confidence);
}

}  // namespace

TEST(detect_upright_page) {
    aqt::Scene s;
    s.page = quad(300, 150, 1300, 150, 1300, 1080, 300, 1080);
    expect_found(s, 0.01f, "upright");
}

TEST(detect_rotated_page) {
    aqt::Scene s;
    s.page = quad(420, 90, 1350, 260, 1180, 1130, 250, 960);
    expect_found(s, 0.01f, "rotated");
}

TEST(detect_perspective_page) {
    aqt::Scene s;
    s.page = quad(520, 140, 1080, 150, 1420, 1150, 180, 1130);  // phone tilted back
    expect_found(s, 0.01f, "perspective");
}

TEST(detect_low_contrast_with_shadow) {
    aqt::Scene s;
    s.page = quad(260, 120, 1380, 170, 1330, 1100, 300, 1060);
    // Light table, textured, shadow across the page: the shaded edge is about
    // 27 grey levels above the table. Fainter edges (about 12 levels) are a
    // known limit of the classical detector; the learned model will cover them.
    s.background = 160;
    s.background_noise = 12;
    s.paper = 228;
    s.shadow = 0.3f;
    expect_found(s, 0.01f, "low contrast + shadow");
}

TEST(detect_gray_input) {
    aqt::Scene s;
    s.color = false;
    s.page = quad(330, 200, 1250, 170, 1290, 1050, 310, 1090);
    expect_found(s, 0.01f, "gray");
}

TEST(detect_small_page_rejected) {
    aqt::Scene s;
    s.page = quad(700, 500, 820, 500, 820, 640, 700, 640);  // ~1% of frame
    const aq::DetectResult r = aq::detect_document(aqt::render(s));
    CHECK(!r.found);
    if (r.found)
        std::printf("    unexpected quad %.0f,%.0f %.0f,%.0f %.0f,%.0f %.0f,%.0f conf %.2f\n", r.quad.p[0].x, r.quad.p[0].y,
                    r.quad.p[1].x, r.quad.p[1].y, r.quad.p[2].x, r.quad.p[2].y, r.quad.p[3].x, r.quad.p[3].y,
                    r.confidence);
}

TEST(detect_empty_scene) {
    aqt::Scene s;
    s.page = quad(-10, -10, -5, -10, -5, -5, -10, -5);  // off-frame
    const aq::DetectResult r = aq::detect_document(aqt::render(s));
    CHECK(!r.found);
    if (r.found)
        std::printf("    unexpected quad %.0f,%.0f %.0f,%.0f %.0f,%.0f %.0f,%.0f conf %.2f\n", r.quad.p[0].x, r.quad.p[0].y,
                    r.quad.p[1].x, r.quad.p[1].y, r.quad.p[2].x, r.quad.p[2].y, r.quad.p[3].x, r.quad.p[3].y,
                    r.confidence);
}
