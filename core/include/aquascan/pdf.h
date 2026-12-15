// AquaScan core: streaming PDF writer for scanned pages.
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

#include "aquascan/image.h"

namespace aq {

struct PdfOptions {
    std::string title;            // empty = no title written
    bool write_producer = false;  // off by default: minimal metadata
};

// Page size in PDF points (1/72 inch).
struct PageSize {
    float width_pt = 0;   // 0 = size the page from the image and dpi
    float height_pt = 0;
    float dpi = 200;      // used only when width_pt/height_pt are 0

    static PageSize A4() { return {595.28f, 841.89f, 0}; }
    static PageSize Letter() { return {612.f, 792.f, 0}; }
};

// Writes one page at a time straight to disk, so memory use stays at about
// one page no matter how many pages the document has. Images are stored
// losslessly with Flate; pure black-and-white pages are packed to 1 bit per
// pixel, which makes text scans very small.
class PdfWriter {
public:
    PdfWriter() = default;
    ~PdfWriter();
    PdfWriter(const PdfWriter&) = delete;
    PdfWriter& operator=(const PdfWriter&) = delete;

    bool open(const std::string& path, const PdfOptions& opt = {});
    bool add_page(const Image& img, const PageSize& size = {});
    bool close();
    int page_count() const { return static_cast<int>(page_ids_.size()); }
    const std::string& error() const { return error_; }

private:
    int new_object();
    void begin_object(int id);
    bool write_image_stream(int id, const Image& img, bool bilevel);
    bool fail(const std::string& msg);
    void printf_out(const char* fmt, ...);

    std::FILE* f_ = nullptr;
    long long pos_ = 0;
    int next_id_ = 1;
    std::vector<long long> offsets_;  // index = object id
    std::vector<int> page_ids_;
    int catalog_id_ = 0;
    int pages_id_ = 0;
    PdfOptions opt_;
    std::string error_;
};

}  // namespace aq
