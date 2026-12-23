// SPDX-License-Identifier: GPL-3.0-or-later
#include "aquascan/imgproc.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <vector>

#include "parallel.h"

namespace aq {

namespace {

inline uint8_t clamp_u8(float v) {
    return static_cast<uint8_t>(v < 0 ? 0 : (v > 255 ? 255 : v + 0.5f));
}
inline uint8_t clamp_u8i(int v) { return static_cast<uint8_t>(v < 0 ? 0 : (v > 255 ? 255 : v)); }

inline int luma(const uint8_t* p) { return (p[0] * 77 + p[1] * 150 + p[2] * 29 + 128) >> 8; }

// Lighting estimate at low resolution, per channel. Text and lines are dark
// and thin, so a local maximum removes them and leaves the paper's lighting.
// Stored as the gain that brings the paper to white, in 4.12 fixed point.
struct LightMap {
    int cell = 1;
    int cols = 0, rows = 0, channels = 0;
    std::vector<uint16_t> gain;
    const uint16_t* row(int y) const { return &gain[static_cast<size_t>(y) * cols * channels]; }
};

LightMap light_map(const ImageView& src) {
    LightMap m;
    const int ch = src.channels, longest = std::max(src.width, src.height);
    const int c = std::max(4, longest / 96);
    const int bw = std::max(1, (src.width + c - 1) / c), bh = std::max(1, (src.height + c - 1) / c);
    // Per cell: a bright percentile approximated by the max of 2x2 sub-means,
    // robust to single hot pixels.
    Image small(bw, bh, ch);
    parallel_blocks(bh, 4, [&](int b0, int b1) {
        std::vector<uint32_t> sum(static_cast<size_t>(bw) * 2 * ch);
        for (int by = b0; by < b1; ++by) {
            const int y0 = by * c, y1 = std::min(src.height, y0 + c), ym = (y0 + y1) / 2;
            uint8_t* out = small.row(by);
            std::fill(out, out + static_cast<size_t>(bw) * ch, uint8_t{0});
            for (int half = 0; half < 2; ++half) {
                const int ya = half ? ym : y0, yb = half ? y1 : ym;
                if (ya >= yb) continue;
                std::fill(sum.begin(), sum.end(), 0u);
                for (int y = ya; y < yb; ++y) {
                    const uint8_t* r = src.row(y);
                    for (int bx = 0; bx < bw; ++bx) {
                        const int x0 = bx * c, x1 = std::min(src.width, x0 + c), xm = (x0 + x1) / 2;
                        for (int side = 0; side < 2; ++side) {
                            uint32_t* acc = &sum[static_cast<size_t>(bx * 2 + side) * ch];
                            const uint8_t* p = r + static_cast<size_t>(side ? xm : x0) * ch;
                            const int n = side ? x1 - xm : xm - x0;
                            if (ch == 1) {
                                uint32_t t = 0;
                                for (int i = 0; i < n; ++i) t += p[i];
                                acc[0] += t;
                            } else {
                                uint32_t t0 = 0, t1 = 0, t2 = 0;
                                for (int i = 0; i < n; ++i) {
                                    t0 += p[3 * i];
                                    t1 += p[3 * i + 1];
                                    t2 += p[3 * i + 2];
                                }
                                acc[0] += t0;
                                acc[1] += t1;
                                acc[2] += t2;
                            }
                        }
                    }
                }
                for (int bx = 0; bx < bw; ++bx) {
                    const int x0 = bx * c, x1 = std::min(src.width, x0 + c), xm = (x0 + x1) / 2;
                    for (int side = 0; side < 2; ++side) {
                        const uint32_t cnt = static_cast<uint32_t>((side ? x1 - xm : xm - x0) * (yb - ya));
                        if (!cnt) continue;
                        for (int k = 0; k < ch; ++k) {
                            const uint32_t v = sum[static_cast<size_t>(bx * 2 + side) * ch + k] / cnt;
                            out[bx * ch + k] = std::max(out[bx * ch + k], static_cast<uint8_t>(v));
                        }
                    }
                }
            }
        }
    }, 8);
    // Grow bright areas over remaining dark marks, then smooth.
    Image grown(bw, bh, ch);
    const int r = 2;
    for (int y = 0; y < bh; ++y)
        for (int x = 0; x < bw; ++x)
            for (int k = 0; k < ch; ++k) {
                int v = 0;
                for (int dy = -r; dy <= r; ++dy) {
                    const int yy = std::clamp(y + dy, 0, bh - 1);
                    for (int dx = -r; dx <= r; ++dx) v = std::max(v, static_cast<int>(small.at(std::clamp(x + dx, 0, bw - 1), yy, k)));
                }
                grown.at(x, y, k) = static_cast<uint8_t>(v);
            }
    const Image bg = gaussian_blur(grown, 2.0f);
    m.cell = c;
    m.cols = bw;
    m.rows = bh;
    m.channels = ch;
    m.gain.resize(bg.data.size());
    for (size_t i = 0; i < bg.data.size(); ++i) m.gain[i] = static_cast<uint16_t>(255 * 4096 / std::max<int>(bg.data[i], 16));
    return m;
}

// Divides each pixel by the lighting estimate, in place, which removes
// shadows and uneven light. Rows are independent.
void normalize_lighting(const MutableView& img) {
    const LightMap m = light_map(img);
    const int ch = img.channels, w = img.width;
    const size_t n = static_cast<size_t>(w) * ch;
    parallel_blocks(img.height, 32, [&](int y0, int y1) {
        // The gain of a row is interpolated between two map rows that were
        // stretched to full width once, so the pixel loop is one multiply.
        std::vector<uint16_t> wide[2] = {std::vector<uint16_t>(n), std::vector<uint16_t>(n)};
        int have[2] = {-1, -1};
        const auto stretch = [&](int row, std::vector<uint16_t>& out) {
            const uint16_t* g = m.row(row);
            for (int x = 0; x < w;) {
                const float fx = (static_cast<float>(x) + 0.5f) / static_cast<float>(m.cell) - 0.5f;
                const int c0 = std::clamp(static_cast<int>(std::floor(fx)), 0, m.cols - 1), c1 = std::min(c0 + 1, m.cols - 1);
                // End of the span that shares c0: its position reaches c0 + 1. Left
                // of the first cell's centre the gain stays the same.
                const float to = fx < 0 ? 0.5f : static_cast<float>(c0) + 1.5f;
                const int end = std::min(w, std::max(x + 1, static_cast<int>(std::ceil(to * static_cast<float>(m.cell) - 0.5f))));
                const int32_t t0 = static_cast<int32_t>(std::clamp(fx - static_cast<float>(c0), 0.0f, 1.0f) * 65536.0f);
                const int32_t dt = fx < 0 || c1 == c0 ? 0 : 65536 / m.cell;
                for (int k = 0; k < ch; ++k) {
                    const int32_t a = g[c0 * ch + k], d = static_cast<int32_t>(g[c1 * ch + k]) - a;
                    uint16_t* o = &out[static_cast<size_t>(x) * ch + k];
                    int64_t acc = static_cast<int64_t>(d) * t0;
                    const int64_t inc = static_cast<int64_t>(d) * dt;
                    for (int i = x; i < end; ++i, o += ch, acc += inc) *o = static_cast<uint16_t>(a + static_cast<int32_t>(acc >> 16));
                }
                x = end;
            }
        };
        for (int y = y0; y < y1; ++y) {
            const float fy = std::clamp((static_cast<float>(y) + 0.5f) / static_cast<float>(m.cell) - 0.5f, 0.0f, static_cast<float>(m.rows - 1));
            const int r0 = static_cast<int>(fy), r1 = std::min(r0 + 1, m.rows - 1);
            if (have[0] != r0) {
                if (have[1] == r0) {
                    wide[0].swap(wide[1]);
                    std::swap(have[0], have[1]);
                } else {
                    stretch(r0, wide[0]);
                    have[0] = r0;
                }
            }
            if (have[1] != r1) {
                stretch(r1, wide[1]);
                have[1] = r1;
            }
            const uint32_t w1 = static_cast<uint32_t>((fy - static_cast<float>(r0)) * 256.0f), w0 = 256 - w1;
            const uint16_t* a = wide[0].data();
            const uint16_t* b = wide[1].data();
            uint8_t* d = img.row(y);
            for (size_t i = 0; i < n; ++i) {
                const uint32_t g = (a[i] * w0 + b[i] * w1) >> 8;
                const uint32_t v = (d[i] * g + 2048) >> 12;
                d[i] = static_cast<uint8_t>(v > 255 ? 255 : v);
            }
        }
    });
}

// Brightness values below which the given shares of the pixels lie. A sample
// of the rows is plenty for a page.
void gray_percentiles(const ImageView& img, float f0, float f1, int* v0, int* v1) {
    long long hist[256] = {0};
    const int step = std::max(1, img.height / 700);
    long long n = 0;
    for (int y = step / 2; y < img.height; y += step) {
        const uint8_t* p = img.row(y);
        for (int x = 0; x < img.width; ++x, p += img.channels) hist[img.channels >= 3 ? luma(p) : *p]++;
        n += img.width;
    }
    const auto at = [&](float f) {
        const long long target = static_cast<long long>(f * static_cast<double>(n));
        long long acc = 0;
        for (int v = 0; v < 256; ++v) {
            acc += hist[v];
            if (acc > target) return v;
        }
        return 255;
    };
    *v0 = at(f0);
    *v1 = at(f1);
}

std::vector<uint32_t> gaussian_kernel(float sigma, uint32_t total) {
    const int r = std::max(1, static_cast<int>(std::ceil(sigma * 3)));
    std::vector<double> f(static_cast<size_t>(2 * r + 1));
    double sum = 0;
    for (int i = -r; i <= r; ++i) sum += f[static_cast<size_t>(i + r)] = std::exp(-(i * i) / (2.0 * sigma * sigma));
    std::vector<uint32_t> k(f.size());
    uint32_t used = 0;
    for (size_t i = 0; i < f.size(); ++i) used += k[i] = static_cast<uint32_t>(std::lround(f[i] / sum * total));
    k[static_cast<size_t>(r)] += total - used;
    return k;
}

// Tone curve plus unsharp mask driven by luminance: crisper strokes without
// colour fringes. The detail is added equally to every channel, and tiny
// differences (paper grain, JPEG noise) are left alone so the background
// stays clean. Extra memory: one gray copy of the page.
void tone_and_sharpen(const MutableView& img, const uint8_t lut[256]) {
    const int w = img.width, h = img.height, ch = img.channels;
    Image gray(w, h, 1);
    parallel_blocks(h, 32, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            uint8_t* p = img.row(y);
            for (size_t i = 0; i < static_cast<size_t>(w) * ch; ++i) p[i] = lut[p[i]];
            uint8_t* g = gray.row(y);
            if (ch == 1) std::copy(p, p + w, g);
            else
                for (int x = 0; x < w; ++x, p += ch) g[x] = static_cast<uint8_t>(luma(p));
        }
    });
    const float sigma = std::max(1.0f, static_cast<float>(std::max(w, h)) / 2400.0f);
    const std::vector<uint32_t> k = gaussian_kernel(sigma, 256);
    const int r = static_cast<int>(k.size() / 2);
    parallel_blocks(h, 32, [&](int y0, int y1) {
        std::vector<uint16_t> col(static_cast<size_t>(w + 2 * r));
        std::vector<uint32_t> acc(static_cast<size_t>(w));
        for (int y = y0; y < y1; ++y) {
            // Vertical pass into 8.8 fixed point, then horizontal.
            std::fill(col.begin(), col.end(), uint16_t{0});
            uint16_t* c = col.data() + r;
            for (int t = -r; t <= r; ++t) {
                const uint8_t* g = gray.row(std::clamp(y + t, 0, h - 1));
                const uint16_t kv = static_cast<uint16_t>(k[static_cast<size_t>(t + r)]);
                for (int x = 0; x < w; ++x) c[x] = static_cast<uint16_t>(c[x] + g[x] * kv);
            }
            for (int i = 1; i <= r; ++i) {
                c[-i] = c[0];
                c[w - 1 + i] = c[w - 1];
            }
            std::fill(acc.begin(), acc.end(), 0u);
            for (int t = -r; t <= r; ++t) {
                const uint16_t* q = c + t;
                const uint32_t kv = k[static_cast<size_t>(t + r)];
                for (int x = 0; x < w; ++x) acc[static_cast<size_t>(x)] += q[x] * kv;
            }
            const uint8_t* g = gray.row(y);
            uint8_t* p = img.row(y);
            for (int x = 0; x < w; ++x, p += ch) {
                const int d = static_cast<int>(g[x]) - static_cast<int>((acc[static_cast<size_t>(x)] + 32768) >> 16);
                if (d > -4 && d < 4) continue;
                const int add = (d * 179 + 128) >> 8;  // 70 %
                for (int i = 0; i < ch; ++i) p[i] = clamp_u8i(p[i] + add);
            }
        }
    });
}

