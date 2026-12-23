// SPDX-License-Identifier: GPL-3.0-or-later
#include "aquascan/aquascan.h"

#include <algorithm>
#include <climits>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <new>
#include <vector>

#include "aquascan/detect.h"
#include "aquascan/geometry.h"
#include "aquascan/imgproc.h"
#include "aquascan/jpeg.h"
#include "aquascan/pdf.h"

#ifndef AQUASCAN_VERSION
#define AQUASCAN_VERSION "0.1.0"
#endif

namespace {

// Limits for every image that enters or leaves the library. The side limit is
// JPEG's; the byte limit is that of a Java array and also keeps sizes inside
// 32-bit size_t on older phones.
constexpr int kMaxSide = 65535;
constexpr long long kMaxBytes = INT_MAX;

bool size_ok(long long w, long long h, int channels) {
    return w > 0 && h > 0 && w <= kMaxSide && h <= kMaxSide && w * h * channels <= kMaxBytes;
}

bool valid(const aq_image_view& v) {
    return v.data && (v.channels == 1 || v.channels == 3 || v.channels == 4) &&
           size_ok(v.width, v.height, v.channels) && v.stride >= v.width * v.channels;
}

// Runs one library call. Nothing may throw into C, Java or Swift: an
// exception that crosses JNI ends the whole app.
template <typename Fn>
int guarded(Fn fn) noexcept {
    try {
        return fn();
    } catch (const std::bad_alloc&) {
        return AQ_ERR_BUFFER;
    } catch (...) {
        return AQ_ERR_ARG;
    }
}

// Copies a caller view into an owned image, dropping alpha.
bool import(const aq_image_view& v, aq::Image* out) {
    if (!valid(v)) return false;
    const int ch = v.channels == 4 ? 3 : v.channels;
    *out = aq::Image(v.width, v.height, ch);
    for (int y = 0; y < v.height; ++y) {
        const uint8_t* s = v.data + static_cast<size_t>(y) * v.stride;
        uint8_t* d = out->row(y);
        if (v.channels == 4) {
            for (int x = 0; x < v.width; ++x) {
                d[x * 3] = s[x * 4];
                d[x * 3 + 1] = s[x * 4 + 1];
                d[x * 3 + 2] = s[x * 4 + 2];
            }
        } else {
            std::memcpy(d, s, static_cast<size_t>(v.width) * v.channels);
        }
    }
    return true;
}

int export_image(const aq::Image& img, aq_image* out) {
    if (!out) return AQ_ERR_ARG;
    out->data = nullptr;
    if (img.empty()) return AQ_ERR_ARG;
    out->data = static_cast<uint8_t*>(std::malloc(img.data.size()));
    if (!out->data) return AQ_ERR_BUFFER;
    std::memcpy(out->data, img.data.data(), img.data.size());
    out->width = img.width;
    out->height = img.height;
    out->channels = img.channels;
    return AQ_OK;
}

// Reads a quad. Its corners may lie outside the photo, but they must be real
// numbers of a sane size.
bool to_quad(const float q[8], aq::Quad* out) {
    if (!q) return false;
    for (int i = 0; i < 8; ++i)
        if (!std::isfinite(q[i]) || std::fabs(q[i]) > 1e6f) return false;
    for (int i = 0; i < 4; ++i) out->p[i] = {q[2 * i], q[2 * i + 1]};
    return true;
}

}  // namespace

struct aq_pdf {
    aq::PdfWriter writer;
};

namespace {

template <typename Open>
aq_pdf* open_pdf(const char* title, int jpeg_quality, Open open) {
    if (jpeg_quality < 0 || jpeg_quality > 100) return nullptr;
    aq_pdf* p = nullptr;
    const int rc = guarded([&]() -> int {
        p = new aq_pdf;
        aq::PdfOptions opt;
        if (title) opt.title = title;
        opt.jpeg_quality = jpeg_quality;
        return open(p->writer, opt) ? AQ_OK : AQ_ERR_IO;
    });
    if (rc == AQ_OK) return p;
    delete p;
    return nullptr;
}

}  // namespace

