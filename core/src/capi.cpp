// SPDX-License-Identifier: GPL-3.0-or-later
#include "aquascan/aquascan.h"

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

bool valid(const aq_image_view& v) {
    return v.data && v.width > 0 && v.height > 0 && (v.channels == 1 || v.channels == 3 || v.channels == 4) &&
           v.stride >= v.width * v.channels;
}

// Copies a caller view into an owned image, dropping alpha.
bool import(const aq_image_view& v, aq::Image* out) {
    if (!valid(v)) return false;
    const int ch = v.channels == 4 ? 3 : v.channels;
    try {
        *out = aq::Image(v.width, v.height, ch);
    } catch (const std::bad_alloc&) {
        return false;
    }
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

aq::Quad to_quad(const float q[8]) {
    aq::Quad r;
    for (int i = 0; i < 4; ++i) r.p[i] = {q[2 * i], q[2 * i + 1]};
    return r;
}

}  // namespace

struct aq_pdf {
    aq::PdfWriter writer;
};

extern "C" {

const char* aq_version(void) { return AQUASCAN_VERSION; }

int aq_detect_document(aq_image_view v, float quad[8], float* confidence) {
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
}

int aq_quad_output_size(const float quad[8], int* width, int* height) {
    if (!quad || !width || !height) return AQ_ERR_ARG;
    aq::quad_output_size(to_quad(quad), width, height);
    return AQ_OK;
}

int aq_warp(aq_image_view v, const float quad[8], int width, int height, aq_image* out) {
    if (!quad) return AQ_ERR_ARG;
    aq::Image img;
    if (!import(v, &img)) return AQ_ERR_ARG;
    const aq::Quad q = to_quad(quad);
    if (width <= 0 || height <= 0) aq::quad_output_size(q, &width, &height);
    return export_image(aq::warp_perspective(img, q, width, height), out);
}

int aq_filter(aq_image_view v, int filter, aq_image* out) {
    if (filter < AQ_FILTER_ORIGINAL || filter > AQ_FILTER_LIGHTEN) return AQ_ERR_ARG;
    aq::Image img;
    if (!import(v, &img)) return AQ_ERR_ARG;
    return export_image(aq::apply_filter(img, static_cast<aq::Filter>(filter)), out);
}

int aq_rotate(aq_image_view v, int turns, aq_image* out) {
    aq::Image img;
    if (!import(v, &img)) return AQ_ERR_ARG;
    return export_image(aq::rotate90(img, turns), out);
}

int aq_resize_to_max(aq_image_view v, int max_dim, aq_image* out) {
    if (max_dim <= 0) return AQ_ERR_ARG;
    aq::Image img;
    if (!import(v, &img)) return AQ_ERR_ARG;
    return export_image(aq::resize_to_max(img, max_dim, nullptr), out);
}

void aq_image_free(aq_image* img) {
    if (!img) return;
    std::free(img->data);
    img->data = nullptr;
}

int aq_write_jpeg(aq_image_view v, int quality, const char* path) {
    if (!path || quality < 1 || quality > 100) return AQ_ERR_ARG;
    aq::Image img;
    if (!import(v, &img)) return AQ_ERR_ARG;
    std::FILE* f = std::fopen(path, "wb");
    if (!f) return AQ_ERR_IO;
    const bool ok = aq::encode_jpeg(img, quality, [f](const uint8_t* d, size_t n) {
        return std::fwrite(d, 1, n, f) == n;
    });
    const bool closed = std::fclose(f) == 0;
    if (!ok || !closed) {
        std::remove(path);
        return AQ_ERR_IO;
    }
    return AQ_OK;
}

aq_pdf* aq_pdf_open(const char* path, const char* title, int jpeg_quality) {
    if (jpeg_quality < 0 || jpeg_quality > 100) return nullptr;
    if (!path) return nullptr;
    aq_pdf* p = new (std::nothrow) aq_pdf;
    if (!p) return nullptr;
    aq::PdfOptions opt;
    if (title) opt.title = title;
    opt.jpeg_quality = jpeg_quality;
    if (!p->writer.open(path, opt)) {
        delete p;
        return nullptr;
    }
    return p;
}

int aq_pdf_add_page(aq_pdf* pdf, aq_image_view v, float page_w_pt, float page_h_pt, float dpi) {
    return aq_pdf_add_page_text(pdf, v, page_w_pt, page_h_pt, dpi, nullptr, 0);
}

int aq_pdf_add_page_text(aq_pdf* pdf, aq_image_view v, float page_w_pt, float page_h_pt, float dpi,
                         const aq_text_item* items, int count) {
    if (!pdf || count < 0 || (count > 0 && !items)) return AQ_ERR_ARG;
    aq::Image img;
    if (!import(v, &img)) return AQ_ERR_ARG;
    std::vector<aq::TextItem> text;
    text.reserve(static_cast<size_t>(count));
    for (int i = 0; i < count; ++i) {
        if (!items[i].text_utf8) continue;
        text.push_back({items[i].text_utf8, items[i].x0, items[i].y0, items[i].x1, items[i].y1});
    }
    aq::PageSize size{page_w_pt, page_h_pt, dpi};
    return pdf->writer.add_page(img, size, text) ? AQ_OK : AQ_ERR_IO;
}

int aq_pdf_close(aq_pdf* pdf) {
    if (!pdf) return AQ_ERR_ARG;
    const bool ok = pdf->writer.close();
    delete pdf;
    return ok ? AQ_OK : AQ_ERR_IO;
}

}  // extern "C"