// Pixels darker than the mean of their neighbourhood minus c become black.
// Keeps one running sum per column, so the extra memory is a few rows.
void threshold_into(const ImageView& g, int block, int c, const MutableView& out) {
    const int w = g.width, h = g.height, r = std::max(1, block / 2);
    parallel_blocks(h, 128, [&](int y0, int y1) {
        std::vector<uint32_t> col(static_cast<size_t>(w), 0);
        std::vector<uint32_t> pre(static_cast<size_t>(w) + 1);
        int top = std::max(0, y0 - r), bottom = top;  // rows [top, bottom) are in col
        for (int y = y0; y < y1; ++y) {
            const int want_top = std::max(0, y - r), want_bottom = std::min(h, y + r + 1);
            for (; bottom < want_bottom; ++bottom) {
                const uint8_t* s = g.row(bottom);
                for (int x = 0; x < w; ++x) col[static_cast<size_t>(x)] += s[x];
            }
            for (; top < want_top; ++top) {
                const uint8_t* s = g.row(top);
                for (int x = 0; x < w; ++x) col[static_cast<size_t>(x)] -= s[x];
            }
            // Wraps around on very wide windows, but differences stay right.
            pre[0] = 0;
            for (int x = 0; x < w; ++x) pre[static_cast<size_t>(x) + 1] = pre[static_cast<size_t>(x)] + col[static_cast<size_t>(x)];
            const uint8_t* s = g.row(y);
            uint8_t* d = out.row(y);
            const int rows = want_bottom - want_top;
            const auto one = [&](int x, int x0, int x1) {
                const uint32_t area = static_cast<uint32_t>((x1 - x0) * rows);
                const uint32_t sum = pre[static_cast<size_t>(x1)] - pre[static_cast<size_t>(x0)];
                // s < sum / area - c, without the division.
                d[x] = (static_cast<uint32_t>(s[x]) + static_cast<uint32_t>(c)) * area < sum ? 0 : 255;
            };
            const int a = std::min(w, r), b = std::max(a, w - r - 1);
            for (int x = 0; x < a; ++x) one(x, 0, std::min(w, x + r + 1));
            const uint32_t area = static_cast<uint32_t>((2 * r + 1) * rows);
            const uint32_t* p0 = pre.data() - r;
            const uint32_t* p1 = pre.data() + r + 1;
            for (int x = a; x < b; ++x) d[x] = (s[x] + static_cast<uint32_t>(c)) * area < p1[x] - p0[x] ? 0 : 255;
            for (int x = b; x < w; ++x) one(x, std::max(0, x - r), std::min(w, x + r + 1));
        }
    });
}

