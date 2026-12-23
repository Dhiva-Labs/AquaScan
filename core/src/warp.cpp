// SPDX-License-Identifier: GPL-3.0-or-later
#include "aquascan/warp.h"

#include <algorithm>
#include <cmath>
#include <cstring>

#include "parallel.h"

#if defined(__ARM_NEON)
#include <arm_neon.h>
#elif defined(__SSE4_1__)
#include <smmintrin.h>
#elif defined(__SSE2__) || defined(_M_X64)
#include <emmintrin.h>
#endif

namespace aq {

namespace {

constexpr int kPhases = 64;   // sub-pixel positions, 1/64 px
constexpr int kFracBits = 16; // source positions are 16.16 fixed point

// Catmull-Rom weights with 14-bit precision; each row sums to exactly 1 << 14.
struct CubicTable {
    int16_t w[kPhases + 1][4];
    CubicTable() {
        for (int i = 0; i <= kPhases; ++i) {
            const double t = static_cast<double>(i) / kPhases, t2 = t * t, t3 = t2 * t;
            const double f[4] = {-0.5 * t + t2 - 0.5 * t3, 1 - 2.5 * t2 + 1.5 * t3, 0.5 * t + 2 * t2 - 1.5 * t3, -0.5 * t2 + 0.5 * t3};
            int sum = 0;
            for (int k = 0; k < 4; ++k) {
                w[i][k] = static_cast<int16_t>(std::lround(f[k] * 16384));
                sum += w[i][k];
            }
            w[i][t < 0.5 ? 1 : 2] = static_cast<int16_t>(w[i][t < 0.5 ? 1 : 2] + 16384 - sum);
        }
    }
};

const CubicTable& cubic() {
    static const CubicTable t;
    return t;
}

inline uint8_t clamp_u8(int v) { return static_cast<uint8_t>(v < 0 ? 0 : (v > 255 ? 255 : v)); }

// One RGB(A) sample from 4 x 4 source pixels. p points at the top-left of the
// 4 x 4 block; all 16 pixels (and one spare byte) must be readable.
inline void cubic_rgb(const uint8_t* p, size_t stride, int ch, const int16_t* wx, const int16_t* wy, uint8_t* d) {
#if defined(__ARM_NEON)
    int32x4_t acc = vdupq_n_s32(0);
    for (int r = 0; r < 4; ++r, p += stride) {
        const auto px = [&](int k) {
            uint32_t v;
            std::memcpy(&v, p + k * ch, 4);
            return vreinterpret_s16_u16(vget_low_u16(vmovl_u8(vcreate_u8(v))));
        };
        int32x4_t h = vmull_n_s16(px(0), wx[0]);
        h = vmlal_n_s16(h, px(1), wx[1]);
        h = vmlal_n_s16(h, px(2), wx[2]);
        h = vmlal_n_s16(h, px(3), wx[3]);
        acc = vmlal_n_s16(acc, vrshrn_n_s32(h, 8), wy[r]);  // overshoot included, fits 16 bits
    }
    // acc carries 14 + 14 - 8 = 20 fraction bits.
    const int32x4_t v = vrshrq_n_s32(acc, 20);
    const uint8x8_t o = vqmovun_s16(vcombine_s16(vqmovn_s32(v), vdup_n_s16(0)));
    d[0] = vget_lane_u8(o, 0);
    d[1] = vget_lane_u8(o, 1);
    d[2] = vget_lane_u8(o, 2);
#elif defined(__SSE2__) || defined(_M_X64)
    const __m128i zero = _mm_setzero_si128();
    const __m128i w01 = _mm_set1_epi32(static_cast<int>((static_cast<uint32_t>(static_cast<uint16_t>(wx[1])) << 16) | static_cast<uint16_t>(wx[0])));
    const __m128i w23 = _mm_set1_epi32(static_cast<int>((static_cast<uint32_t>(static_cast<uint16_t>(wx[3])) << 16) | static_cast<uint16_t>(wx[2])));
    __m128i rows[4];
    for (int r = 0; r < 4; ++r, p += stride) {
        const auto px = [&](int k) {
            int v;
            std::memcpy(&v, p + k * ch, 4);
            return _mm_unpacklo_epi8(_mm_cvtsi32_si128(v), zero);
        };
        const __m128i a = _mm_unpacklo_epi16(px(0), px(1)), b = _mm_unpacklo_epi16(px(2), px(3));
        const __m128i h = _mm_add_epi32(_mm_madd_epi16(a, w01), _mm_madd_epi16(b, w23));
        rows[r] = _mm_srai_epi32(_mm_add_epi32(h, _mm_set1_epi32(128)), 8);
    }
    const __m128i v01 = _mm_set1_epi32(static_cast<int>((static_cast<uint32_t>(static_cast<uint16_t>(wy[1])) << 16) | static_cast<uint16_t>(wy[0])));
    const __m128i v23 = _mm_set1_epi32(static_cast<int>((static_cast<uint32_t>(static_cast<uint16_t>(wy[3])) << 16) | static_cast<uint16_t>(wy[2])));
    const __m128i r01 = _mm_packs_epi32(rows[0], rows[1]), r23 = _mm_packs_epi32(rows[2], rows[3]);
    const __m128i i01 = _mm_unpacklo_epi16(r01, _mm_srli_si128(r01, 8)), i23 = _mm_unpacklo_epi16(r23, _mm_srli_si128(r23, 8));
    __m128i acc = _mm_add_epi32(_mm_madd_epi16(i01, v01), _mm_madd_epi16(i23, v23));
    acc = _mm_srai_epi32(_mm_add_epi32(acc, _mm_set1_epi32(1 << 19)), 20);
    acc = _mm_packus_epi16(_mm_packs_epi32(acc, zero), zero);
    const int v = _mm_cvtsi128_si32(acc);
    d[0] = static_cast<uint8_t>(v);
    d[1] = static_cast<uint8_t>(v >> 8);
    d[2] = static_cast<uint8_t>(v >> 16);
#else
    for (int c = 0; c < 3; ++c) {
        int acc = 0;
        for (int r = 0; r < 4; ++r) {
            const uint8_t* q = p + static_cast<size_t>(r) * stride + c;
            const int h = q[0] * wx[0] + q[ch] * wx[1] + q[2 * ch] * wx[2] + q[3 * ch] * wx[3];
            acc += ((h + 128) >> 8) * wy[r];
        }
        d[c] = clamp_u8((acc + (1 << 19)) >> 20);
    }
#endif
}

inline uint8_t cubic_gray(const uint8_t* p, size_t stride, const int16_t* wx, const int16_t* wy) {
    int acc = 0;
    for (int r = 0; r < 4; ++r, p += stride) {
        const int h = p[0] * wx[0] + p[1] * wx[1] + p[2] * wx[2] + p[3] * wx[3];
        acc += ((h + 128) >> 8) * wy[r];
    }
    return clamp_u8((acc + (1 << 19)) >> 20);
}

// Samples `n` positions along one output row. x and y are 16.16 source
// positions of the first sample (already shifted to pixel centres), dx and dy
// the step per sample. cubic selects the kernel.
struct Sampler {
    ImageView src;
    int out_ch;
    int src_ch;
    bool use_cubic;

