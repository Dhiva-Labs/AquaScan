// SPDX-License-Identifier: GPL-3.0-or-later
#include "aquascan/scan_api.h"

#include <cmath>
#include <new>

#include "aquascan/pagenet.h"
#include "aquascan/render.h"
#include "aquascan/warp.h"
#include "parallel.h"

namespace {

// Large enough for any phone photo, small enough that sizes fit an int.
constexpr int kMaxSide = 30000;
constexpr long long kMaxPixels = 260000000;

bool valid(const aq_image_view& v) {
    return v.data && v.width > 0 && v.height > 0 && v.width <= kMaxSide && v.height <= kMaxSide &&
           static_cast<long long>(v.width) * v.height <= kMaxPixels && (v.channels == 1 || v.channels == 3 || v.channels == 4) &&
           v.stride >= v.width * v.channels;
}

aq::ImageView view(const aq_image_view& v) { return {v.data, v.width, v.height, v.channels, static_cast<size_t>(v.stride)}; }

bool read_quad(const float* q, aq::Quad* out) {
    for (int i = 0; i < 4; ++i) {
        if (!std::isfinite(q[2 * i]) || !std::isfinite(q[2 * i + 1])) return false;
        out->p[i] = {q[2 * i], q[2 * i + 1]};
    }
    return true;
}

bool read_spec(const aq_page_spec* s, aq::RenderSpec* out) {
    if (!s || s->filter < AQ_FILTER_ORIGINAL || s->filter > AQ_FILTER_LIGHTEN || !std::isfinite(s->focal)) return false;
    out->has_quad = s->quad != nullptr;
    if (s->quad && !read_quad(s->quad, &out->quad)) return false;
    out->has_sides = s->quad && s->sides;
    if (out->has_sides) {
        static_assert(AQ_PAGE_SIDE_POINTS == aq::kCurvePoints, "sizes must match");
        for (int k = 0; k < 4; ++k)
            for (int i = 0; i < aq::kCurvePoints; ++i) {
                const float* p = s->sides + 2 * (k * aq::kCurvePoints + i);
                if (!std::isfinite(p[0]) || !std::isfinite(p[1])) return false;
                out->sides.p[k][i] = {p[0], p[1]};
            }
    }
    out->turns = ((s->turns % 4) + 4) % 4;
    out->filter = static_cast<aq::Filter>(s->filter);
    out->focal = s->focal;
    return true;
}

bool fits(int w, int h, int ch, size_t len) {
    return w > 0 && h > 0 && w <= kMaxSide && h <= kMaxSide && static_cast<unsigned long long>(w) * h * ch <= len;
}

template <typename Fn>
int guarded(const Fn& fn) {
    try {
        return fn();
    } catch (const std::bad_alloc&) {
        return AQ_ERR_BUFFER;
    } catch (...) {
        return AQ_ERR_ARG;
    }
}

}  // namespace

