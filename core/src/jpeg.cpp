// SPDX-License-Identifier: GPL-3.0-or-later
//
// Baseline (sequential, Huffman) JPEG encoder following ITU-T T.81.
// Forward DCT is the float AAN algorithm with its scale factors folded into
// the quantization step.
#include "aquascan/jpeg.h"

#include <algorithm>
#include <cmath>
#include <vector>

#include "parallel.h"

namespace aq {

namespace {

constexpr int kZigzag[64] = {0,  1,  8,  16, 9,  2,  3,  10, 17, 24, 32, 25, 18, 11, 4,  5,
                             12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6,  7,  14, 21, 28,
                             35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51,
                             58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63};

// The same scan over a transposed block.
struct ZigzagT {
    int v[64];
    constexpr ZigzagT() : v() {
        for (int i = 0; i < 64; ++i) v[i] = (kZigzag[i] % 8) * 8 + kZigzag[i] / 8;
    }
    constexpr int operator[](int i) const { return v[i]; }
};
constexpr ZigzagT kZigzagT;

// Annex K example quantization tables, natural (row-major) order.
constexpr int kLumaQ[64] = {16, 11, 10, 16, 24,  40,  51,  61,  12, 12, 14, 19, 26,  58,  60,  55,
                            14, 13, 16, 24, 40,  57,  69,  56,  14, 17, 22, 29, 51,  87,  80,  62,
                            18, 22, 37, 56, 68,  109, 103, 77,  24, 35, 55, 64, 81,  104, 113, 92,
                            49, 64, 78, 87, 103, 121, 120, 101, 72, 92, 95, 98, 112, 100, 103, 99};
constexpr int kChromaQ[64] = {17, 18, 24, 47, 99, 99, 99, 99, 18, 21, 26, 66, 99, 99, 99, 99,
                              24, 26, 56, 99, 99, 99, 99, 99, 47, 66, 99, 99, 99, 99, 99, 99,
                              99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99,
                              99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99};

// Code-length counts (index 0 = 1-bit codes) of the Annex K tables.
constexpr uint8_t kDcLumaBits[16] = {0, 1, 5, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0};
constexpr uint8_t kDcChromaBits[16] = {0, 3, 1, 1, 1, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0};
constexpr uint8_t kAcLumaBits[16] = {0, 2, 1, 3, 3, 2, 4, 3, 5, 5, 4, 4, 0, 0, 1, 0x7d};
constexpr uint8_t kAcChromaBits[16] = {0, 2, 1, 2, 4, 4, 3, 4, 7, 5, 4, 4, 0, 1, 2, 0x77};

// Most frequent AC symbols first (start of the Annex K lists). The remaining
// symbols are appended in numeric order; the table stays valid because the
// encoder writes exactly the table it uses.
constexpr uint8_t kAcLumaHead[] = {0x01, 0x02, 0x03, 0x00, 0x04, 0x11, 0x05, 0x12, 0x21, 0x31, 0x41,
                                   0x06, 0x13, 0x51, 0x61, 0x07, 0x22, 0x71, 0x14, 0x32, 0x81, 0x91,
                                   0xa1, 0x08, 0x23, 0x42, 0xb1, 0xc1, 0x15, 0x52, 0xd1, 0xf0};
constexpr uint8_t kAcChromaHead[] = {0x00, 0x01, 0x02, 0x03, 0x11, 0x04, 0x05, 0x21, 0x31, 0x06, 0x12,
                                     0x41, 0x51, 0x07, 0x61, 0x71, 0x13, 0x22, 0x32, 0x81, 0x08, 0x14,
                                     0x42, 0x91, 0xa1, 0xb1, 0xc1, 0x09, 0x23, 0x33, 0x52, 0xf0};

std::vector<uint8_t> ac_symbols(const uint8_t* head, size_t n) {
    std::vector<uint8_t> v(head, head + n);
    std::vector<bool> used(256, false);
    for (uint8_t s : v) used[s] = true;
    // All baseline AC symbols: EOB, ZRL, and (run 0..15, size 1..10).
    for (int run = 0; run < 16; ++run)
        for (int size = 1; size <= 10; ++size) {
            const int s = (run << 4) | size;
            if (!used[s]) { v.push_back(static_cast<uint8_t>(s)); used[s] = true; }
        }
    if (!used[0x00]) v.push_back(0x00);
    if (!used[0xf0]) v.push_back(0xf0);
    return v;  // 162 symbols
}

struct HuffTable {
    uint16_t code[256] = {};
    uint8_t len[256] = {};
    const uint8_t* bits = nullptr;
    std::vector<uint8_t> values;

