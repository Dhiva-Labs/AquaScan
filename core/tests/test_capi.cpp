#include <cstdio>
#include <cstring>
#include <limits>
#include <string>
#include <vector>

#include "aquascan/aquascan.h"
#include "check.h"
#include "synth.h"

TEST(capi_scan_to_pdf_from_rgba) {
    aqt::Scene s;
    s.page.p[0] = {380, 120};
    s.page.p[1] = {1290, 200};
    s.page.p[2] = {1200, 1120};
    s.page.p[3] = {300, 1040};
    const aq::Image rgb = aqt::render(s);

    // Camera frames usually arrive as RGBA with padded rows.
    const int stride = rgb.width * 4 + 64;
    std::vector<uint8_t> rgba(static_cast<size_t>(stride) * rgb.height, 0);
    for (int y = 0; y < rgb.height; ++y)
        for (int x = 0; x < rgb.width; ++x) {
            uint8_t* d = &rgba[static_cast<size_t>(y) * stride + x * 4];
            d[0] = rgb.at(x, y, 0);
            d[1] = rgb.at(x, y, 1);
            d[2] = rgb.at(x, y, 2);
            d[3] = 255;
        }
    const aq_image_view view{rgba.data(), rgb.width, rgb.height, 4, stride};

    float q[8];
    float conf = 0;
    CHECK(aq_detect_document(view, q, &conf) == AQ_OK);
    int w = 0, h = 0;
    CHECK(aq_quad_output_size(q, &w, &h) == AQ_OK);
    CHECK(w > 800 && h > 800);

    aq_image flat{};
    CHECK(aq_warp(view, q, 0, 0, &flat) == AQ_OK);
    CHECK(flat.width == w && flat.height == h && flat.channels == 3);

    aq_image bw{};
    const aq_image_view fv{flat.data, flat.width, flat.height, flat.channels, flat.width * flat.channels};
    CHECK(aq_filter(fv, AQ_FILTER_BLACK_WHITE, &bw) == AQ_OK);
    CHECK(bw.channels == 1);

    aq_pdf* pdf = aq_pdf_open("capi.pdf", "C API test", 80);
    CHECK(pdf != nullptr);
    const aq_image_view bv{bw.data, bw.width, bw.height, 1, bw.width};
    CHECK(aq_pdf_add_page(pdf, bv, 595.28f, 841.89f, 0) == AQ_OK);
    CHECK(aq_pdf_add_page(pdf, fv, 0, 0, 200) == AQ_OK);
    CHECK(aq_pdf_close(pdf) == AQ_OK);

    CHECK(aq_write_jpeg(fv, 85, "capi.jpg") == AQ_OK);
    CHECK(aq_write_jpeg(fv, 0, "bad.jpg") == AQ_ERR_ARG);
    aq_image_free(&flat);
    aq_image_free(&bw);
    CHECK(flat.data == nullptr);
}

TEST(capi_rejects_bad_input) {
    float q[8];
    const aq_image_view bad{nullptr, 10, 10, 3, 30};
    CHECK(aq_detect_document(bad, q, nullptr) == AQ_ERR_ARG);
    uint8_t px[12] = {0};
    const aq_image_view tiny{px, 2, 2, 3, 5};  // stride too small
    CHECK(aq_detect_document(tiny, q, nullptr) == AQ_ERR_ARG);
    aq_image out{};
    const aq_image_view ok{px, 2, 2, 3, 6};
    CHECK(aq_filter(ok, 99, &out) == AQ_ERR_ARG);
    CHECK(aq_pdf_close(nullptr) == AQ_ERR_ARG);
    CHECK(std::strlen(aq_version()) > 0);
}