    // Slow path near or past the border: missing neighbours repeat the edge,
    // positions more than a pixel outside are white paper.
    void one(int32_t x, int32_t y, uint8_t* d) const {
        const int ix = x >> kFracBits, iy = y >> kFracBits;
        if (ix < -1 || iy < -1 || ix > src.width - 1 || iy > src.height - 1) {
            for (int c = 0; c < out_ch; ++c) d[c] = 255;
            return;
        }
        uint8_t block[4 * 4 * 4 + 4] = {};
        for (int r = 0; r < 4; ++r) {
            const uint8_t* row = src.row(std::clamp(iy - 1 + r, 0, src.height - 1));
            for (int k = 0; k < 4; ++k) {
                const uint8_t* s = row + static_cast<size_t>(std::clamp(ix - 1 + k, 0, src.width - 1)) * src_ch;
                for (int c = 0; c < src_ch; ++c) block[(r * 4 + k) * src_ch + c] = s[c];
            }
        }
        sample(block, static_cast<size_t>(4 * src_ch), x, y, d);
    }

    // block points one pixel up and left of the base pixel.
    void sample(const uint8_t* block, size_t stride, int32_t x, int32_t y, uint8_t* d) const {
        if (use_cubic) {
            const int px = ((x & 0xffff) * kPhases + 0x8000) >> 16, py = ((y & 0xffff) * kPhases + 0x8000) >> 16;
            const int16_t* wx = cubic().w[px];
            const int16_t* wy = cubic().w[py];
            if (out_ch == 3) cubic_rgb(block, stride, src_ch, wx, wy, d);
            else if (src_ch == 1) d[0] = cubic_gray(block, stride, wx, wy);
            else {
                uint8_t rgb[3];
                cubic_rgb(block, stride, src_ch, wx, wy, rgb);
                d[0] = static_cast<uint8_t>((rgb[0] * 77 + rgb[1] * 150 + rgb[2] * 29 + 128) >> 8);
            }
            return;
        }
        const int fx = (x >> 8) & 0xff, fy = (y >> 8) & 0xff;
        const uint8_t* a = block + stride + src_ch;
        const uint8_t* b = a + stride;
        const int w00 = (256 - fx) * (256 - fy), w10 = fx * (256 - fy), w01 = (256 - fx) * fy, w11 = fx * fy;
        if (out_ch == src_ch || out_ch == 3) {
            for (int c = 0; c < out_ch; ++c)
                d[c] = static_cast<uint8_t>((a[c] * w00 + a[c + src_ch] * w10 + b[c] * w01 + b[c + src_ch] * w11 + 32768) >> 16);
        } else {
            int v[3];
            for (int c = 0; c < 3; ++c) v[c] = (a[c] * w00 + a[c + src_ch] * w10 + b[c] * w01 + b[c + src_ch] * w11 + 32768) >> 16;
            d[0] = static_cast<uint8_t>((v[0] * 77 + v[1] * 150 + v[2] * 29 + 128) >> 8);
        }
    }

