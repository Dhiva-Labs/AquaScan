#include <cstring>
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