TEST(capi_survives_hostile_geometry) {
    std::vector<uint8_t> px(64 * 48 * 3, 200);
    const aq_image_view v{px.data(), 64, 48, 3, 64 * 3};
    aq_image out{};
    const float nan = std::numeric_limits<float>::quiet_NaN(), inf = std::numeric_limits<float>::infinity();
    const float with_nan[8] = {0, 0, nan, 0, 60, 40, 0, 40};
    const float with_inf[8] = {0, 0, inf, 0, 60, 40, 0, 40};
    CHECK(aq_warp(v, with_nan, 0, 0, &out) == AQ_ERR_ARG);
    CHECK(aq_warp(v, with_inf, 10, 10, &out) == AQ_ERR_ARG);
    CHECK(aq_warp(v, nullptr, 10, 10, &out) == AQ_ERR_ARG);
    // Would need a terabyte: an automatic size stays near the photo's own, a given one is refused.
    const float huge[8] = {-9e5f, -9e5f, 9e5f, -9e5f, 9e5f, 9e5f, -9e5f, 9e5f};
    CHECK(aq_warp(v, huge, 0, 0, &out) == AQ_OK);
    CHECK(out.width * out.height <= 2 * 64 * 48 && out.width == out.height);
    aq_image_free(&out);
    CHECK(aq_warp(v, huge, 60000, 60000, &out) == AQ_ERR_ARG);
    // All corners on one point or one line: an error or a picture, never a crash.
    const float point[8] = {5, 5, 5, 5, 5, 5, 5, 5};
    const float line[8] = {0, 0, 10, 10, 20, 20, 30, 30};
    const float bow[8] = {0, 0, 60, 40, 60, 0, 0, 40};
    const float dart[8] = {0, 0, 60, 0, 20, 10, 0, 40};
    for (const float* q : {point, line, bow, dart}) {
        out = {};
        const int rc = aq_warp(v, q, 32, 32, &out);
        CHECK(rc == AQ_OK || rc == AQ_ERR_ARG);
        if (rc == AQ_OK) aq_image_free(&out);
    }
    int w = 0, h = 0;
    CHECK(aq_quad_output_size(with_nan, &w, &h) == AQ_ERR_ARG);
    // Sizes whose byte count overflows an int are refused up front.
    const aq_image_view wide{px.data(), 0x20000001, 1, 4, 4};
    CHECK(aq_filter(wide, AQ_FILTER_ENHANCE, &out) == AQ_ERR_ARG);
}

// One corner of a long receipt dragged to its far end: both sides are long, the page is a sliver.
TEST(capi_warp_of_a_sliver_stays_small) {
    std::vector<uint8_t> px(30 * 6000, 128);
    const aq_image_view v{px.data(), 30, 6000, 1, 30};
    const float q[8] = {0, 0, 30, 5990, 30, 6000, 0, 6000};
    aq_image out{};
    CHECK(aq_warp(v, q, 0, 0, &out) == AQ_OK);
    CHECK(static_cast<long long>(out.width) * out.height <= 2LL * 30 * 6000);
    CHECK(out.height > out.width);
    aq_image_free(&out);
}

TEST(capi_pdf_rejects_non_numbers) {
    std::vector<uint8_t> px(20 * 20, 255);
    const aq_image_view v{px.data(), 20, 20, 1, 20};
    const float nan = std::numeric_limits<float>::quiet_NaN(), inf = std::numeric_limits<float>::infinity();
    const aq_text_item items[] = {{"a", nan, 0, 10, 10}, {"b", 0, 0, inf, 10}, {"c", 0, nan, 10, 10}, {"ok", 0, 0, 10, 10}};
    aq_pdf* pdf = aq_pdf_open("nan.pdf", "t", 80);
    CHECK(aq_pdf_add_page_text(pdf, v, nan, inf, nan, items, 4) == AQ_OK);
    CHECK(aq_pdf_close(pdf) == AQ_OK);
    std::FILE* f = std::fopen("nan.pdf", "rb");
    std::string s(100000, '\0');
    s.resize(std::fread(&s[0], 1, s.size(), f));
    std::fclose(f);
    CHECK(s.find("nan") == std::string::npos && s.find("inf") == std::string::npos);
    CHECK(s.find("<006F006B> Tj") != std::string::npos);
    CHECK(s.find("<0061> Tj") == std::string::npos);
    std::remove("nan.pdf");
}