    void run(int32_t x, int32_t y, int32_t dx, int32_t dy, int n, uint8_t* d) const {
        // The whole span is inside when both ends are (positions are linear).
        const int64_t x1 = x + static_cast<int64_t>(dx) * (n - 1), y1 = y + static_cast<int64_t>(dy) * (n - 1);
        const int64_t lo = static_cast<int64_t>(1) << kFracBits;
        // One extra column on the right: the RGB loader reads 4 bytes per pixel.
        const int64_t hx = (src.width - 4) * lo, hy = (src.height - 3) * lo;
        const bool inside = std::min<int64_t>(x, x1) >= lo && std::max<int64_t>(x, x1) < hx && std::min<int64_t>(y, y1) >= lo && std::max<int64_t>(y, y1) < hy;
        if (inside) {
            for (int i = 0; i < n; ++i, x += dx, y += dy, d += out_ch)
                sample(src.row((y >> kFracBits) - 1) + static_cast<size_t>((x >> kFracBits) - 1) * src_ch, src.stride, x, y, d);
        } else {
            for (int i = 0; i < n; ++i, x += dx, y += dy, d += out_ch) one(x, y, d);
        }
    }
};

inline int32_t to_fixed(float v) {
    // Mesh nodes are finite and within +-30000 (clip in warp_with_mesh).
    return static_cast<int32_t>(std::lround(static_cast<double>(v) * 65536.0));
}

}  // namespace

namespace {
std::atomic<int> g_worker_threads{0};
}

int worker_threads() {
    const int fixed = g_worker_threads.load(std::memory_order_relaxed);
    if (fixed > 0) return fixed;
    const int hc = static_cast<int>(std::thread::hardware_concurrency());
    return std::clamp(hc / 2 + 1, 1, 6);
}

void set_worker_threads(int n) { g_worker_threads = std::clamp(n, 0, 16); }

WarpMesh perspective_mesh(const Quad& q, int out_w, int out_h, int turns) {
    WarpMesh m;
    if (out_w <= 0 || out_h <= 0) return m;
    turns = ((turns % 4) + 4) % 4;
    // Rotating the page clockwise once moves its bottom-left corner to the
    // top-left, and so on.
    Quad r;
    for (int i = 0; i < 4; ++i) r.p[i] = q.p[(i + 4 - turns) % 4];
    const float fw = static_cast<float>(out_w), fh = static_cast<float>(out_h);
    const PointF dst[4] = {{0, 0}, {fw, 0}, {fw, fh}, {0, fh}};
    Homography h;
    if (!solve_homography(dst, r.p, &h)) return m;
    m.out_width = out_w;
    m.out_height = out_h;
    m.step = std::max(out_w, out_h) <= 512 ? 8 : 16;
    m.cols = (out_w + m.step - 1) / m.step + 1;
    m.rows = (out_h + m.step - 1) / m.step + 1;
    m.node.resize(static_cast<size_t>(m.cols) * m.rows);
    for (int j = 0; j < m.rows; ++j)
        for (int i = 0; i < m.cols; ++i) {
            const double x = static_cast<double>(i) * m.step, y = static_cast<double>(j) * m.step;
            const double w = h.m[6] * x + h.m[7] * y + h.m[8];
            PointF p{-1e6f, -1e6f};  // behind the camera: outside the photo
            if (w > 1e-9) p = {static_cast<float>((h.m[0] * x + h.m[1] * y + h.m[2]) / w), static_cast<float>((h.m[3] * x + h.m[4] * y + h.m[5]) / w)};
            if (!std::isfinite(p.x) || !std::isfinite(p.y)) return WarpMesh{};
            m.node[static_cast<size_t>(j) * m.cols + i] = p;
        }
    return m;
}

bool warp_with_mesh(const ImageView& src, const WarpMesh& mesh, const MutableView& out) {
    if (src.empty() || out.empty() || mesh.empty() || mesh.step <= 0) return false;
    if (out.width != mesh.out_width || out.height != mesh.out_height) return false;
    if (src.width > 30000 || src.height > 30000) return false;
    if (out.channels != 1 && !(out.channels == 3 && src.channels >= 3)) return false;
    if (mesh.cols < (mesh.out_width + mesh.step - 1) / mesh.step + 1 || mesh.rows < (mesh.out_height + mesh.step - 1) / mesh.step + 1 ||
        mesh.node.size() < static_cast<size_t>(mesh.cols) * mesh.rows)
        return false;

    // Average shrink factor, from the area the mesh covers in the photo.
    double area = 0;
    double cells = 0;
    for (int j = 0; j + 1 < mesh.rows; ++j)
        for (int i = 0; i + 1 < mesh.cols; ++i) {
            // Cells that reach past the page's edge can lie near the horizon and say nothing about its scale.
            if ((j && (j + 1) * mesh.step > mesh.out_height) || (i && (i + 1) * mesh.step > mesh.out_width)) continue;
            cells += static_cast<double>(mesh.step) * mesh.step;
            const PointF& a = mesh.node[static_cast<size_t>(j) * mesh.cols + i];
            const PointF& b = mesh.node[static_cast<size_t>(j) * mesh.cols + i + 1];
            const PointF& c = mesh.node[static_cast<size_t>(j + 1) * mesh.cols + i];
            const double cell = std::fabs(static_cast<double>(b.x - a.x) * (c.y - a.y) - static_cast<double>(b.y - a.y) * (c.x - a.x));
            if (cell < 1e9) area += cell;
        }
    const double shrink = std::sqrt(std::max(1e-9, area / cells));
    const int k = std::clamp(static_cast<int>(std::lround(shrink)), 1, 16);  // k x k samples per output pixel

    Sampler s;
    s.src = src;
    s.src_ch = src.channels;
    s.out_ch = out.channels;
    s.use_cubic = k == 1;
    const int step = mesh.step, w = out.width;
    const auto clip = [](float v) { return std::clamp(v, -30000.0f, 30000.0f); };

    parallel_blocks(out.height, 16, [&](int y0, int y1) {
        std::vector<uint8_t> line;
        std::vector<uint32_t> acc;
        if (k > 1) {
            line.resize(static_cast<size_t>(w) * k * s.out_ch);
            acc.resize(static_cast<size_t>(w) * s.out_ch);
        }
        std::vector<PointF> at(static_cast<size_t>(mesh.cols));
        for (int y = y0; y < y1; ++y) {
            uint8_t* d = out.row(y);
            if (k > 1) std::fill(acc.begin(), acc.end(), 0u);
            for (int sub = 0; sub < k; ++sub) {
                const float fy = (static_cast<float>(y) + (static_cast<float>(sub) + 0.5f) / static_cast<float>(k)) / static_cast<float>(step);
                const int row = std::min(static_cast<int>(fy), mesh.rows - 2);
                const float wy = fy - static_cast<float>(row);
                const PointF* n0 = &mesh.node[static_cast<size_t>(row) * mesh.cols];
                const PointF* n1 = n0 + mesh.cols;
                for (int i = 0; i < mesh.cols; ++i) {
                    at[static_cast<size_t>(i)].x = clip(n0[i].x + (n1[i].x - n0[i].x) * wy);
                    at[static_cast<size_t>(i)].y = clip(n0[i].y + (n1[i].y - n0[i].y) * wy);
                }
                uint8_t* target = k > 1 ? line.data() : d;
                for (int i = 0; i * step < w; ++i) {
                    const PointF &a = at[static_cast<size_t>(i)], &b = at[static_cast<size_t>(i) + 1];
                    const float per = 1.0f / static_cast<float>(step * k);
                    const float dx = (b.x - a.x) * per, dy = (b.y - a.y) * per;
                    const int n = std::min(step, w - i * step) * k;
                    s.run(to_fixed(a.x + dx * 0.5f - 0.5f), to_fixed(a.y + dy * 0.5f - 0.5f), to_fixed(dx), to_fixed(dy), n,
                          target + static_cast<size_t>(i) * step * k * s.out_ch);
                }
                if (k > 1) {
                    const uint8_t* p = line.data();
                    uint32_t* q = acc.data();
                    for (int x = 0; x < w; ++x, q += s.out_ch)
                        for (int t = 0; t < k; ++t, p += s.out_ch)
                            for (int c = 0; c < s.out_ch; ++c) q[c] += p[c];
                }
            }
            if (k > 1) {
                const uint32_t div = static_cast<uint32_t>(k) * static_cast<uint32_t>(k);
                for (size_t i = 0; i < acc.size(); ++i) d[i] = static_cast<uint8_t>((acc[i] + div / 2) / div);
            }
        }
    });
    return true;
}

}  // namespace aq
