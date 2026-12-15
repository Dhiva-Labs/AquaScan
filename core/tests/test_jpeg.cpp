#include <string>
#include <vector>

#include "aquascan/jpeg.h"
#include "check.h"
#include "synth.h"

namespace {

std::vector<uint8_t> encode(const aq::Image& img, int q) {
    std::vector<uint8_t> out;
    const bool ok = aq::encode_jpeg(img, q, [&](const uint8_t* d, size_t n) {
        out.insert(out.end(), d, d + n);
        return true;
    });
    if (!ok) out.clear();
    return out;
}

aq::Image photo(bool color, int w, int h) {
    aqt::Scene s;
    s.width = w;
    s.height = h;
    s.color = color;
    s.page.p[0] = {w * 0.2f, h * 0.1f};
    s.page.p[1] = {w * 0.85f, h * 0.15f};
    s.page.p[2] = {w * 0.8f, h * 0.9f};
    s.page.p[3] = {w * 0.15f, h * 0.85f};
    return aqt::render(s);
}

bool has_marker(const std::vector<uint8_t>& j, uint8_t m) {
    for (size_t i = 0; i + 1 < j.size(); ++i)
        if (j[i] == 0xFF && j[i + 1] == m) return true;
    return false;
}

}  // namespace

TEST(jpeg_structure_color_and_gray) {
    for (bool color : {true, false}) {
        // Odd sizes exercise the partial blocks at the right and bottom edges.
        const aq::Image img = photo(color, 403, 301);
        const std::vector<uint8_t> j = encode(img, 80);
        CHECK(j.size() > 100);
        if (j.size() < 4) continue;
        CHECK(j[0] == 0xFF && j[1] == 0xD8);                              // SOI
        CHECK(j[j.size() - 2] == 0xFF && j[j.size() - 1] == 0xD9);      // EOI
        CHECK(has_marker(j, 0xC0) && has_marker(j, 0xC4) && has_marker(j, 0xDA));
        CHECK(!has_marker(j, 0xE0) && !has_marker(j, 0xE1));            // no JFIF/EXIF
        CHECK(j.size() < img.data.size() / 4);
    }
}

TEST(jpeg_quality_controls_size) {
    const aq::Image img = photo(true, 640, 480);
    const size_t low = encode(img, 30).size(), mid = encode(img, 75).size(), high = encode(img, 95).size();
    std::printf("    640x480 color: q30 %zu, q75 %zu, q95 %zu bytes\n", low, mid, high);
    CHECK(low < mid && mid < high);
    CHECK(!encode(img, 100).empty());  // extreme quality stays valid
    CHECK(!encode(img, 1).empty());
}

TEST(jpeg_rejects_bad_input) {
    aq::Image rgba(4, 4, 4);
    CHECK(encode(rgba, 80).empty());
    CHECK(encode(aq::Image(), 80).empty());
    // A sink that refuses data aborts the encode.
    const bool ok = aq::encode_jpeg(photo(false, 64, 64), 80, [](const uint8_t*, size_t) { return false; });
    CHECK(!ok);
}
