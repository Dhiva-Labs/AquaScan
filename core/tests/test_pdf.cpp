#include <clocale>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#if !defined(_WIN32)
#include <fcntl.h>
#include <unistd.h>
#endif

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

TEST(pdf_text_layer) {
    const char* path = "test_text.pdf";
    aq::PdfWriter w;
    CHECK(w.open(path, {}));
    // English, Tamil and Hindi lines over one page, then a page without text.
    std::vector<aq::TextItem> text = {
        {"Hello (World) 42", 80, 60, 770, 100},
        {"\xE0\xAE\xA4\xE0\xAE\xAE\xE0\xAE\xBF\xE0\xAE\xB4\xE0\xAF\x8D", 80, 120, 400, 160},  // தமிழ்
        {"\xE0\xA4\xB9\xE0\xA4\xBF\xE0\xA4\x82\xE0\xA4\xA6\xE0\xA5\x80", 80, 180, 400, 220},  // हिंदी
        {"", 0, 0, 10, 10},             // skipped: empty
        {"x", 50, 50, 50, 60},          // skipped: zero width
        {"\xF0\x9F\x98\x80 ok", 80, 240, 300, 280},  // emoji outside the BMP becomes U+FFFD
    };
    CHECK(w.add_page(test_page(1), aq::PageSize::A4(), text));
    CHECK(w.add_page(test_page(1), aq::PageSize::A4()));
    CHECK(w.close());

    const std::string pdf = read_file(path);
    CHECK(pdf.find("/Subtype /Type0") != std::string::npos);
    CHECK(pdf.find("/ToUnicode") != std::string::npos);
    CHECK(pdf.find("3 Tr") != std::string::npos);
    CHECK(pdf.find("<00480065006C006C006F002000280057006F0072006C00640029002000340032> Tj") != std::string::npos);
    CHECK(pdf.find("<0BA40BAE0BBF0BB40BCD> Tj") != std::string::npos);
    CHECK(pdf.find("<0939093F0902092609400> Tj") == std::string::npos);
    CHECK(pdf.find("<0939093F090209260940> Tj") != std::string::npos);
    CHECK(pdf.find("<FFFD0020006F006B> Tj") != std::string::npos);
    // One font object for the whole document, used only by the first page.
    size_t fonts = 0;
    for (size_t p = pdf.find("/Subtype /Type0"); p != std::string::npos; p = pdf.find("/Subtype /Type0", p + 1)) ++fonts;
    CHECK(fonts == 1);
    size_t font_refs = 0;
    for (size_t p = pdf.find("/Font << /F0"); p != std::string::npos; p = pdf.find("/Font << /F0", p + 1)) ++font_refs;
    CHECK(font_refs == 1);
    std::remove(path);
}

TEST(pdf_title_in_other_scripts) {
    const char* path = "test_title.pdf";
    aq::PdfWriter w;
    aq::PdfOptions opt;
    opt.title = "\xE0\xAE\xA4 \xF0\x9F\x98\x80";  // த 😀
    CHECK(w.open(path, opt) && w.add_page(test_page(1)) && w.close());
    CHECK(read_file(path).find("/Title <FEFF0BA40020D83DDE00>") != std::string::npos);
    std::remove(path);
}

#if !defined(_WIN32)
// Desktop systems print "595,280" in many languages; a PDF needs "595.280".
TEST(pdf_numbers_ignore_the_locale) {
    const char* set = nullptr;
    for (const char* name : {"de_DE.UTF-8", "de_DE.utf8", "fr_FR.UTF-8", "German_Germany.1252"})
        if ((set = std::setlocale(LC_NUMERIC, name))) break;
    aq::PdfWriter w;
    CHECK(w.open("locale.pdf", {}));
    CHECK(w.add_page(aq::Image(100, 100, 1), aq::PageSize{595.28f, 841.89f, 0}, {{"x", 10, 10, 50.5f, 20.25f}}));
    CHECK(w.close());
    std::setlocale(LC_NUMERIC, "C");
    const std::string s = read_file("locale.pdf");
    CHECK(s.find("/MediaBox [0 0 595.280 841.890]") != std::string::npos);
    CHECK(s.find("q 595.280 0 0 595.280 0.000 123.305 cm") != std::string::npos);
    if (!set) std::printf("  (no comma locale on this system)\n");
    std::remove("locale.pdf");
}

TEST(pdf_to_descriptor) {
    // The way the app writes: a file that has no name any more.
    const int fd = open("test_fd.pdf", O_RDWR | O_CREAT | O_TRUNC, 0600);
    CHECK(fd >= 0);
    CHECK(unlink("test_fd.pdf") == 0);
    aq::PdfWriter w;
    CHECK(w.open_fd(fd) && w.add_page(test_page(3)) && w.close());
    const off_t size = lseek(fd, 0, SEEK_END);  // still open: the writer closed only its copy
    CHECK(size > 1000);
    char tail[6] = {0};
    CHECK(pread(fd, tail, 6, size - 6) == 6 && std::memcmp(tail, "%%EOF\n", 6) == 0);
    close(fd);
    aq::PdfWriter bad;
    CHECK(!bad.open_fd(-1));
}

TEST(pdf_reports_a_full_disk) {
    const int fd = open("/dev/full", O_WRONLY);
    if (fd < 0) return;  // not on this system
    // Small enough to sit in the buffer until close, where the error shows.
    aq::PdfWriter w;
    CHECK(w.open_fd(fd));
    aq::Image dot(8, 8, 1);
    CHECK(w.add_page(dot));
    CHECK(!w.close());
    close(fd);
}
#endif