    void build(const uint8_t* b, std::vector<uint8_t> vals) {
        bits = b;
        values = std::move(vals);
        int code_v = 0;
        size_t k = 0;
        for (int l = 1; l <= 16; ++l) {
            for (int i = 0; i < b[l - 1]; ++i, ++k) {
                code[values[k]] = static_cast<uint16_t>(code_v++);
                len[values[k]] = static_cast<uint8_t>(l);
            }
            code_v <<= 1;
        }
    }
};

class BitWriter {
public:
    explicit BitWriter(const ByteSink& sink) : sink_(sink) { buf_.reserve(kChunk + 8); }

    void bytes(const uint8_t* p, size_t n) {
        buf_.insert(buf_.end(), p, p + n);
        maybe_flush();
    }
    void byte(uint8_t b) { buf_.push_back(b); }
    void u16(int v) {
        buf_.push_back(static_cast<uint8_t>(v >> 8));
        buf_.push_back(static_cast<uint8_t>(v));
    }
    void bits(uint32_t value, int n) {
        acc_ = (acc_ << n) | (value & ((1u << n) - 1));
        nbits_ += n;
        while (nbits_ >= 8) {
            const uint8_t b = static_cast<uint8_t>(acc_ >> (nbits_ - 8));
            buf_.push_back(b);
            if (b == 0xFF) buf_.push_back(0x00);  // byte stuffing
            nbits_ -= 8;
        }
        acc_ &= (1u << nbits_) - 1;
        maybe_flush();
    }
    void pad() {  // fill the last byte with 1-bits
        if (nbits_ > 0) bits((1u << (8 - nbits_)) - 1, 8 - nbits_);
    }
    bool finish() {
        if (!ok_) return false;
        if (!buf_.empty()) ok_ = sink_(buf_.data(), buf_.size());
        buf_.clear();
        return ok_;
    }
    bool ok() const { return ok_; }

private:
    static constexpr size_t kChunk = 16 * 1024;
    void maybe_flush() {
        if (buf_.size() >= kChunk && ok_) {
            ok_ = sink_(buf_.data(), buf_.size());
            buf_.clear();
        }
    }
    const ByteSink& sink_;
    std::vector<uint8_t> buf_;
    uint32_t acc_ = 0;
    int nbits_ = 0;
    bool ok_ = true;
};

// One pass of the AAN transform over all eight columns at once; written as
// plain loops over lanes so compilers turn it into SIMD code.
void fdct_columns(float* d) {
    for (int c = 0; c < 8; ++c) {
        float *p0 = d + c, *p1 = p0 + 8, *p2 = p0 + 16, *p3 = p0 + 24, *p4 = p0 + 32, *p5 = p0 + 40, *p6 = p0 + 48, *p7 = p0 + 56;
        const float tmp0 = *p0 + *p7, tmp7 = *p0 - *p7;
        const float tmp1 = *p1 + *p6, tmp6 = *p1 - *p6;
        const float tmp2 = *p2 + *p5, tmp5 = *p2 - *p5;
        const float tmp3 = *p3 + *p4, tmp4 = *p3 - *p4;

        const float tmp10 = tmp0 + tmp3, tmp13 = tmp0 - tmp3;
        const float tmp11 = tmp1 + tmp2, tmp12 = tmp1 - tmp2;
        const float z1 = (tmp12 + tmp13) * 0.707106781f;

        const float t10 = tmp4 + tmp5, t11 = tmp5 + tmp6, t12 = tmp6 + tmp7;
        const float z5 = (t10 - t12) * 0.382683433f;
        const float z2 = 0.541196100f * t10 + z5;
        const float z4 = 1.306562965f * t12 + z5;
        const float z3 = t11 * 0.707106781f;
        const float z11 = tmp7 + z3, z13 = tmp7 - z3;

        *p0 = tmp10 + tmp11;
        *p4 = tmp10 - tmp11;
        *p2 = tmp13 + z1;
        *p6 = tmp13 - z1;
        *p5 = z13 + z2;
        *p3 = z13 - z2;
        *p1 = z11 + z4;
        *p7 = z11 - z4;
    }
}

void transpose(const float* a, float* b) {
    for (int y = 0; y < 8; ++y)
        for (int x = 0; x < 8; ++x) b[x * 8 + y] = a[y * 8 + x];
}

struct Quantizer {
    int table[64];   // natural order, written to DQT in zigzag order
    float scale_t[64]; // transposed order: 1 / (q * aan_row * aan_col * 8)

