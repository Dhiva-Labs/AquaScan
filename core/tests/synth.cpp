#include "synth.h"

#include <algorithm>
#include <cmath>
#include <vector>

#include "aquascan/geometry.h"

namespace aqt {

namespace {
struct Rng {
    unsigned s;
    unsigned next() {
        s ^= s << 13;
        s ^= s >> 17;
        s ^= s << 5;
        return s;
    }
    int range(int lo, int hi) { return lo + static_cast<int>(next() % static_cast<unsigned>(hi - lo + 1)); }
};
}  // namespace

bool inside(const aq::Quad& q, float x, float y) {
    int sign = 0;
    for (int i = 0; i < 4; ++i) {
        const aq::PointF& a = q.p[i];
        const aq::PointF& b = q.p[(i + 1) % 4];
        const float c = (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x);
        const int s = c > 0 ? 1 : (c < 0 ? -1 : 0);
        if (s == 0) continue;
        if (sign == 0) sign = s;
        else if (s != sign) return false;
    }
    return true;
}

float corner_error(const aq::Quad& a, const aq::Quad& b, int w, int h) {
    float worst = 0;
    for (int i = 0; i < 4; ++i)
        worst = std::max(worst, std::hypot(a.p[i].x - b.p[i].x, a.p[i].y - b.p[i].y));
    return worst / std::hypot(static_cast<float>(w), static_cast<float>(h));
}

aq::Image render(const Scene& s) {
    const int ch = s.color ? 3 : 1;
    aq::Image img(s.width, s.height, ch);
    Rng rng{s.seed * 2654435761u + 1};

    // Page coordinates: map each pixel back to the unit page square so text
    // and shadows follow the perspective.
    const aq::PointF unit[4] = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
    aq::Homography to_page;
    aq::solve_homography(s.page.p, unit, &to_page);

    // Coarse grain texture for the background (blotches, not per-pixel).
    const int cell = 24;
    const int gw = s.width / cell + 2, gh = s.height / cell + 2;
    std::vector<int> grain(static_cast<size_t>(gw) * gh);
    for (int& g : grain) g = rng.range(-s.background_noise, s.background_noise);

    for (int y = 0; y < s.height; ++y) {
        for (int x = 0; x < s.width; ++x) {
            // 2x2 supersampling for anti-aliased page edges.
            float acc = 0;
            float acc_r = 0, acc_b = 0;
            for (int sy = 0; sy < 2; ++sy)
                for (int sx = 0; sx < 2; ++sx) {
                    const float px = x + 0.25f + 0.5f * sx, py = y + 0.25f + 0.5f * sy;
                    float v, r_off = 0, b_off = 0;
                    if (inside(s.page, px, py)) {
                        const aq::PointF u = to_page.apply({px, py});
                        v = static_cast<float>(s.paper) * (1.0f - s.shadow * u.x * 0.6f);
                        if (s.text) {
                            // Lines of "words" between 12% and 88% of the page.
                            const float line = u.y * 30.0f;
                            const float frac = line - std::floor(line);
                            const int li = static_cast<int>(line);
                            const bool in_line = li >= 4 && li < 27 && frac > 0.35f && frac < 0.65f;
                            const float word = u.x * 14.0f + (li % 3) * 0.37f;
                            const bool in_word = (word - std::floor(word)) < 0.78f && u.x > 0.1f && u.x < 0.9f;
                            if (in_line && in_word) v = 40;
                        }
                        r_off = 6;
                        b_off = -8;  // warm paper
                    } else {
                        // Smooth value noise (bilinear between grid points):
                        // blotchy like wood or fabric, without the long straight
                        // grid edges that no real surface has.
                        const float gx = px / cell, gy = py / cell;
                        const int ix = static_cast<int>(gx), iy = static_cast<int>(gy);
                        const float fx = gx - ix, fy = gy - iy;
                        auto G = [&](int xx, int yy) {
                            return static_cast<float>(grain[static_cast<size_t>(std::min(yy, gh - 1)) * gw +
                                                            std::min(xx, gw - 1)]);
                        };
                        const float g = (G(ix, iy) * (1 - fx) + G(ix + 1, iy) * fx) * (1 - fy) +
                                        (G(ix, iy + 1) * (1 - fx) + G(ix + 1, iy + 1) * fx) * fy;
                        v = static_cast<float>(s.background) + g;
                        r_off = static_cast<float>(s.background_r);
                        b_off = static_cast<float>(s.background_b);
                    }
                    acc += v;
                    acc_r += r_off;
                    acc_b += b_off;
                }
            const float v = acc / 4;
            const int noise = rng.range(-3, 3);
            auto clamp = [](float f) { return static_cast<uint8_t>(std::clamp(f, 0.0f, 255.0f)); };
            if (ch == 1) {
                img.at(x, y) = clamp(v + noise);
            } else {
                img.at(x, y, 0) = clamp(v + acc_r / 4 + noise);
                img.at(x, y, 1) = clamp(v + noise);
                img.at(x, y, 2) = clamp(v + acc_b / 4 + noise);
            }
        }
    }
    return img;
}

}  // namespace aqt