// Clears isolated black dots (paper texture, sensor noise) left by
// thresholding: a black pixel with at most one black neighbour turns white.
void despeckle(const MutableView& bw) {
    const int w = bw.width, h = bw.height;
    if (w < 3 || h < 3) return;
    std::vector<uint8_t> prev(bw.row(0), bw.row(0) + w), cur(static_cast<size_t>(w));
    for (int y = 1; y < h - 1; ++y) {
        uint8_t* out = bw.row(y);
        const uint8_t* next = bw.row(y + 1);
        std::copy(out, out + w, cur.begin());
        const uint8_t* c = cur.data();
        const uint8_t* p = prev.data();
        // 255 = white, so the sum of (v & 1) counts white neighbours.
        for (int x = 1; x < w - 1; ++x) {
            const int white = (p[x - 1] & 1) + (p[x] & 1) + (p[x + 1] & 1) + (c[x - 1] & 1) + (c[x + 1] & 1) + (next[x - 1] & 1) + (next[x] & 1) + (next[x + 1] & 1);
            out[x] = static_cast<uint8_t>(white >= 7 ? 255 : c[x]);
        }
        prev.swap(cur);
    }
}

void gray_into(const ImageView& src, const MutableView& dst) {
    parallel_blocks(src.height, 64, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const uint8_t* s = src.row(y);
            uint8_t* d = dst.row(y);
            if (src.channels == 1) {
                if (s != d) std::copy(s, s + src.width, d);
            } else {
                for (int x = 0; x < src.width; ++x, s += src.channels) d[x] = static_cast<uint8_t>(luma(s));  // ITU-R BT.601
            }
        }
    });
}

}  // namespace

