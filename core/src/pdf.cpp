// SPDX-License-Identifier: GPL-3.0-or-later
#include "aquascan/pdf.h"

#include <zlib.h>

#include <algorithm>
#include <cmath>
#include <cstdarg>
#include <vector>

#if defined(_WIN32)
#include <io.h>
#else
#include <unistd.h>
#endif

#include "aquascan/jpeg.h"

namespace aq {

namespace {

bool is_bilevel(const Image& img) {
    if (img.channels != 1) return false;
    for (uint8_t v : img.data)
        if (v != 0 && v != 255) return false;
    return true;
}

// UTF-8 to UTF-16 code units; malformed bytes become U+FFFD. With [bmp_only],
// so do characters outside the Basic Multilingual Plane (rare in scanned
// text), because the text font maps each 2-byte code to one character.
std::vector<uint16_t> to_utf16(const std::string& s, bool bmp_only) {
    std::vector<uint16_t> out;
    size_t i = 0;
    const size_t n = s.size();
    auto cont = [&](size_t k) { return k < n && (static_cast<unsigned char>(s[k]) & 0xC0) == 0x80; };
    auto low6 = [&](size_t k) { return static_cast<unsigned char>(s[k]) & 0x3Fu; };
    while (i < n) {
        const unsigned char c = static_cast<unsigned char>(s[i]);
        uint32_t cp = 0xFFFD;
        size_t len = 1;
        if (c < 0x80) {
            cp = c;
        } else if ((c & 0xE0) == 0xC0 && cont(i + 1)) {
            cp = ((c & 0x1Fu) << 6) | low6(i + 1);
            len = 2;
            if (cp < 0x80) cp = 0xFFFD;
        } else if ((c & 0xF0) == 0xE0 && cont(i + 1) && cont(i + 2)) {
            cp = ((c & 0x0Fu) << 12) | (low6(i + 1) << 6) | low6(i + 2);
            len = 3;
            if (cp < 0x800 || (cp >= 0xD800 && cp <= 0xDFFF)) cp = 0xFFFD;
        } else if ((c & 0xF8) == 0xF0 && cont(i + 1) && cont(i + 2) && cont(i + 3)) {
            cp = ((c & 0x07u) << 18) | (low6(i + 1) << 12) | (low6(i + 2) << 6) | low6(i + 3);
            len = 4;
            if (cp < 0x10000 || cp > 0x10FFFF || bmp_only) cp = 0xFFFD;
        }
        if (cp >= 0x10000) {
            cp -= 0x10000;
            out.push_back(static_cast<uint16_t>(0xD800 | (cp >> 10)));
            out.push_back(static_cast<uint16_t>(0xDC00 | (cp & 0x3FF)));
        } else {
            out.push_back(static_cast<uint16_t>(cp));
        }
        i += len;
    }
    return out;
}

void append_hex(std::string& out, uint16_t v) {
    static const char* digits = "0123456789ABCDEF";
    for (int shift = 12; shift >= 0; shift -= 4) out += digits[(v >> shift) & 0xF];
}

// PDF text string. Plain ASCII is written as a literal with the special
// characters escaped; anything else as UTF-16BE with a byte order mark, in
// hex, which is how PDF 1.7 holds other scripts.
std::string pdf_string(const std::string& s) {
    const bool ascii = std::all_of(s.begin(), s.end(), [](unsigned char ch) { return ch >= 32 && ch <= 126; });
    if (!ascii) {
        std::string out = "<FEFF";
        for (uint16_t u : to_utf16(s, false)) append_hex(out, u);
        return out + ">";
    }
    std::string out = "(";
    for (char ch : s) {
        if (ch == '(' || ch == ')' || ch == '\\') out += '\\';
        out += ch;
    }
    return out + ")";
}

}  // namespace

PdfWriter::~PdfWriter() {
    if (f_) std::fclose(f_);
}

bool PdfWriter::fail(const std::string& msg) {
    error_ = msg;
    if (f_) {
        std::fclose(f_);
        f_ = nullptr;
    }
    return false;
}

// PDF numbers always use a point, whatever the decimal separator of the
// user's language is ("%.3f" follows it on desktop systems).
static std::string number(double v, int decimals) {
    long long unit = 1;
    for (int i = 0; i < decimals; ++i) unit *= 10;
    const long long n = std::llround(std::fabs(v) * static_cast<double>(unit));
    char buf[48];
    std::snprintf(buf, sizeof buf, "%s%lld.%0*lld", v < 0 && n != 0 ? "-" : "", n / unit, decimals, n % unit);
    return buf;
}

void PdfWriter::printf_out(const char* fmt, ...) {
    char buf[1024];
    va_list ap;
    va_start(ap, fmt);
    const int n = std::vsnprintf(buf, sizeof buf, fmt, ap);
    va_end(ap);
    if (n < 0 || static_cast<size_t>(n) >= sizeof buf) {
        incomplete_ = true;
        return;
    }
    std::fwrite(buf, 1, static_cast<size_t>(n), f_);
    pos_ += n;
}

int PdfWriter::new_object() {
    offsets_.push_back(-1);
    return next_id_++;
}

void PdfWriter::begin_object(int id) {
    offsets_[static_cast<size_t>(id)] = pos_;
    printf_out("%d 0 obj\n", id);
}

bool PdfWriter::open(const std::string& path, const PdfOptions& opt) {
    if (f_) return fail("already open");
    return start(std::fopen(path.c_str(), "wb"), opt);
}

bool PdfWriter::open_fd(int fd, const PdfOptions& opt) {
    if (f_) return fail("already open");
#if defined(_WIN32)
    const int own = fd < 0 ? -1 : _dup(fd);
    std::FILE* f = own < 0 ? nullptr : _fdopen(own, "wb");
    if (!f && own >= 0) _close(own);
#else
    const int own = fd < 0 ? -1 : dup(fd);
    std::FILE* f = own < 0 ? nullptr : fdopen(own, "wb");
    if (!f && own >= 0) ::close(own);
#endif
    return start(f, opt);
}

bool PdfWriter::start(std::FILE* f, const PdfOptions& opt) {
    f_ = f;
    if (!f_) return fail("cannot open output file");
    opt_ = opt;
    font_id_ = 0;
    pos_ = 0;
    next_id_ = 1;
    offsets_.assign(1, 0);  // object 0 is the free-list head
    page_ids_.clear();
    error_.clear();
    incomplete_ = false;
    catalog_id_ = new_object();
    pages_id_ = new_object();
    // Binary marker line tells tools the file holds binary data. Not with
    // printf: that of Android 8 gives up on a format that is not UTF-8.
    write_raw("%PDF-1.7\n%\xE2\xE3\xCF\xD3\n");
    return true;
}

bool PdfWriter::write_image_stream(int id, const Image& img, bool bilevel) {
    const int len_id = new_object();
    begin_object(id);
    const char* cs = img.channels == 3 ? "/DeviceRGB" : "/DeviceGray";
    printf_out("<< /Type /XObject /Subtype /Image /Width %d /Height %d /ColorSpace %s /BitsPerComponent %d "
               "/Filter /FlateDecode /Length %d 0 R >>\nstream\n",
               img.width, img.height, cs, bilevel ? 1 : 8, len_id);

    z_stream zs{};
    if (deflateInit(&zs, 6) != Z_OK) return fail("deflateInit failed");
    std::vector<uint8_t> outbuf(64 * 1024);
    const size_t packed_row = bilevel ? static_cast<size_t>((img.width + 7) / 8) : img.stride();
    std::vector<uint8_t> rowbuf(bilevel ? packed_row : 0);
    size_t total = 0;
    bool ok = true;

    auto pump = [&](const uint8_t* in, size_t n, int flush) {
        zs.next_in = const_cast<Bytef*>(in);
        zs.avail_in = static_cast<uInt>(n);
        do {
            zs.next_out = outbuf.data();
            zs.avail_out = static_cast<uInt>(outbuf.size());
            const int r = deflate(&zs, flush);
            if (r == Z_STREAM_ERROR) { ok = false; return; }
            const size_t have = outbuf.size() - zs.avail_out;
            if (have) {
                std::fwrite(outbuf.data(), 1, have, f_);
                pos_ += static_cast<long long>(have);
                total += have;
            }
        } while (zs.avail_out == 0);
    };

    for (int y = 0; y < img.height && ok; ++y) {
        const uint8_t* r = img.row(y);
        if (bilevel) {
            std::fill(rowbuf.begin(), rowbuf.end(), 0);
            for (int x = 0; x < img.width; ++x)
                if (r[x]) rowbuf[static_cast<size_t>(x) >> 3] |= static_cast<uint8_t>(0x80 >> (x & 7));
            pump(rowbuf.data(), packed_row, Z_NO_FLUSH);
        } else {
            pump(r, packed_row, Z_NO_FLUSH);
        }
    }
    if (ok) pump(nullptr, 0, Z_FINISH);
    deflateEnd(&zs);
    if (!ok) return fail("deflate failed");

    printf_out("\nendstream\nendobj\n");
    begin_object(len_id);
    printf_out("%zu\nendobj\n", total);
    return true;
}

bool PdfWriter::write_jpeg_stream(int id, const Image& img) {
    const int len_id = new_object();
    begin_object(id);
    printf_out("<< /Type /XObject /Subtype /Image /Width %d /Height %d /ColorSpace %s /BitsPerComponent 8 "
               "/Filter /DCTDecode /Length %d 0 R >>\nstream\n",
               img.width, img.height, img.channels == 3 ? "/DeviceRGB" : "/DeviceGray", len_id);
    size_t total = 0;
    const bool ok = encode_jpeg(img, opt_.jpeg_quality, [&](const uint8_t* d, size_t n) {
        if (std::fwrite(d, 1, n, f_) != n) return false;
        pos_ += static_cast<long long>(n);
        total += n;
        return true;
    });
    if (!ok) return fail("JPEG encoding failed");
    printf_out("\nendstream\nendobj\n");
    begin_object(len_id);
    printf_out("%zu\nendobj\n", total);
    return true;
}

void PdfWriter::write_raw(const std::string& s) {
    std::fwrite(s.data(), 1, s.size(), f_);
    pos_ += static_cast<long long>(s.size());
}

// A Type0 font for invisible text: 2-byte codes are Unicode code units
// (Identity-H), every glyph is half an em wide, and ToUnicode maps codes back
// to the same Unicode values so text extraction, search and copy work in any
// script. The font is not embedded and never drawn (render mode 3).
int PdfWriter::text_font() {
    if (font_id_) return font_id_;
    font_id_ = new_object();
    const int cid_id = new_object(), desc_id = new_object(), cmap_id = new_object();
    begin_object(font_id_);
    printf_out("<< /Type /Font /Subtype /Type0 /BaseFont /AquaScanText /Encoding /Identity-H "
               "/DescendantFonts [%d 0 R] /ToUnicode %d 0 R >>\nendobj\n", cid_id, cmap_id);
    begin_object(cid_id);
    printf_out("<< /Type /Font /Subtype /CIDFontType2 /BaseFont /AquaScanText "
               "/CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> "
               "/FontDescriptor %d 0 R /DW 500 /CIDToGIDMap /Identity >>\nendobj\n", desc_id);
    begin_object(desc_id);
    printf_out("<< /Type /FontDescriptor /FontName /AquaScanText /Flags 4 /FontBBox [0 0 500 1000] "
               "/ItalicAngle 0 /Ascent 1000 /Descent 0 /CapHeight 1000 /StemV 80 >>\nendobj\n");
    std::string cmap =
        "/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n"
        "/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n"
        "/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n"
        "1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n";
    // bfrange entries may only differ in the last byte: one per high byte.
    char buf[64];
    for (int block = 0; block < 256; block += 100) {
        const int count = std::min(100, 256 - block);
        std::snprintf(buf, sizeof buf, "%d beginbfrange\n", count);
        cmap += buf;
        for (int hi = block; hi < block + count; ++hi) {
            std::snprintf(buf, sizeof buf, "<%02X00> <%02XFF> <%02X00>\n", hi, hi, hi);
            cmap += buf;
        }
        cmap += "endbfrange\n";
    }
    cmap += "endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n";
    begin_object(cmap_id);
    printf_out("<< /Length %zu >>\nstream\n", cmap.size());
    write_raw(cmap);
    printf_out("\nendstream\nendobj\n");
    return font_id_;
}

bool PdfWriter::add_page(const Image& img, const PageSize& size, const std::vector<TextItem>& text) {
    if (!f_) return fail("not open");
    if (img.empty() || (img.channels != 1 && img.channels != 3)) return fail("unsupported image");

    float pw = size.width_pt, ph = size.height_pt;
    float iw, ih;
    // The comparisons are written so that NaN takes the first branch.
    if (!(pw > 0 && ph > 0 && std::isfinite(pw) && std::isfinite(ph))) {
        const float dpi = size.dpi > 0 && std::isfinite(size.dpi) ? size.dpi : 200;
        pw = iw = img.width * 72.0f / dpi;
        ph = ih = img.height * 72.0f / dpi;
    } else {
        // Fit inside the page, keep aspect ratio, centre it.
        const float s = std::min(pw / img.width, ph / img.height);
        iw = img.width * s;
        ih = img.height * s;
    }
    const float ox = (pw - iw) / 2, oy = (ph - ih) / 2;

    const int img_id = new_object();
    const bool bilevel = is_bilevel(img);
    const bool ok = (bilevel || opt_.jpeg_quality <= 0) ? write_image_stream(img_id, img, bilevel)
                                                        : write_jpeg_stream(img_id, img);
    if (!ok) return false;

    std::string content = "q " + number(iw, 3) + " 0 0 " + number(ih, 3) + " " + number(ox, 3) + " " + number(oy, 3) +
                          " cm /Im0 Do Q\n";

    // Invisible text layer: each line sits on its box's bottom edge, one em
    // tall, stretched with Tz to the box width, so selection matches the scan.
    const float sx = iw / img.width, sy = ih / img.height;
    bool has_text = false;
    for (const TextItem& t : text) {
        const std::vector<uint16_t> codes = to_utf16(t.utf8, true);
        const float w = (t.x1 - t.x0) * sx, h = (t.y1 - t.y0) * sy;
        // Also skips NaN and infinite boxes, which would print as "nan".
        if (codes.empty() || !(w > 0.5f && h > 0.5f && std::isfinite(w) && std::isfinite(h))) continue;
        if (!has_text) {
            content += "BT 3 Tr\n";
            has_text = true;
        }
        const float x = ox + t.x0 * sx;
        const float y = oy + ih - t.y1 * sy;
        const float tz = 100.0f * w / (static_cast<float>(codes.size()) * 0.5f * h);
        content += "/F0 " + number(h, 2) + " Tf " + number(tz, 2) + " Tz 1 0 0 1 " + number(x, 2) + " " + number(y, 2) + " Tm <";
        for (uint16_t c : codes) append_hex(content, c);
        content += "> Tj\n";
    }
    if (has_text) content += "ET\n";
    const int font_id = has_text ? text_font() : 0;

    const int content_id = new_object();
    begin_object(content_id);
    printf_out("<< /Length %zu >>\nstream\n", content.size());
    write_raw(content);
    printf_out("endstream\nendobj\n");

    const int page_id = new_object();
    begin_object(page_id);
    printf_out("<< /Type /Page /Parent %d 0 R /MediaBox [0 0 %s %s] /Resources << /XObject << /Im0 %d 0 R >>",
               pages_id_, number(pw, 3).c_str(), number(ph, 3).c_str(), img_id);
    if (font_id) printf_out(" /Font << /F0 %d 0 R >>", font_id);
    printf_out(" >> /Contents %d 0 R >>\nendobj\n", content_id);
    page_ids_.push_back(page_id);
    if (std::ferror(f_) || incomplete_) return fail("write error");
    return true;
}

bool PdfWriter::close() {
    if (!f_) return fail("not open");
    if (page_ids_.empty()) return fail("no pages");

    begin_object(pages_id_);
    printf_out("<< /Type /Pages /Count %zu /Kids [", page_ids_.size());
    for (int id : page_ids_) printf_out(" %d 0 R", id);
    printf_out(" ] >>\nendobj\n");

    begin_object(catalog_id_);
    printf_out("<< /Type /Catalog /Pages %d 0 R >>\nendobj\n", pages_id_);

    int info_id = 0;
    if (!opt_.title.empty() || opt_.write_producer) {
        info_id = new_object();
        begin_object(info_id);
        printf_out("<<");
        if (!opt_.title.empty()) {
            const std::string t = pdf_string(opt_.title);
            std::fwrite(" /Title ", 1, 8, f_);
            std::fwrite(t.data(), 1, t.size(), f_);
            pos_ += 8 + static_cast<long long>(t.size());
        }
        if (opt_.write_producer) printf_out(" /Producer (AquaScan)");
        printf_out(" >>\nendobj\n");
    }

    const long long xref_pos = pos_;
    const int count = next_id_;
    printf_out("xref\n0 %d\n0000000000 65535 f \n", count);
    for (int id = 1; id < count; ++id) printf_out("%010lld 00000 n \n", offsets_[static_cast<size_t>(id)]);
    printf_out("trailer\n<< /Size %d /Root %d 0 R", count, catalog_id_);
    if (info_id) printf_out(" /Info %d 0 R", info_id);
    printf_out(" >>\nstartxref\n%lld\n%%%%EOF\n", xref_pos);

    // The last bytes reach the disk only in fclose, so a full disk can show up
    // there for the first time. Missing it would leave a cut-off PDF that
    // looks saved.
    bool err = std::ferror(f_) != 0 || incomplete_;
    if (std::fclose(f_) != 0) err = true;
    f_ = nullptr;
    if (err) return fail("write error");
    return true;
}

}  // namespace aq