extern "C" {

int aq_render_size(int photo_width, int photo_height, int photo_channels, const aq_page_spec* spec, int out[3]) {
    aq::RenderSpec s;
    if (!out || photo_width <= 0 || photo_height <= 0 || photo_width > kMaxSide || photo_height > kMaxSide || !read_spec(spec, &s))
        return AQ_ERR_ARG;
    return guarded([&] {
        const aq::PageDims d = aq::render_dims(photo_width, photo_height, photo_channels, s);
        if (d.width <= 0) return static_cast<int>(AQ_ERR_ARG);
        out[0] = d.width;
        out[1] = d.height;
        out[2] = d.channels;
        return static_cast<int>(AQ_OK);
    });
}

int aq_render_page(aq_image_view photo, const aq_page_spec* spec, uint8_t* dst, size_t dst_len) {
    aq::RenderSpec s;
    if (!valid(photo) || !dst || !read_spec(spec, &s)) return AQ_ERR_ARG;
    return guarded([&] {
        const aq::PageDims d = aq::render_dims(photo.width, photo.height, photo.channels, s);
        if (!fits(d.width, d.height, d.channels, dst_len)) return static_cast<int>(AQ_ERR_ARG);
        const aq::MutableView out(dst, d.width, d.height, d.channels, static_cast<size_t>(d.width) * d.channels);
        return static_cast<int>(aq::render_page(view(photo), s, out) ? AQ_OK : AQ_ERR_ARG);
    });
}

int aq_warp_into(aq_image_view photo, const float quad[8], int width, int height, uint8_t* dst, size_t dst_len) {
    aq::Quad q;
    const int ch = photo.channels == 1 ? 1 : 3;
    if (!valid(photo) || !quad || !dst || !read_quad(quad, &q) || !fits(width, height, ch, dst_len)) return AQ_ERR_ARG;
    return guarded([&] {
        const aq::MutableView out(dst, width, height, ch, static_cast<size_t>(width) * ch);
        return static_cast<int>(aq::warp_with_mesh(view(photo), aq::perspective_mesh(q, width, height), out) ? AQ_OK : AQ_ERR_ARG);
    });
}

int aq_place_rows(aq_image_view src, int first_row, int photo_height, int turns, uint8_t* dst, size_t dst_len) {
    if (!valid(src) || !dst || src.channels == 1 || first_row < 0 || photo_height > kMaxSide || first_row > photo_height - src.height)
        return AQ_ERR_ARG;
    turns = ((turns % 4) + 4) % 4;
    const int w = src.width, h = photo_height;
    if (!fits(w, h, 3, dst_len)) return AQ_ERR_ARG;
    return guarded([&] {
        // The strip lands as a full-height band, column or mirrored band of
        // the turned photo; give rotate_into just that window.
        const int ow = turns & 1 ? h : w;
        const size_t stride = static_cast<size_t>(ow) * 3;
        const int below = h - first_row - src.height;
        aq::MutableView out;
        if (turns == 0) out = {dst + static_cast<size_t>(first_row) * stride, w, src.height, 3, stride};
        else if (turns == 1) out = {dst + static_cast<size_t>(below) * 3, src.height, w, 3, stride};
        else if (turns == 2) out = {dst + static_cast<size_t>(below) * stride, w, src.height, 3, stride};
        else out = {dst + static_cast<size_t>(first_row) * 3, src.height, w, 3, stride};
        aq::rotate_into(view(src), turns, out);
        return static_cast<int>(AQ_OK);
    });
}

int aq_shrink_into(aq_image_view src, int width, int height, int channels, uint8_t* dst, size_t dst_len) {
    if (!valid(src) || !dst || (channels != 1 && channels != 3) || (channels == 3 && src.channels == 1) || width > src.width ||
        height > src.height || !fits(width, height, channels, dst_len))
        return AQ_ERR_ARG;
    return guarded([&] {
        aq::shrink_into(view(src), aq::MutableView(dst, width, height, channels, static_cast<size_t>(width) * channels));
        return static_cast<int>(AQ_OK);
    });
}

int aq_page_input(aq_image_view photo, float* dst) {
    static_assert(AQ_PAGE_INPUT_FLOATS == 3 * aq::kNetWidth * aq::kNetHeight, "sizes must match");
    static_assert(AQ_PAGE_MAP_FLOATS == 4 * aq::kMapWidth * aq::kMapHeight, "sizes must match");
    static_assert(AQ_PAGE_SIDE_POINTS == aq::kSidePoints, "sizes must match");
    if (!valid(photo) || !dst) return AQ_ERR_ARG;
    return guarded([&] {
        aq::page_input(view(photo), dst);
        return static_cast<int>(AQ_OK);
    });
}

int aq_page_find(aq_image_view photo, const float* maps, float score, int refine, aq_page* out) {
    if (!maps || !out || photo.width <= 0 || photo.height <= 0 || photo.width > kMaxSide || photo.height > kMaxSide || (refine && !valid(photo)))
        return AQ_ERR_ARG;
    return guarded([&] {
        aq::PageOutline p = aq::page_from_maps(maps, score, photo.width, photo.height);
        if (!p.found) return static_cast<int>(AQ_ERR_NOT_FOUND);
        if (refine) aq::refine_outline(view(photo), maps, &p);
        for (int i = 0; i < 4; ++i) {
            out->quad[2 * i] = p.quad.p[i].x;
            out->quad[2 * i + 1] = p.quad.p[i].y;
            for (int k = 0; k < aq::kSidePoints; ++k) {
                out->sides[i][k][0] = p.side[i][k].x;
                out->sides[i][k][1] = p.side[i][k].y;
            }
        }
        out->confidence = p.confidence;
        out->bend = p.bend;
        out->cut = p.cut;
        return static_cast<int>(AQ_OK);
    });
}

void aq_set_threads(int threads) { aq::set_worker_threads(threads); }

}  // extern "C"