Image to_gray(const Image& src) {
    if (src.channels == 1) return src;
    Image out(src.width, src.height, 1);
    gray_into(src, out);
    return out;
}

void shrink_into(const ImageView& src, const MutableView& out) {
    // Area average with whole-pixel box bounds: close enough to exact
    // coverage for analysis and previews, and free of aliasing.
    const int sc = src.channels, dc = out.channels, ow = out.width, oh = out.height;
    std::vector<int> bound(static_cast<size_t>(ow) + 1);
    for (int i = 0; i <= ow; ++i) bound[static_cast<size_t>(i)] = static_cast<int>(static_cast<int64_t>(i) * src.width / ow);
    parallel_blocks(oh, 16, [&](int r0, int r1) {
        std::vector<uint32_t> acc(static_cast<size_t>(ow) * dc);
        for (int oy = r0; oy < r1; ++oy) {
            const int y0 = static_cast<int>(static_cast<int64_t>(oy) * src.height / oh);
            const int y1 = std::max(y0 + 1, static_cast<int>(static_cast<int64_t>(oy + 1) * src.height / oh));
            std::fill(acc.begin(), acc.end(), 0u);
            for (int y = y0; y < y1; ++y) {
                const uint8_t* r = src.row(y);
                uint32_t* a = acc.data();
                for (int ox = 0; ox < ow; ++ox, a += dc) {
                    const int x0 = bound[static_cast<size_t>(ox)], x1 = std::max(x0 + 1, bound[static_cast<size_t>(ox) + 1]);
                    const uint8_t* p = r + static_cast<size_t>(x0) * sc;
                    if (dc == 1) {
                        uint32_t t = 0;
                        for (int x = x0; x < x1; ++x, p += sc) t += sc == 1 ? p[0] : static_cast<uint32_t>(luma(p));
                        a[0] += t;
                    } else {
                        uint32_t t0 = 0, t1 = 0, t2 = 0;
                        for (int x = x0; x < x1; ++x, p += sc) { t0 += p[0]; t1 += p[1]; t2 += p[2]; }
                        a[0] += t0;
                        a[1] += t1;
                        a[2] += t2;
                    }
                }
            }
            uint8_t* d = out.row(oy);
            const uint32_t* a = acc.data();
            for (int ox = 0; ox < ow; ++ox) {
                const uint32_t n = static_cast<uint32_t>((std::max(bound[static_cast<size_t>(ox)] + 1, bound[static_cast<size_t>(ox) + 1]) - bound[static_cast<size_t>(ox)]) * (y1 - y0));
                for (int c = 0; c < dc; ++c) *d++ = static_cast<uint8_t>((*a++ + n / 2) / n);
            }
        }
    }, 256);
}

