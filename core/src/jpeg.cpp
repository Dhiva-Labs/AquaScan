// SPDX-License-Identifier: GPL-3.0-or-later
//
// Baseline (sequential, Huffman) JPEG encoder following ITU-T T.81.
// Forward DCT is the float AAN algorithm with its scale factors folded into
// the quantization step.
#include "aquascan/jpeg.h"

#include <algorithm>
#include <cmath>
#include <vector>

namespace aq {

namespace {

constexpr int kZigzag[64] = {0,  1,  8,  16, 9,  2,  3,  10, 17, 24, 32, 25, 18, 11, 4,  5,
                             12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6,  7,  14, 21, 28,
                             35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51,
                             58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63};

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

void fdct_1d(float* d, int stride) {
    float* p0 = d;
    float* p1 = d + stride;
    float* p2 = d + 2 * stride;
    float* p3 = d + 3 * stride;
    float* p4 = d + 4 * stride;
    float* p5 = d + 5 * stride;
    float* p6 = d + 6 * stride;
    float* p7 = d + 7 * stride;
    const float tmp0 = *p0 + *p7, tmp7 = *p0 - *p7;
    const float tmp1 = *p1 + *p6, tmp6 = *p1 - *p6;
    const float tmp2 = *p2 + *p5, tmp5 = *p2 - *p5;
    const float tmp3 = *p3 + *p4, tmp4 = *p3 - *p4;

    float tmp10 = tmp0 + tmp3, tmp13 = tmp0 - tmp3;
    float tmp11 = tmp1 + tmp2, tmp12 = tmp1 - tmp2;
    *p0 = tmp10 + tmp11;
    *p4 = tmp10 - tmp11;
    const float z1 = (tmp12 + tmp13) * 0.707106781f;
    *p2 = tmp13 + z1;
    *p6 = tmp13 - z1;

    tmp10 = tmp4 + tmp5;
    tmp11 = tmp5 + tmp6;
    tmp12 = tmp6 + tmp7;
    const float z5 = (tmp10 - tmp12) * 0.382683433f;
    const float z2 = 0.541196100f * tmp10 + z5;
    const float z4 = 1.306562965f * tmp12 + z5;
    const float z3 = tmp11 * 0.707106781f;
    const float z11 = tmp7 + z3, z13 = tmp7 - z3;
    *p5 = z13 + z2;
    *p3 = z13 - z2;
    *p1 = z11 + z4;
    *p7 = z11 - z4;
}

struct Quantizer {
    int table[64];   // natural order, written to DQT in zigzag order
    float scale[64]; // natural order: 1 / (q * aan_row * aan_col * 8)

    void build(const int* base, int quality) {
        quality = std::clamp(quality, 1, 100);
        const int s = quality < 50 ? 5000 / quality : 200 - quality * 2;
        static const float aan[8] = {1.0f, 1.387039845f, 1.306562965f, 1.175875602f,
                                     1.0f, 0.785694958f, 0.541196100f, 0.275899379f};
        for (int i = 0; i < 64; ++i) {
            table[i] = std::clamp((base[i] * s + 50) / 100, 1, 255);
            scale[i] = 1.0f / (static_cast<float>(table[i]) * aan[i / 8] * aan[i % 8] * 8.0f);
        }
    }
};

int bit_size(int v) {
    v = v < 0 ? -v : v;
    int n = 0;
    while (v) { ++n; v >>= 1; }
    return n;
}

void encode_block(BitWriter& bw, float* blk, const Quantizer& q, int* prev_dc, const HuffTable& dc,
                  const HuffTable& ac) {
    for (int r = 0; r < 8; ++r) fdct_1d(blk + r * 8, 1);
    for (int c = 0; c < 8; ++c) fdct_1d(blk + c, 8);
    int coef[64];
    for (int i = 0; i < 64; ++i) {
        const int n = kZigzag[i];
        coef[i] = static_cast<int>(std::lround(blk[n] * q.scale[n]));
    }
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

}  // namespace

bool encode_jpeg(const Image& img, int quality, const ByteSink& sink) {
    if (img.empty() || (img.channels != 1 && img.channels != 3) || img.width > 65535 || img.height > 65535)
        return false;
    const bool color = img.channels == 3;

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

    const int w = img.width, h = img.height;
    auto px = [&](int x, int y, int c) {
        return img.at(std::min(x, w - 1), std::min(y, h - 1), c);
    };
    float blk[64];
    int dc_y = 0, dc_cb = 0, dc_cr = 0;

    if (!color) {
        for (int by = 0; by < h && bw.ok(); by += 8)
            for (int bx = 0; bx < w; bx += 8) {
                for (int y = 0; y < 8; ++y)
                    for (int x = 0; x < 8; ++x) blk[y * 8 + x] = static_cast<float>(px(bx + x, by + y, 0)) - 128.0f;
                encode_block(bw, blk, ql, &dc_y, dcl, acl);
            }
    } else {
        float cb[64], cr[64];
        for (int my = 0; my < h && bw.ok(); my += 16)
            for (int mx = 0; mx < w; mx += 16) {
                // Four luma blocks.
                for (int sub = 0; sub < 4; ++sub) {
                    const int ox = mx + (sub & 1) * 8, oy = my + (sub >> 1) * 8;
                    for (int y = 0; y < 8; ++y)
                        for (int x = 0; x < 8; ++x) {
                            const float r = px(ox + x, oy + y, 0), g = px(ox + x, oy + y, 1), b = px(ox + x, oy + y, 2);
                            blk[y * 8 + x] = 0.299f * r + 0.587f * g + 0.114f * b - 128.0f;
                        }
                    encode_block(bw, blk, ql, &dc_y, dcl, acl);
                }
                // Chroma, averaged over 2x2 pixels.
                for (int y = 0; y < 8; ++y)
                    for (int x = 0; x < 8; ++x) {
                        float sb = 0, sr = 0;
                        for (int dy = 0; dy < 2; ++dy)
                            for (int dx = 0; dx < 2; ++dx) {
                                const int xx = mx + 2 * x + dx, yy = my + 2 * y + dy;
                                const float r = px(xx, yy, 0), g = px(xx, yy, 1), b = px(xx, yy, 2);
                                sb += -0.168736f * r - 0.331264f * g + 0.5f * b;
                                sr += 0.5f * r - 0.418688f * g - 0.081312f * b;
                            }
                        cb[y * 8 + x] = sb / 4;
                        cr[y * 8 + x] = sr / 4;
                    }
                encode_block(bw, cb, qc, &dc_cb, dcc, acc);
                encode_block(bw, cr, qc, &dc_cr, dcc, acc);
            }
    }
    bw.pad();
    bw.byte(0xFF); bw.byte(0xD9);  // EOI
    return bw.finish();
}

}  // namespace aq
