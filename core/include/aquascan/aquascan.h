/* AquaScan core: stable C interface for Kotlin (JNI), Swift and other hosts.
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Rules:
 *  - Images are 8-bit, interleaved, 1 (gray), 3 (RGB) or 4 (RGBA) channels,
 *    with an explicit row stride in bytes. RGBA input is read as RGB.
 *  - The library never keeps pointers to caller memory after a call returns.
 *  - Functions return AQ_OK (0) or a negative error code. No C++ exception
 *    ever leaves the library: running out of memory is AQ_ERR_BUFFER.
 *  - Images, given or produced, are at most 65535 pixels per side and
 *    2^31 - 1 bytes. Quads must be finite numbers.
 */
#ifndef AQUASCAN_H
#define AQUASCAN_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#if defined(_WIN32)
#define AQ_API __declspec(dllexport)
#else
#define AQ_API __attribute__((visibility("default")))
#endif

enum {
    AQ_OK = 0,
    AQ_ERR_ARG = -1,
    AQ_ERR_NOT_FOUND = -2,
    AQ_ERR_IO = -3,
    AQ_ERR_BUFFER = -4, /* not enough memory */
};

enum {
    AQ_FILTER_ORIGINAL = 0,
    AQ_FILTER_GRAYSCALE = 1,
    AQ_FILTER_BLACK_WHITE = 2,
    AQ_FILTER_ENHANCE = 3,
    AQ_FILTER_LIGHTEN = 4,
};

typedef struct aq_image_view {
    const uint8_t* data;
    int width;
    int height;
    int channels; /* 1, 3 or 4 */
    int stride;   /* bytes per row */
} aq_image_view;

/* Owned output image; free with aq_image_free. */
typedef struct aq_image {
    uint8_t* data;
    int width;
    int height;
    int channels; /* 1 or 3 */
} aq_image;

AQ_API const char* aq_version(void);

/* Finds the document outline. quad receives 8 floats: TL, TR, BR, BL (x, y).
 * Returns AQ_ERR_NOT_FOUND when no page-like outline is visible. */
AQ_API int aq_detect_document(aq_image_view img, float quad[8], float* confidence);

/* Suggested output size for a quad (longest opposite edges). */
AQ_API int aq_quad_output_size(const float quad[8], int* width, int* height);

/* Flattens the quad region into a new image. width/height <= 0 means auto. */
AQ_API int aq_warp(aq_image_view img, const float quad[8], int width, int height, aq_image* out);

AQ_API int aq_filter(aq_image_view img, int filter, aq_image* out);

/* Rotates clockwise by 90 degrees * turns. */
AQ_API int aq_rotate(aq_image_view img, int turns, aq_image* out);

/* Downscales so the longest side is at most max_dim (for previews). */
AQ_API int aq_resize_to_max(aq_image_view img, int max_dim, aq_image* out);

AQ_API void aq_image_free(aq_image* img);

/* Writes a baseline JPEG file (no metadata). quality 1..100. */
AQ_API int aq_write_jpeg(aq_image_view img, int quality, const char* path_utf8);

/* Streaming PDF writer: open, add pages one at a time, close. */
typedef struct aq_pdf aq_pdf;
/* jpeg_quality: 1..100 for gray/color pages, 0 = lossless. Black-and-white
 * pages are always stored losslessly at 1 bit per pixel. */
AQ_API aq_pdf* aq_pdf_open(const char* path_utf8, const char* title_utf8, int jpeg_quality);
/* Same, writing to an open file descriptor from its current position. The
 * descriptor is duplicated; the caller still closes its own. */
AQ_API aq_pdf* aq_pdf_open_fd(int fd, const char* title_utf8, int jpeg_quality);
/* page_w_pt/page_h_pt <= 0 sizes the page from the image at `dpi`. */
AQ_API int aq_pdf_add_page(aq_pdf* pdf, aq_image_view img, float page_w_pt, float page_h_pt, float dpi);
/* One line of recognised text in image pixels (origin top-left). */
typedef struct {
    const char* text_utf8;
    float x0, y0, x1, y1;
} aq_text_item;
/* Like aq_pdf_add_page, plus an invisible text layer that makes the page
 * searchable and its text selectable. items may be NULL when count is 0. */
AQ_API int aq_pdf_add_page_text(aq_pdf* pdf, aq_image_view img, float page_w_pt, float page_h_pt, float dpi,
                                const aq_text_item* items, int count);
/* Finishes the file and frees the handle, also on error. */
AQ_API int aq_pdf_close(aq_pdf* pdf);

#ifdef __cplusplus
}
#endif

#endif /* AQUASCAN_H */