Image resize(const Image& src, int out_w, int out_h) {
    if (out_w <= 0 || out_h <= 0 || src.empty()) return {};
    if (out_w == src.width && out_h == src.height) return src;
    Image out(out_w, out_h, src.channels);
    if (out_w <= src.width && out_h <= src.height) {
        shrink_into(src, out);
        return out;
    }
    // Bilinear.
    const int ch = src.channels;
    const float sx = static_cast<float>(src.width) / static_cast<float>(out_w);
    const float sy = static_cast<float>(src.height) / static_cast<float>(out_h);
    for (int oy = 0; oy < out_h; ++oy) {
        const float fy = std::clamp((static_cast<float>(oy) + 0.5f) * sy - 0.5f, 0.0f, static_cast<float>(src.height - 1));
        const int y0 = static_cast<int>(fy), y1 = std::min(y0 + 1, src.height - 1);
        const float wy = fy - static_cast<float>(y0);
        uint8_t* d = out.row(oy);
        for (int ox = 0; ox < out_w; ++ox) {
            const float fx = std::clamp((static_cast<float>(ox) + 0.5f) * sx - 0.5f, 0.0f, static_cast<float>(src.width - 1));
            const int x0 = static_cast<int>(fx), x1 = std::min(x0 + 1, src.width - 1);
            const float wx = fx - static_cast<float>(x0);
            for (int c = 0; c < ch; ++c) {
                const float v = (src.at(x0, y0, c) * (1 - wx) + src.at(x1, y0, c) * wx) * (1 - wy) +
                                (src.at(x0, y1, c) * (1 - wx) + src.at(x1, y1, c) * wx) * wy;
                d[ox * ch + c] = clamp_u8(v);
            }
        }
    }
    return out;
}

