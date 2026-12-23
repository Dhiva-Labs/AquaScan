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
    // Gray and color pages: JPEG at this quality (1..100); 0 = lossless Flate.
    // Pure black-and-white pages always use lossless 1-bit Flate.
    int jpeg_quality = 80;
};

// Page size in PDF points (1/72 inch).
struct PageSize {
    float width_pt = 0;   // 0 = size the page from the image and dpi
    float height_pt = 0;
    float dpi = 200;      // used only when width_pt/height_pt are 0

    static PageSize A4() { return {595.28f, 841.89f, 0}; }
    static PageSize Letter() { return {612.f, 792.f, 0}; }
};

// A line of recognised text, placed over the page image as an invisible
// layer so the PDF can be searched and its text selected and copied.
// Coordinates are image pixels, origin top-left.
struct TextItem {
    std::string utf8;
    float x0 = 0, y0 = 0, x1 = 0, y1 = 0;
};

// Writes one page at a time straight to disk, so memory use stays at about
// one page no matter how many pages the document has. Gray and color pages
// are JPEG by default; pure black-and-white pages are packed to 1 bit per
// pixel with Flate, which makes text scans very small.
class PdfWriter {
public:
    PdfWriter() = default;
    ~PdfWriter();
    PdfWriter(const PdfWriter&) = delete;
    PdfWriter& operator=(const PdfWriter&) = delete;

    bool open(const std::string& path, const PdfOptions& opt = {});
    // Writes to an open file descriptor from its current position. The
    // descriptor is duplicated: the caller still owns and closes its own.
    bool open_fd(int fd, const PdfOptions& opt = {});
    bool add_page(const Image& img, const PageSize& size = {}, const std::vector<TextItem>& text = {});
    bool close();
    int page_count() const { return static_cast<int>(page_ids_.size()); }
    const std::string& error() const { return error_; }

private:
    bool start(std::FILE* f, const PdfOptions& opt);
    int new_object();
    void begin_object(int id);
    bool write_image_stream(int id, const Image& img, bool bilevel);
    bool write_jpeg_stream(int id, const Image& img);
    bool fail(const std::string& msg);
    int text_font();
    void write_raw(const std::string& s);
    void printf_out(const char* fmt, ...);

    std::FILE* f_ = nullptr;
    long long pos_ = 0;
    int next_id_ = 1;
    std::vector<long long> offsets_;  // index = object id
    std::vector<int> page_ids_;
    int catalog_id_ = 0;
    int pages_id_ = 0;
    int font_id_ = 0;  // invisible text font, written on first use
    PdfOptions opt_;
    std::string error_;
    bool incomplete_ = false;  // something could not be put into words
};

}  // namespace aq
