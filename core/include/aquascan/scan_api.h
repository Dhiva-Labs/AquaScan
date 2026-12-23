/* AquaScan core: C interface for finishing pages without extra copies.
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Complements aquascan.h with the same rules: no exception leaves these
 * functions, caller memory is only used during the call, and every size and
 * number is checked. Images here are written into caller memory.
 */
#ifndef AQUASCAN_SCAN_API_H
#define AQUASCAN_SCAN_API_H

#include "aquascan/aquascan.h"

#ifdef __cplusplus
extern "C" {
#endif

/* Points that describe one side of a page. */
#define AQ_PAGE_SIDE_POINTS 17

typedef struct aq_page_spec {
    const float* quad; /* 8 floats TL, TR, BR, BL in photo pixels, or NULL for the whole photo */
    int turns;         /* clockwise quarter turns */
    int filter;        /* AQ_FILTER_* */
    float focal;       /* focal length / longer photo side, 0 = unknown */
    const float* sides; /* AQ_PAGE_SIDE_POINTS points for each side, in the order of aq_page.sides, for a
                           bent page; NULL for a flat one. Their ends must be the quad's corners. */
} aq_page_spec;

/* Size of the page aq_render_page writes: width, height, channels (1 or 3). */
AQ_API int aq_render_size(int photo_width, int photo_height, int photo_channels, const aq_page_spec* spec, int out[3]);

/* Crops, flattens, turns and filters photo into dst (tightly packed, of the
 * size given by aq_render_size; dst_len is its length in bytes). */
AQ_API int aq_render_page(aq_image_view photo, const aq_page_spec* spec, uint8_t* dst, size_t dst_len);

/* Flattens the quad region into dst, tightly packed, width x height with
 * 1 or 3 channels as in the photo. Reads only the pixels it needs. */
AQ_API int aq_warp_into(aq_image_view photo, const float quad[8], int width, int height, uint8_t* dst, size_t dst_len);

/* Copies rows of a photo into a larger tightly packed RGB image while turning
 * it: src holds photo rows [first_row, first_row + src.height) of a photo of
 * photo_width x photo_height, dst is the whole turned photo. Lets a big JPEG
 * be decoded in strips. */
AQ_API int aq_place_rows(aq_image_view src, int first_row, int photo_height, int turns, uint8_t* dst, size_t dst_len);

/* Shrinks src into dst (1 or 3 channels, tightly packed). Never enlarges. */
AQ_API int aq_shrink_into(aq_image_view src, int width, int height, int channels, uint8_t* dst, size_t dst_len);

/* --- Page finder ------------------------------------------------------------
 * The network itself runs in ONNX Runtime outside the core:
 *   aq_page_input -> network -> aq_page_find.
 */
#define AQ_PAGE_INPUT_FLOATS (3 * 256 * 192) /* 1 x 3 x 256 x 192 */
#define AQ_PAGE_MAP_FLOATS (4 * 128 * 96)    /* 1 x 4 x 128 x 96 */

typedef struct aq_page {
    float quad[8];                              /* TL, TR, BR, BL in photo pixels; may lie a little outside */
    float sides[4][AQ_PAGE_SIDE_POINTS][2];     /* top TL-TR, right TR-BR, bottom BL-BR, left TL-BL */
    float confidence;                           /* 0..1 */
    float bend;                                 /* how far a side leaves the straight line / photo diagonal;
                                                   0 when flat or when too little is visible to know */
    int cut;                                    /* bits 1 top, 2 right, 4 bottom, 8 left: page runs out of the photo there */
} aq_page;

/* Writes AQ_PAGE_INPUT_FLOATS values made from the photo. */
AQ_API int aq_page_input(aq_image_view photo, float* dst);

/* Reads the page from the network's maps and score. With refine != 0 the
 * outline is moved onto the paper's edge in the photo. AQ_ERR_NOT_FOUND when
 * no page is visible. photo.data may be NULL when refine is 0. */
AQ_API int aq_page_find(aq_image_view photo, const float* maps, float score, int refine, aq_page* out);

/* Threads used for whole-page work; 0 = automatic. */
AQ_API void aq_set_threads(int threads);

#ifdef __cplusplus
}
#endif

#endif /* AQUASCAN_SCAN_API_H */