Image resize_to_max(const Image& src, int max_dim, float* scale) {
    const int longest = std::max(src.width, src.height);
    if (longest <= max_dim || max_dim <= 0) {
        if (scale) *scale = 1.0f;
        return src;
    }
    const float s = static_cast<float>(max_dim) / longest;
    const int w = std::max(1, static_cast<int>(std::lround(src.width * s)));
    const int h = std::max(1, static_cast<int>(std::lround(src.height * s)));
    if (scale) *scale = static_cast<float>(w) / src.width;
    return resize(src, w, h);
}

Image gaussian_blur(const Image& src, float sigma) {
    if (sigma <= 0 || src.empty()) return src;
    const int r = std::max(1, static_cast<int>(std::ceil(sigma * 3)));
    std::vector<float> k(2 * r + 1);
    float sum = 0;
    for (int i = -r; i <= r; ++i) {
        k[i + r] = std::exp(-(i * i) / (2 * sigma * sigma));
        sum += k[i + r];
    }
    for (float& v : k) v /= sum;
    const int ch = src.channels, w = src.width, h = src.height;
    const size_t stride = static_cast<size_t>(w) * ch;
    // Horizontal pass on an edge-padded copy of each row (no bounds checks in
    // the inner loop); then the vertical pass walks whole rows, which keeps
    // memory access sequential. The intermediate stays 8-bit so a 12 MP page
    // needs no more memory than before.
    std::vector<uint8_t> tmp(stride * h);
    std::vector<float> padded(static_cast<size_t>(w + 2 * r) * ch);
    for (int y = 0; y < h; ++y) {
        const uint8_t* srow = src.row(y);
        for (int x = -r; x < w + r; ++x) {
            const int sx = std::clamp(x, 0, w - 1);
            for (int c = 0; c < ch; ++c) padded[static_cast<size_t>(x + r) * ch + c] = srow[sx * ch + c];
        }
        uint8_t* d = &tmp[static_cast<size_t>(y) * stride];
        for (size_t i = 0; i < stride; ++i) {
            const float* p = &padded[i];
            float a = 0;
            for (int t = 0; t <= 2 * r; ++t) a += k[static_cast<size_t>(t)] * p[static_cast<size_t>(t) * ch];
            d[i] = clamp_u8(a);
        }
    }
    Image out(w, h, ch);
    std::vector<float> acc(stride);
    for (int y = 0; y < h; ++y) {
        std::fill(acc.begin(), acc.end(), 0.0f);
        for (int t = -r; t <= r; ++t) {
            const float kv = k[static_cast<size_t>(t + r)];
            const uint8_t* srow = &tmp[static_cast<size_t>(std::clamp(y + t, 0, h - 1)) * stride];
            for (size_t i = 0; i < stride; ++i) acc[i] += kv * srow[i];
        }
        uint8_t* d = out.row(y);
        for (size_t i = 0; i < stride; ++i) d[i] = clamp_u8(acc[i]);
    }
    return out;
}

namespace {

// Sobel gradients and quantized direction (0: horizontal edge normal along x,
// 1: 45 deg, 2: vertical, 3: 135 deg).
void sobel(const Image& g, std::vector<int>& mag, std::vector<uint8_t>& dir) {
    const int w = g.width, h = g.height;
    mag.assign(static_cast<size_t>(w) * h, 0);
    dir.assign(static_cast<size_t>(w) * h, 0);
    for (int y = 1; y < h - 1; ++y) {
        const uint8_t* a = g.row(y - 1);
        const uint8_t* b = g.row(y);
        const uint8_t* c = g.row(y + 1);
        for (int x = 1; x < w - 1; ++x) {
            const int gx = (a[x + 1] + 2 * b[x + 1] + c[x + 1]) - (a[x - 1] + 2 * b[x - 1] + c[x - 1]);
            const int gy = (c[x - 1] + 2 * c[x] + c[x + 1]) - (a[x - 1] + 2 * a[x] + a[x + 1]);
            const size_t i = static_cast<size_t>(y) * w + x;
            mag[i] = std::abs(gx) + std::abs(gy);
            // tan(22.5) ~ 0.4142, tan(67.5) ~ 2.4142, in fixed point (x1000).
            const int ax = std::abs(gx), ay = std::abs(gy);
            uint8_t d;
            if (ay * 1000 <= ax * 414) d = 0;
            else if (ay * 1000 >= ax * 2414) d = 2;
            else d = ((gx > 0) == (gy > 0)) ? 1 : 3;
            dir[i] = d;
        }
    }
}

}  // namespace

