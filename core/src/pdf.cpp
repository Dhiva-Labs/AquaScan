// SPDX-License-Identifier: GPL-3.0-or-later
#include "aquascan/pdf.h"

#include <zlib.h>

#include <algorithm>
#include <cstdarg>
#include <vector>

#include "aquascan/jpeg.h"

namespace aq {

namespace {

bool is_bilevel(const Image& img) {
    if (img.channels != 1) return false;
    for (uint8_t v : img.data)
        if (v != 0 && v != 255) return false;
    return true;
}

// PDF text string: escape the three special characters, keep it ASCII.
std::string pdf_string(const std::string& s) {
    std::string out = "(";
    for (unsigned char ch : s) {
        if (ch == '(' || ch == ')' || ch == '\\') {
            out += '\\';
            out += static_cast<char>(ch);
        } else if (ch < 32 || ch > 126) {
            char buf[8];
            std::snprintf(buf, sizeof buf, "\\%03o", ch);
            out += buf;
        } else {
            out += static_cast<char>(ch);
        }
    }
    out += ")";
    return out;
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

void PdfWriter::printf_out(const char* fmt, ...) {
    char buf[1024];
    va_list ap;
    va_start(ap, fmt);
    const int n = std::vsnprintf(buf, sizeof buf, fmt, ap);
    va_end(ap);
    if (n <= 0) return;
    const size_t len = std::min(static_cast<size_t>(n), sizeof buf - 1);
    std::fwrite(buf, 1, len, f_);
    pos_ += static_cast<long long>(len);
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
    f_ = std::fopen(path.c_str(), "wb");
    if (!f_) return fail("cannot open output file");
    opt_ = opt;
    pos_ = 0;
    next_id_ = 1;
    offsets_.assign(1, 0);  // object 0 is the free-list head
    page_ids_.clear();
    error_.clear();
    catalog_id_ = new_object();
    pages_id_ = new_object();
    // Binary marker line tells tools the file holds binary data.
    printf_out("%%PDF-1.7\n%%\xE2\xE3\xCF\xD3\n");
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

bool PdfWriter::add_page(const Image& img, const PageSize& size) {
    if (!f_) return fail("not open");
    if (img.empty() || (img.channels != 1 && img.channels != 3)) return fail("unsupported image");

    float pw = size.width_pt, ph = size.height_pt;
    float iw, ih;
    if (pw <= 0 || ph <= 0) {
        const float dpi = size.dpi > 0 ? size.dpi : 200;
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

    char content[256];
    const int clen = std::snprintf(content, sizeof content, "q %.3f 0 0 %.3f %.3f %.3f cm /Im0 Do Q", iw, ih, ox, oy);
    const int content_id = new_object();
    begin_object(content_id);
    printf_out("<< /Length %d >>\nstream\n%s\nendstream\nendobj\n", clen, content);

    const int page_id = new_object();
    begin_object(page_id);
    printf_out("<< /Type /Page /Parent %d 0 R /MediaBox [0 0 %.3f %.3f] "
               "/Resources << /XObject << /Im0 %d 0 R >> >> /Contents %d 0 R >>\nendobj\n",
               pages_id_, pw, ph, img_id, content_id);
    page_ids_.push_back(page_id);
    if (std::ferror(f_)) return fail("write error");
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

    const bool err = std::ferror(f_) != 0;
    std::fclose(f_);
    f_ = nullptr;
    if (err) return fail("write error");
    return true;
}

}  // namespace aq
