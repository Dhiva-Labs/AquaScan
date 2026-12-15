#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#include "aquascan/imgproc.h"
#include "aquascan/pdf.h"
#include "check.h"

namespace {

std::string read_file(const char* path) {
    std::string s;
    std::FILE* f = std::fopen(path, "rb");
    if (!f) return s;
    char buf[4096];
    size_t n;
    while ((n = std::fread(buf, 1, sizeof buf, f)) > 0) s.append(buf, n);
    std::fclose(f);
    return s;
}

aq::Image test_page(int ch) {
    aq::Image img(850, 1100, ch);
    for (int y = 0; y < img.height; ++y)
        for (int x = 0; x < img.width; ++x)
            for (int c = 0; c < ch; ++c)
                img.at(x, y, c) = ((y / 20) % 3 == 0 && x > 80 && x < 770) ? 30 : static_cast<uint8_t>(240 - c * 10);
    return img;
}

}  // namespace

TEST(pdf_three_pages_valid_structure) {
    const char* path = "test_out.pdf";
    aq::PdfWriter w;
    aq::PdfOptions opt;
    opt.title = "Physics notes (week 3)";
    CHECK(w.open(path, opt));
    CHECK(w.add_page(test_page(3), aq::PageSize::A4()));
    CHECK(w.add_page(test_page(1), {}));
    CHECK(w.add_page(aq::apply_filter(test_page(1), aq::Filter::BlackWhite), aq::PageSize::Letter()));
    CHECK(w.page_count() == 3);
    CHECK(w.close());

    const std::string pdf = read_file(path);
    CHECK(pdf.rfind("%PDF-1.7", 0) == 0);
    CHECK(pdf.find("/Count 3") != std::string::npos);
    CHECK(pdf.find("/BitsPerComponent 1") != std::string::npos);
    CHECK(pdf.find("/DCTDecode") != std::string::npos);  // color/gray pages are JPEG
    CHECK(pdf.find("/Title (Physics notes \\(week 3\\))") != std::string::npos);
    CHECK(pdf.find("/Producer") == std::string::npos);  // minimal metadata by default
    CHECK(pdf.size() > 20 && pdf.compare(pdf.size() - 6, 6, "%%EOF\n") == 0);

    // Every xref offset must point at "N 0 obj".
    const size_t xref = pdf.rfind("\nxref\n");
    CHECK(xref != std::string::npos);
    if (xref != std::string::npos) {
        int first = 0, count = 0;
        std::sscanf(pdf.c_str() + xref + 6, "%d %d", &first, &count);
        const char* entries = std::strchr(pdf.c_str() + xref + 6, '\n') + 1;
        for (int id = 1; id < count; ++id) {
            long long off = 0;
            std::sscanf(entries + 20 * id, "%10lld", &off);
            char want[32];
            std::snprintf(want, sizeof want, "%d 0 obj", id);
            CHECK_MSG(pdf.compare(static_cast<size_t>(off), std::strlen(want), want) == 0, "object %d offset %lld",
                      id, off);
        }
    }
}

TEST(pdf_bilevel_is_much_smaller) {
    const aq::Image gray = test_page(1);
    const aq::Image bw = aq::apply_filter(gray, aq::Filter::BlackWhite);
    aq::PdfWriter a, b;
    aq::PdfOptions lossless;
    lossless.jpeg_quality = 0;
    CHECK(a.open("gray.pdf", lossless) && a.add_page(gray) && a.close());
    CHECK(b.open("bw.pdf") && b.add_page(bw) && b.close());
    const size_t ga = read_file("gray.pdf").size(), bb = read_file("bw.pdf").size();
    std::printf("    gray page %zu bytes, black-and-white page %zu bytes\n", ga, bb);
    CHECK(bb < ga);
}

TEST(pdf_errors) {
    aq::PdfWriter w;
    CHECK(!w.add_page(test_page(1)));  // not open
    CHECK(w.open("empty.pdf"));
    CHECK(!w.close());  // no pages
    CHECK(!w.error().empty());
}