Image canny(const Image& gray_in, float low, float high) {
    const Image gray = to_gray(gray_in);
    const int w = gray.width, h = gray.height;
    std::vector<int> mag;
    std::vector<uint8_t> dir;
    sobel(gray, mag, dir);
    // 0 = none, 1 = weak, 2 = strong
    std::vector<uint8_t> state(static_cast<size_t>(w) * h, 0);
    std::vector<int> stack;
    for (int y = 1; y < h - 1; ++y) {
        for (int x = 1; x < w - 1; ++x) {
            const size_t i = static_cast<size_t>(y) * w + x;
            const int m = mag[i];
            if (m < low) continue;
            int n1, n2;
            switch (dir[i]) {
                case 0: n1 = mag[i - 1]; n2 = mag[i + 1]; break;
                case 2: n1 = mag[i - w]; n2 = mag[i + w]; break;
                case 1: n1 = mag[i - w - 1]; n2 = mag[i + w + 1]; break;
                default: n1 = mag[i - w + 1]; n2 = mag[i + w - 1]; break;
            }
            if (m < n1 || m <= n2) continue;  // non-maximum suppression
            if (m >= high) {
                state[i] = 2;
                stack.push_back(static_cast<int>(i));
            } else {
                state[i] = 1;
            }
        }
    }
    // Hysteresis: weak pixels connected to strong ones survive.
    while (!stack.empty()) {
        const int i = stack.back();
        stack.pop_back();
        const int x = i % w, y = i / w;
        for (int dy = -1; dy <= 1; ++dy)
            for (int dx = -1; dx <= 1; ++dx) {
                const int xx = x + dx, yy = y + dy;
                if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue;
                const size_t j = static_cast<size_t>(yy) * w + xx;
                if (state[j] == 1) {
                    state[j] = 2;
                    stack.push_back(static_cast<int>(j));
                }
            }
    }
    Image out(w, h, 1);
    for (size_t i = 0; i < state.size(); ++i) out.data[i] = state[i] == 2 ? 255 : 0;
    return out;
}

Image canny_auto(const Image& gray_in, float strictness) {
    const Image gray = to_gray(gray_in);
    std::vector<int> mag;
    std::vector<uint8_t> dir;
    sobel(gray, mag, dir);
    // Histogram of gradient magnitudes (max 4 * 255 * 2 = 2040).
    std::vector<long long> hist(2048, 0);
    for (int m : mag) hist[std::min(m, 2047)]++;
    const long long n = static_cast<long long>(mag.size());
    long long acc = 0;
    int p = 0;
    for (; p < 2048; ++p) {
        acc += hist[p];
        if (acc >= n * 0.92) break;
    }
    const float high = std::max(60.0f, static_cast<float>(p)) * std::max(0.25f, strictness);
    return canny(gray, high * 0.4f, high);
}

Image dilate(const Image& bin, int r) {
    if (r <= 0) return bin;
    const int w = bin.width, h = bin.height;
    Image tmp(w, h, 1), out(w, h, 1);
    for (int y = 0; y < h; ++y) {
        const uint8_t* s = bin.row(y);
        uint8_t* d = tmp.row(y);
        for (int x = 0; x < w; ++x) {
            uint8_t m = 0;
            for (int i = std::max(0, x - r); i <= std::min(w - 1, x + r); ++i) m = std::max(m, s[i]);
            d[x] = m;
        }
    }
    for (int y = 0; y < h; ++y) {
        uint8_t* d = out.row(y);
        for (int x = 0; x < w; ++x) {
            uint8_t m = 0;
            for (int i = std::max(0, y - r); i <= std::min(h - 1, y + r); ++i) m = std::max(m, tmp.at(x, i));
            d[x] = m;
        }
    }
    return out;
}

