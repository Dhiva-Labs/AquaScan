// SPDX-License-Identifier: GPL-3.0-or-later
#include "aquascan/imgproc.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <vector>

namespace aq {

namespace {

inline uint8_t clamp_u8(float v) {
    return static_cast<uint8_t>(v < 0 ? 0 : (v > 255 ? 255 : v + 0.5f));
}
inline uint8_t clamp_u8i(int v) { return static_cast<uint8_t>(v < 0 ? 0 : (v > 255 ? 255 : v)); }

// Value at a given fraction (0..1) of the histogram of one channel.
int percentile(const Image& img, int channel, float frac) {
    long long hist[256] = {0};
    const size_t n = static_cast<size_t>(img.width) * img.height;
    const uint8_t* p = img.data.data() + channel;
    for (size_t i = 0; i < n; ++i, p += img.channels) hist[*p]++;
    const long long target = static_cast<long long>(frac * static_cast<double>(n));
    long long acc = 0;
    for (int v = 0; v < 256; ++v) {
        acc += hist[v];
        if (acc > target) return v;
    }
    return 255;
}

// Gray (max-filtered) background estimate at low resolution, per channel.
// Text and lines are dark and thin, so a local max removes them and leaves
// the paper's lighting.
Image background_map(const Image& src, int* cell) {
    const int longest = std::max(src.width, src.height);
    int c = std::max(4, longest / 96);
    *cell = c;
    const int bw = std::max(1, (src.width + c - 1) / c);
    const int bh = std::max(1, (src.height + c - 1) / c);
    // Per cell: a bright percentile approximated by the max of 2x2 sub-means,
    // robust to single hot pixels.
    Image small(bw, bh, src.channels);
    for (int by = 0; by < bh; ++by) {
        for (int bx = 0; bx < bw; ++bx) {
            const int x0 = bx * c, y0 = by * c;
            const int x1 = std::min(src.width, x0 + c), y1 = std::min(src.height, y0 + c);
            const int xm = (x0 + x1) / 2, ym = (y0 + y1) / 2;
            for (int ch = 0; ch < src.channels; ++ch) {
                int best = 0;
                const int qx[3] = {x0, xm, x1};
                const int qy[3] = {y0, ym, y1};
                for (int qyi = 0; qyi < 2; ++qyi) {
                    for (int qxi = 0; qxi < 2; ++qxi) {
                        long long sum = 0;
                        int cnt = 0;
                        for (int y = qy[qyi]; y < qy[qyi + 1]; ++y) {
                            const uint8_t* r = src.row(y);
                            for (int x = qx[qxi]; x < qx[qxi + 1]; ++x) {
                                sum += r[x * src.channels + ch];
                                ++cnt;
                            }
                        }
                        if (cnt) best = std::max(best, static_cast<int>(sum / cnt));
                    }
                }
                small.at(bx, by, ch) = static_cast<uint8_t>(best);
            }
        }
    }
    // Grow bright areas over remaining dark marks, then smooth.
    Image grown(bw, bh, src.channels);
    const int r = 2;
    for (int y = 0; y < bh; ++y) {
        for (int x = 0; x < bw; ++x) {
            for (int ch = 0; ch < src.channels; ++ch) {
                int m = 0;
                for (int dy = -r; dy <= r; ++dy) {
                    const int yy = std::clamp(y + dy, 0, bh - 1);
                    for (int dx = -r; dx <= r; ++dx) {
                        const int xx = std::clamp(x + dx, 0, bw - 1);
                        m = std::max(m, static_cast<int>(small.at(xx, yy, ch)));
                    }
                }
                grown.at(x, y, ch) = static_cast<uint8_t>(m);
            }
        }
    }
    return gaussian_blur(grown, 2.0f);
}

// Divides each pixel by the lighting estimate, which removes shadows and
// uneven light. Works row by row; the only extra memory is the small map.
Image normalize_lighting(const Image& src) {
    int cell = 1;
    const Image bg = background_map(src, &cell);
    Image out(src.width, src.height, src.channels);
    const float inv = 1.0f / static_cast<float>(cell);
    for (int y = 0; y < src.height; ++y) {
        const float fy = std::clamp((y + 0.5f) * inv - 0.5f, 0.0f, static_cast<float>(bg.height - 1));
        const int y0 = static_cast<int>(fy);
        const int y1 = std::min(y0 + 1, bg.height - 1);
        const float wy = fy - y0;
        const uint8_t* s = src.row(y);
        uint8_t* d = out.row(y);
        for (int x = 0; x < src.width; ++x) {
            const float fx = std::clamp((x + 0.5f) * inv - 0.5f, 0.0f, static_cast<float>(bg.width - 1));
            const int x0 = static_cast<int>(fx);
            const int x1 = std::min(x0 + 1, bg.width - 1);
            const float wx = fx - x0;
            for (int ch = 0; ch < src.channels; ++ch) {
                const float b = (bg.at(x0, y0, ch) * (1 - wx) + bg.at(x1, y0, ch) * wx) * (1 - wy) +
                                (bg.at(x0, y1, ch) * (1 - wx) + bg.at(x1, y1, ch) * wx) * wy;
                const float v = s[x * src.channels + ch] * 255.0f / std::max(b, 16.0f);
                d[x * src.channels + ch] = clamp_u8(v);
            }
        }
    }
    return out;
}

}  // namespace

namespace {

// Unsharp mask driven by luminance: crisper strokes without colour fringes.
// The detail is added equally to every channel, and tiny differences (paper
// grain, JPEG noise) are left alone so the background stays clean.
void sharpen_text(Image& img) {
    const Image g = to_gray(img);
    const float sigma = std::max(1.0f, static_cast<float>(std::max(img.width, img.height)) / 2400.0f);
    const Image soft = gaussian_blur(g, sigma);
    const float amount = 0.7f;
    const size_t n = static_cast<size_t>(img.width) * img.height;
    for (size_t i = 0; i < n; ++i) {
        const int d = static_cast<int>(g.data[i]) - static_cast<int>(soft.data[i]);
        if (d > -4 && d < 4) continue;
        const float add = amount * static_cast<float>(d);
        for (int c = 0; c < img.channels; ++c) {
            uint8_t& v = img.data[i * static_cast<size_t>(img.channels) + static_cast<size_t>(c)];
            v = clamp_u8(static_cast<float>(v) + add);
        }
    }
}

// Clears isolated black dots (paper texture, sensor noise) left by
// thresholding: a black pixel with at most one black neighbour turns white.
void despeckle(Image& bw) {
    const int w = bw.width, h = bw.height;
    if (w < 3 || h < 3) return;
    std::vector<uint8_t> prev(bw.row(0), bw.row(0) + w), cur(static_cast<size_t>(w));
    for (int y = 1; y < h - 1; ++y) {
        std::copy(bw.row(y), bw.row(y) + w, cur.begin());
        const uint8_t* next = bw.row(y + 1);
        uint8_t* out = bw.row(y);
        for (int x = 1; x < w - 1; ++x) {
            if (cur[static_cast<size_t>(x)] != 0) continue;
            int black = 0;
            for (int dx = -1; dx <= 1; ++dx) {
                black += prev[static_cast<size_t>(x + dx)] == 0;
                black += next[x + dx] == 0;
            }
            black += cur[static_cast<size_t>(x - 1)] == 0;
            black += cur[static_cast<size_t>(x + 1)] == 0;
            if (black <= 1) out[x] = 255;
        }
        prev.swap(cur);
    }
}

}  // namespace

Image to_gray(const Image& src) {
    if (src.channels == 1) return src;
    Image out(src.width, src.height, 1);
    const size_t n = static_cast<size_t>(src.width) * src.height;
    const uint8_t* s = src.data.data();
    for (size_t i = 0; i < n; ++i, s += src.channels) {
        // ITU-R BT.601 luma in fixed point.
        out.data[i] = static_cast<uint8_t>((s[0] * 77 + s[1] * 150 + s[2] * 29 + 128) >> 8);
    }
    return out;
}

Image resize(const Image& src, int out_w, int out_h) {
    if (out_w <= 0 || out_h <= 0 || src.empty()) return {};
    if (out_w == src.width && out_h == src.height) return src;
    Image out(out_w, out_h, src.channels);
    const int ch = src.channels;
    if (out_w <= src.width && out_h <= src.height) {
        // Area average with fractional coverage would be ideal; integer box
        // bounds are close enough for analysis and previews.
        std::vector<long long> acc(static_cast<size_t>(out_w) * ch);
        std::vector<int> cnt(out_w);
        for (int oy = 0; oy < out_h; ++oy) {
            const int y0 = static_cast<int>(static_cast<long long>(oy) * src.height / out_h);
            const int y1 = std::max(y0 + 1, static_cast<int>(static_cast<long long>(oy + 1) * src.height / out_h));
            std::fill(acc.begin(), acc.end(), 0);
            std::fill(cnt.begin(), cnt.end(), 0);
            for (int y = y0; y < y1; ++y) {
                const uint8_t* r = src.row(y);
                for (int ox = 0; ox < out_w; ++ox) {
                    const int x0 = static_cast<int>(static_cast<long long>(ox) * src.width / out_w);
                    const int x1 = std::max(x0 + 1, static_cast<int>(static_cast<long long>(ox + 1) * src.width / out_w));
                    for (int x = x0; x < x1; ++x)
                        for (int c = 0; c < ch; ++c) acc[static_cast<size_t>(ox) * ch + c] += r[x * ch + c];
                    cnt[ox] += x1 - x0;
                }
            }
            uint8_t* d = out.row(oy);
            for (int ox = 0; ox < out_w; ++ox)
                for (int c = 0; c < ch; ++c) {
                    const long long n = cnt[ox];
                    d[ox * ch + c] = static_cast<uint8_t>((acc[static_cast<size_t>(ox) * ch + c] + n / 2) / n);
                }
        }
        return out;
    }
    // Bilinear.
    const float sx = static_cast<float>(src.width) / out_w;
    const float sy = static_cast<float>(src.height) / out_h;
    for (int oy = 0; oy < out_h; ++oy) {
        const float fy = std::clamp((oy + 0.5f) * sy - 0.5f, 0.0f, static_cast<float>(src.height - 1));
        const int y0 = static_cast<int>(fy), y1 = std::min(y0 + 1, src.height - 1);
        const float wy = fy - y0;
        uint8_t* d = out.row(oy);
        for (int ox = 0; ox < out_w; ++ox) {
            const float fx = std::clamp((ox + 0.5f) * sx - 0.5f, 0.0f, static_cast<float>(src.width - 1));
            const int x0 = static_cast<int>(fx), x1 = std::min(x0 + 1, src.width - 1);
            const float wx = fx - x0;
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
    const int w = gray.width, h = gray.height;
    const int r = std::max(1, block / 2);
    // Integral image with 32-bit rows is enough: 255 * 2^24 fits in 64 bits;
    // use 64-bit for safety on very large pages.
    std::vector<unsigned long long> integral(static_cast<size_t>(w + 1) * (h + 1), 0);
    for (int y = 0; y < h; ++y) {
        unsigned long long rowsum = 0;
        const uint8_t* s = gray.row(y);
        for (int x = 0; x < w; ++x) {
            rowsum += s[x];
            integral[static_cast<size_t>(y + 1) * (w + 1) + x + 1] =
                integral[static_cast<size_t>(y) * (w + 1) + x + 1] + rowsum;
        }
    }
    Image out(w, h, 1);
    for (int y = 0; y < h; ++y) {
        const int y0 = std::max(0, y - r), y1 = std::min(h, y + r + 1);
        const uint8_t* s = gray.row(y);
        uint8_t* d = out.row(y);
        for (int x = 0; x < w; ++x) {
            const int x0 = std::max(0, x - r), x1 = std::min(w, x + r + 1);
            const unsigned long long sum = integral[static_cast<size_t>(y1) * (w + 1) + x1] -
                                           integral[static_cast<size_t>(y0) * (w + 1) + x1] -
                                           integral[static_cast<size_t>(y1) * (w + 1) + x0] +
                                           integral[static_cast<size_t>(y0) * (w + 1) + x0];
            const int area = (x1 - x0) * (y1 - y0);
            const int mean = static_cast<int>(sum / static_cast<unsigned long long>(area));
            d[x] = (s[x] < mean - c) ? 0 : 255;
        }
    }
    return out;
}

Image rotate90(const Image& src, int turns) {
    turns = ((turns % 4) + 4) % 4;
    if (turns == 0) return src;
    const int w = src.width, h = src.height, ch = src.channels;
    Image out = (turns == 2) ? Image(w, h, ch) : Image(h, w, ch);
    for (int y = 0; y < h; ++y) {
        const uint8_t* s = src.row(y);
        for (int x = 0; x < w; ++x) {
            int nx, ny;
            if (turns == 1) { nx = h - 1 - y; ny = x; }
            else if (turns == 2) { nx = w - 1 - x; ny = h - 1 - y; }
            else { nx = y; ny = w - 1 - x; }
            for (int c = 0; c < ch; ++c) out.at(nx, ny, c) = s[x * ch + c];
        }
    }
    return out;
}

Image apply_filter(const Image& src, Filter f) {
    if (src.empty()) return src;
    switch (f) {
        case Filter::Original:
            return src;
        case Filter::Grayscale: {
            Image g = normalize_lighting(to_gray(src));
            return g;
        }
        case Filter::Lighten:
            return normalize_lighting(src);
        case Filter::Enhance: {
            // A second pass removes what is left of steep shadows (the
            // lighting map is coarse, so a fast fall-off leaves a grey band).
            Image img = normalize_lighting(normalize_lighting(src));
            // Stretch so the darkest 1% maps to black and paper to white.
            const Image g = to_gray(img);
            const int lo = percentile(g, 0, 0.01f);
            const int hi = std::max(lo + 32, percentile(g, 0, 0.60f));
            int lut[256];
            for (int v = 0; v < 256; ++v) {
                const float t = std::clamp((v - lo) / static_cast<float>(hi - lo), 0.0f, 1.0f);
                // Slight S-curve for darker text.
                lut[v] = static_cast<int>(255.0f * std::pow(t, 1.25f) + 0.5f);
            }
            for (uint8_t& v : img.data) v = clamp_u8i(lut[v]);
            sharpen_text(img);
            return img;
        }
        case Filter::BlackWhite: {
            const Image g = normalize_lighting(to_gray(src));
            const int block = std::max(15, (std::max(g.width, g.height) / 50) | 1);
            Image bw = adaptive_threshold(g, block, 12);
            despeckle(bw);
            return bw;
        }
    }
    return src;
}

}  // namespace aq