extern "C" {

const char* aq_version(void) { return AQUASCAN_VERSION; }

int aq_detect_document(aq_image_view v, float quad[8], float* confidence) {
    return guarded([&]() -> int {
        if (!quad) return AQ_ERR_ARG;
        aq::Image img;
        if (!import(v, &img)) return AQ_ERR_ARG;
        const aq::DetectResult r = aq::detect_document(img);
        if (confidence) *confidence = r.confidence;
        if (!r.found) return AQ_ERR_NOT_FOUND;
        for (int i = 0; i < 4; ++i) {
            quad[2 * i] = r.quad.p[i].x;
            quad[2 * i + 1] = r.quad.p[i].y;
        }
        return AQ_OK;
    });
}

int aq_quad_output_size(const float quad[8], int* width, int* height) {
    aq::Quad q;
    if (!width || !height || !to_quad(quad, &q)) return AQ_ERR_ARG;
    aq::quad_output_size(q, width, height);
    return AQ_OK;
}

int aq_warp(aq_image_view v, const float quad[8], int width, int height, aq_image* out) {
    return guarded([&]() -> int {
        aq::Quad q;
        if (!to_quad(quad, &q) || !valid(v)) return AQ_ERR_ARG;
        if (width <= 0 || height <= 0) {
            aq::quad_output_size(q, &width, &height);
            // A crop of a long, thin photo can have two long sides that meet in
            // a point. There is nothing to gain from many more pixels than the
            // photo has, and such an output may not fit in memory.
            const double limit = 2.0 * v.width * v.height, pixels = static_cast<double>(width) * height;
            if (pixels > limit) {
                const double s = std::sqrt(limit / pixels);
                width = std::max(1, static_cast<int>(width * s));
                height = std::max(1, static_cast<int>(height * s));
            }
        }
        if (!size_ok(width, height, v.channels == 1 ? 1 : 3)) return AQ_ERR_ARG;
        aq::Image img;
        if (!import(v, &img)) return AQ_ERR_ARG;
        return export_image(aq::warp_perspective(img, q, width, height), out);
    });
}

int aq_filter(aq_image_view v, int filter, aq_image* out) {
    return guarded([&]() -> int {
        if (filter < AQ_FILTER_ORIGINAL || filter > AQ_FILTER_LIGHTEN) return AQ_ERR_ARG;
        aq::Image img;
        if (!import(v, &img)) return AQ_ERR_ARG;
        return export_image(aq::apply_filter(img, static_cast<aq::Filter>(filter)), out);
    });
}

int aq_rotate(aq_image_view v, int turns, aq_image* out) {
    return guarded([&]() -> int {
        aq::Image img;
        if (!import(v, &img)) return AQ_ERR_ARG;
        return export_image(aq::rotate90(img, turns), out);
    });
}

int aq_resize_to_max(aq_image_view v, int max_dim, aq_image* out) {
    return guarded([&]() -> int {
        if (max_dim <= 0) return AQ_ERR_ARG;
        aq::Image img;
        if (!import(v, &img)) return AQ_ERR_ARG;
        return export_image(aq::resize_to_max(img, max_dim, nullptr), out);
    });
}

void aq_image_free(aq_image* img) {
    if (!img) return;
    std::free(img->data);
    img->data = nullptr;
}

int aq_write_jpeg(aq_image_view v, int quality, const char* path) {
    if (!path || quality < 1 || quality > 100) return AQ_ERR_ARG;
    std::FILE* f = nullptr;
    int rc = guarded([&]() -> int {
        aq::Image img;
        if (!import(v, &img)) return AQ_ERR_ARG;
        f = std::fopen(path, "wb");
        if (!f) return AQ_ERR_IO;
        const bool ok = aq::encode_jpeg(img, quality, [&](const uint8_t* d, size_t n) {
            return std::fwrite(d, 1, n, f) == n;
        });
        return ok ? AQ_OK : AQ_ERR_IO;
    });
    if (f) {
        if (std::fclose(f) != 0 && rc == AQ_OK) rc = AQ_ERR_IO;
        if (rc != AQ_OK) std::remove(path);
    }
    return rc;
}

aq_pdf* aq_pdf_open(const char* path, const char* title, int jpeg_quality) {
    if (!path) return nullptr;
    return open_pdf(title, jpeg_quality,
                    [&](aq::PdfWriter& w, const aq::PdfOptions& opt) { return w.open(path, opt); });
}

aq_pdf* aq_pdf_open_fd(int fd, const char* title, int jpeg_quality) {
    return open_pdf(title, jpeg_quality,
                    [&](aq::PdfWriter& w, const aq::PdfOptions& opt) { return w.open_fd(fd, opt); });
}

int aq_pdf_add_page(aq_pdf* pdf, aq_image_view v, float page_w_pt, float page_h_pt, float dpi) {
    return aq_pdf_add_page_text(pdf, v, page_w_pt, page_h_pt, dpi, nullptr, 0);
}

int aq_pdf_add_page_text(aq_pdf* pdf, aq_image_view v, float page_w_pt, float page_h_pt, float dpi,
                         const aq_text_item* items, int count) {
    if (!pdf || count < 0 || (count > 0 && !items)) return AQ_ERR_ARG;
    return guarded([&]() -> int {
        aq::Image img;
        if (!import(v, &img)) return AQ_ERR_ARG;
        std::vector<aq::TextItem> text;
        text.reserve(static_cast<size_t>(count));
        for (int i = 0; i < count; ++i) {
            if (!items[i].text_utf8) continue;
            text.push_back({items[i].text_utf8, items[i].x0, items[i].y0, items[i].x1, items[i].y1});
        }
        const aq::PageSize size{page_w_pt, page_h_pt, dpi};
        return pdf->writer.add_page(img, size, text) ? AQ_OK : AQ_ERR_IO;
    });
}

int aq_pdf_close(aq_pdf* pdf) {
    if (!pdf) return AQ_ERR_ARG;
    const int rc = guarded([&]() -> int { return pdf->writer.close() ? AQ_OK : AQ_ERR_IO; });
    delete pdf;
    return rc;
}

}  // extern "C"