Image adaptive_threshold(const Image& gray_in, int block, int c) {
    const Image gray = to_gray(gray_in);
    Image out(gray.width, gray.height, 1);
    threshold_into(gray, block, std::max(0, c), out);
    return out;
}

Image rotate90(const Image& src, int turns) {
    turns = ((turns % 4) + 4) % 4;
    if (turns == 0) return src;
    Image out = (turns == 2) ? Image(src.width, src.height, src.channels) : Image(src.height, src.width, src.channels);
    rotate_into(src, turns, out);
    return out;
}

void rotate_into(const ImageView& src, int turns, const MutableView& out) {
    turns = ((turns % 4) + 4) % 4;
    const int w = src.width, h = src.height, sc = src.channels, dc = out.channels;
    // Square tiles keep both the reads and the writes in cache.
    const int tile = 32;
    parallel_blocks((h + tile - 1) / tile, 1, [&](int t0, int t1) {
        for (int ty = t0; ty < t1; ++ty)
            for (int tx = 0; tx < w; tx += tile) {
                const int xe = std::min(w, tx + tile);
                for (int y = ty * tile; y < std::min(h, (ty + 1) * tile); ++y) {
                    const uint8_t* s = src.row(y) + static_cast<size_t>(tx) * sc;
                    uint8_t* d;
                    ptrdiff_t step;
                    if (turns == 0) { d = out.row(y) + static_cast<size_t>(tx) * dc; step = dc; }
                    else if (turns == 1) { d = out.row(tx) + static_cast<size_t>(h - 1 - y) * dc; step = static_cast<ptrdiff_t>(out.stride); }
                    else if (turns == 2) { d = out.row(h - 1 - y) + static_cast<size_t>(w - 1 - tx) * dc; step = -static_cast<ptrdiff_t>(dc); }
                    else { d = out.row(w - 1 - tx) + static_cast<size_t>(y) * dc; step = -static_cast<ptrdiff_t>(out.stride); }
                    if (dc == 1)
                        for (int x = tx; x < xe; ++x, s += sc, d += step) d[0] = s[0];
                    else
                        for (int x = tx; x < xe; ++x, s += sc, d += step) { d[0] = s[0]; d[1] = s[1]; d[2] = s[2]; }
                }
            }
    }, 4);
}

bool filter_is_gray(Filter f) { return f == Filter::Grayscale || f == Filter::BlackWhite; }

void filter_in_place(const MutableView& img, Filter f) {
    if (img.empty()) return;
    switch (f) {
        case Filter::Original:
            return;
        case Filter::Grayscale:
        case Filter::Lighten:
            normalize_lighting(img);
            return;
        case Filter::Enhance: {
            // A second pass removes what is left of steep shadows (the
            // lighting map is coarse, so a fast fall-off leaves a grey band).
            normalize_lighting(img);
            normalize_lighting(img);
            // Stretch so the darkest 1% maps to black and paper to white.
            int lo, hi;
            gray_percentiles(img, 0.01f, 0.60f, &lo, &hi);
            // A page with little or no ink has no black in it: its darkest
            // pixels are paper and must stay light.
            hi = std::max(hi, 64);
            lo = std::min(lo, hi * 5 / 8);
            uint8_t lut[256];
            for (int v = 0; v < 256; ++v) {
                const float t = std::clamp(static_cast<float>(v - lo) / static_cast<float>(hi - lo), 0.0f, 1.0f);
                // Slight S-curve for darker text.
                lut[v] = clamp_u8i(static_cast<int>(255.0f * std::pow(t, 1.25f) + 0.5f));
            }
            tone_and_sharpen(img, lut);
            return;
        }
        case Filter::BlackWhite: {
            // Works on a gray copy: the neighbourhood mean needs the pixels
            // that thresholding overwrites.
            normalize_lighting(img);
            Image g(img.width, img.height, 1);
            gray_into(img, g);
            const int block = std::max(15, (std::max(g.width, g.height) / 50) | 1);
            threshold_into(g, block, 12, img);
            despeckle(img);
            return;
        }
    }
}

Image apply_filter(const Image& src, Filter f) {
    if (src.empty()) return src;
    Image out = filter_is_gray(f) ? to_gray(src) : src;
    filter_in_place(out, f);
    return out;
}

}  // namespace aq