    void build(const int* base, int quality) {
        quality = std::clamp(quality, 1, 100);
        const int s = quality < 50 ? 5000 / quality : 200 - quality * 2;
        static const float aan[8] = {1.0f, 1.387039845f, 1.306562965f, 1.175875602f,
                                     1.0f, 0.785694958f, 0.541196100f, 0.275899379f};
        for (int i = 0; i < 64; ++i) {
            table[i] = std::clamp((base[i] * s + 50) / 100, 1, 255);
            scale_t[(i % 8) * 8 + i / 8] = 1.0f / (static_cast<float>(table[i]) * aan[i / 8] * aan[i % 8] * 8.0f);
        }
    }
};

inline int bit_size(int v) {
    unsigned u = static_cast<unsigned>(v < 0 ? -v : v);
#if defined(__GNUC__) || defined(__clang__)
    return u ? 32 - __builtin_clz(u) : 0;
#else
    int n = 0;
    while (u) { ++n; u >>= 1; }
    return n;
#endif
}

void encode_block(BitWriter& bw, float* blk, const Quantizer& q, int* prev_dc, const HuffTable& dc,
                  const HuffTable& ac) {
    float tr[64];
    fdct_columns(blk);
    transpose(blk, tr);
    fdct_columns(tr);  // rows of the block; the result stays transposed
    int natural[64];
    for (int i = 0; i < 64; ++i) {
        const float v = tr[i] * q.scale_t[i];
        natural[i] = static_cast<int>(v + (v < 0 ? -0.5f : 0.5f));
    }
    int coef[64];
    for (int i = 0; i < 64; ++i) coef[i] = natural[kZigzagT[i]];
    const int diff = coef[0] - *prev_dc;
    *prev_dc = coef[0];
    const int dsz = bit_size(diff);
    bw.bits(dc.code[dsz], dc.len[dsz]);
    if (dsz) bw.bits(static_cast<uint32_t>(diff < 0 ? diff + (1 << dsz) - 1 : diff), dsz);

    int last = 63;
    while (last > 0 && coef[last] == 0) --last;
    int run = 0;
    for (int i = 1; i <= last; ++i) {
        const int v = std::clamp(coef[i], -1023, 1023);  // baseline AC limit
        if (v == 0) {
            ++run;
            continue;
        }
        while (run > 15) {
            bw.bits(ac.code[0xF0], ac.len[0xF0]);
            run -= 16;
        }
        const int sz = bit_size(v);
        const int sym = (run << 4) | sz;
        bw.bits(ac.code[sym], ac.len[sym]);
        bw.bits(static_cast<uint32_t>(v < 0 ? v + (1 << sz) - 1 : v), sz);
        run = 0;
    }
    if (last < 63) bw.bits(ac.code[0x00], ac.len[0x00]);
}

void write_dht(BitWriter& bw, int cls_id, const HuffTable& t) {
    bw.byte(0xFF);
    bw.byte(0xC4);
    bw.u16(2 + 1 + 16 + static_cast<int>(t.values.size()));
    bw.byte(static_cast<uint8_t>(cls_id));
    bw.bytes(t.bits, 16);
    bw.bytes(t.values.data(), t.values.size());
}

// Pixel rows of one block row, with the last row and column repeated past the
// edge of the image.
struct BlockRows {
    const uint8_t* row[16];
    BlockRows(const ImageView& img, int y, int n) {
        for (int i = 0; i < n; ++i) row[i] = img.row(std::min(y + i, img.height - 1));
    }
};

void encode_gray_rows(BitWriter& bw, const ImageView& img, int y0, int y1, const Quantizer& ql, const HuffTable& dcl,
                      const HuffTable& acl) {
    const int w = img.width;
    int dc_y = 0;
    float blk[64];
    for (int by = y0; by < y1; by += 8) {
        const BlockRows r(img, by, 8);
        for (int bx = 0; bx < w; bx += 8) {
            for (int y = 0; y < 8; ++y) {
                const uint8_t* p = r.row[y];
                if (bx + 8 <= w)
                    for (int x = 0; x < 8; ++x) blk[y * 8 + x] = static_cast<float>(p[bx + x]) - 128.0f;
                else
                    for (int x = 0; x < 8; ++x) blk[y * 8 + x] = static_cast<float>(p[std::min(bx + x, w - 1)]) - 128.0f;
            }
            encode_block(bw, blk, ql, &dc_y, dcl, acl);
        }
    }
}

void encode_color_rows(BitWriter& bw, const ImageView& img, int y0, int y1, const Quantizer& ql, const Quantizer& qc,
                       const HuffTable& dcl, const HuffTable& acl, const HuffTable& dcc, const HuffTable& acc) {
    const int w = img.width, ch = img.channels;
    int dc_y = 0, dc_cb = 0, dc_cr = 0;
    float luma[256], cb[64], cr[64], blk[64];
    float r[16], g[16], b[16], sb[8] = {}, sr[8] = {};
    for (int my = y0; my < y1; my += 16) {
        const BlockRows rows(img, my, 16);
        for (int mx = 0; mx < w; mx += 16) {
            for (int y = 0; y < 16; ++y) {
                const uint8_t* p = rows.row[y];
                if (mx + 16 <= w) {
                    p += static_cast<size_t>(mx) * ch;
                    for (int x = 0; x < 16; ++x) { r[x] = p[x * ch]; g[x] = p[x * ch + 1]; b[x] = p[x * ch + 2]; }
                } else {
                    for (int x = 0; x < 16; ++x) {
                        const uint8_t* q = p + static_cast<size_t>(std::min(mx + x, w - 1)) * ch;
                        r[x] = q[0]; g[x] = q[1]; b[x] = q[2];
                    }
                }
                for (int x = 0; x < 16; ++x) luma[y * 16 + x] = 0.299f * r[x] + 0.587f * g[x] + 0.114f * b[x] - 128.0f;
                // Chroma, averaged over 2x2 pixels.
                if ((y & 1) == 0)
                    for (int x = 0; x < 8; ++x) sb[x] = sr[x] = 0;
                for (int x = 0; x < 8; ++x) {
                    const float rr = r[2 * x] + r[2 * x + 1], gg = g[2 * x] + g[2 * x + 1], bb = b[2 * x] + b[2 * x + 1];
                    sb[x] += -0.168736f * rr - 0.331264f * gg + 0.5f * bb;
                    sr[x] += 0.5f * rr - 0.418688f * gg - 0.081312f * bb;
                }
                if (y & 1)
                    for (int x = 0; x < 8; ++x) {
                        cb[(y >> 1) * 8 + x] = sb[x] * 0.25f;
                        cr[(y >> 1) * 8 + x] = sr[x] * 0.25f;
                    }
            }
            for (int sub = 0; sub < 4; ++sub) {
                const float* src = &luma[(sub >> 1) * 128 + (sub & 1) * 8];
                for (int y = 0; y < 8; ++y)
                    for (int x = 0; x < 8; ++x) blk[y * 8 + x] = src[y * 16 + x];
                encode_block(bw, blk, ql, &dc_y, dcl, acl);
            }
            encode_block(bw, cb, qc, &dc_cb, dcc, acc);
            encode_block(bw, cr, qc, &dc_cr, dcc, acc);
        }
    }
}

}  // namespace

bool encode_jpeg(const ImageView& img, int quality, const ByteSink& sink) {
    if (img.empty() || (img.channels != 1 && img.channels != 3) || img.width > 65535 || img.height > 65535)
        return false;
    const bool color = img.channels != 1;

    Quantizer ql, qc;
    ql.build(kLumaQ, quality);
    qc.build(kChromaQ, quality);
    HuffTable dcl, dcc, acl, acc;
    std::vector<uint8_t> dc_vals(12);
    for (int i = 0; i < 12; ++i) dc_vals[i] = static_cast<uint8_t>(i);
    dcl.build(kDcLumaBits, dc_vals);
    dcc.build(kDcChromaBits, dc_vals);
    acl.build(kAcLumaBits, ac_symbols(kAcLumaHead, sizeof kAcLumaHead));
    acc.build(kAcChromaBits, ac_symbols(kAcChromaHead, sizeof kAcChromaHead));

    BitWriter bw(sink);
    bw.byte(0xFF); bw.byte(0xD8);  // SOI

    // DQT
    bw.byte(0xFF); bw.byte(0xDB);
    bw.u16(2 + (color ? 2 : 1) * 65);
    bw.byte(0x00);
    for (int i = 0; i < 64; ++i) bw.byte(static_cast<uint8_t>(ql.table[kZigzag[i]]));
    if (color) {
        bw.byte(0x01);
        for (int i = 0; i < 64; ++i) bw.byte(static_cast<uint8_t>(qc.table[kZigzag[i]]));
    }

    // SOF0
    const int ncomp = color ? 3 : 1;
    bw.byte(0xFF); bw.byte(0xC0);
    bw.u16(8 + 3 * ncomp);
    bw.byte(8);
    bw.u16(img.height);
    bw.u16(img.width);
    bw.byte(static_cast<uint8_t>(ncomp));
    if (color) {
        bw.byte(1); bw.byte(0x22); bw.byte(0);  // Y, 2x2 sampling
        bw.byte(2); bw.byte(0x11); bw.byte(1);  // Cb
        bw.byte(3); bw.byte(0x11); bw.byte(1);  // Cr
    } else {
        bw.byte(1); bw.byte(0x11); bw.byte(0);
    }

    write_dht(bw, 0x00, dcl);
    write_dht(bw, 0x10, acl);
    if (color) {
        write_dht(bw, 0x01, dcc);
        write_dht(bw, 0x11, acc);
    }

    // The page is coded in independent bands, separated by restart markers, so
    // several cores can work on it. A band is a few rows of blocks.
    const int w = img.width, h = img.height;
    const int mcu = color ? 16 : 8;
    const int mcu_cols = (w + mcu - 1) / mcu, mcu_rows = (h + mcu - 1) / mcu;
    const int band = std::min(color ? 8 : 16, std::max(1, 65535 / mcu_cols));
    const int bands = (mcu_rows + band - 1) / band;
    if (bands > 1) {  // DRI
        bw.byte(0xFF); bw.byte(0xDD);
        bw.u16(4);
        bw.u16(mcu_cols * band);
    }

    // SOS
    bw.byte(0xFF); bw.byte(0xDA);
    bw.u16(6 + 2 * ncomp);
    bw.byte(static_cast<uint8_t>(ncomp));
    if (color) {
        bw.byte(1); bw.byte(0x00);
        bw.byte(2); bw.byte(0x11);
        bw.byte(3); bw.byte(0x11);
    } else {
        bw.byte(1); bw.byte(0x00);
    }
    bw.byte(0); bw.byte(63); bw.byte(0);

    if (!bw.finish()) return false;

    const auto encode_band = [&](int index, std::vector<uint8_t>* out) {
        const ByteSink collect = [out](const uint8_t* d, size_t n) {
            out->insert(out->end(), d, d + n);
            return true;
        };
        BitWriter bits(collect);
        const int y0 = index * band * mcu, y1 = std::min(h, y0 + band * mcu);
        if (color) encode_color_rows(bits, img, y0, y1, ql, qc, dcl, acl, dcc, acc);
        else encode_gray_rows(bits, img, y0, y1, ql, dcl, acl);
        bits.pad();
        if (index + 1 < bands) {
            bits.byte(0xFF);
            bits.byte(static_cast<uint8_t>(0xD0 + index % 8));  // RSTn
        }
        bits.finish();
    };
    // A group of bands at a time keeps the working memory small.
    const int group = std::max(1, worker_threads() * 2);
    std::vector<std::vector<uint8_t>> part(static_cast<size_t>(std::min(group, bands)));
    for (int g = 0; g < bands; g += group) {
        const int n = std::min(group, bands - g);
        parallel_blocks(n, 1, [&](int a, int b) {
            for (int i = a; i < b; ++i) {
                part[static_cast<size_t>(i)].clear();
                encode_band(g + i, &part[static_cast<size_t>(i)]);
            }
        }, 2);
        for (int i = 0; i < n; ++i)
            if (!sink(part[static_cast<size_t>(i)].data(), part[static_cast<size_t>(i)].size())) return false;
    }
    const uint8_t eoi[2] = {0xFF, 0xD9};
    return sink(eoi, 2);
}

}  // namespace aq
