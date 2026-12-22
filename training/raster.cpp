// SPDX-License-Identifier: GPL-3.0-or-later
// Triangle rasteriser with a z-buffer: grid mesh -> per-pixel (u, v, shade, depth).
#include <algorithm>
#include <cmath>
#include <cstring>
extern "C" void raster_grid(const float* xyz, const float* shade, int gw, int gh, int W, int H, float* uo, float* vo, float* so, float* zb) {
    const int n = W * H;
    for (int i = 0; i < n; ++i) { uo[i] = -1; vo[i] = -1; so[i] = 0; zb[i] = 1e30f; }
    auto tri = [&](int a, int b, int c) {
        const float *A = xyz + 3 * a, *B = xyz + 3 * b, *C = xyz + 3 * c;
        const float area = (B[0] - A[0]) * (C[1] - A[1]) - (B[1] - A[1]) * (C[0] - A[0]);
        if (std::fabs(area) < 1e-9f) return;
        const int x0 = std::max(0, (int)std::floor(std::min({A[0], B[0], C[0]}))), x1 = std::min(W - 1, (int)std::ceil(std::max({A[0], B[0], C[0]})));
        const int y0 = std::max(0, (int)std::floor(std::min({A[1], B[1], C[1]}))), y1 = std::min(H - 1, (int)std::ceil(std::max({A[1], B[1], C[1]})));
        const float iz[3] = {1 / A[2], 1 / B[2], 1 / C[2]};
        const int id[3] = {a, b, c};
        float u[3], v[3], s[3];
        for (int k = 0; k < 3; ++k) { u[k] = (float)(id[k] % gw) / (gw - 1); v[k] = (float)(id[k] / gw) / (gh - 1); s[k] = shade[id[k]]; }
        for (int y = y0; y <= y1; ++y)
            for (int x = x0; x <= x1; ++x) {
                const float px = x + 0.5f, py = y + 0.5f;
                float w0 = ((B[0] - px) * (C[1] - py) - (B[1] - py) * (C[0] - px)) / area;
                float w1 = ((C[0] - px) * (A[1] - py) - (C[1] - py) * (A[0] - px)) / area;
                float w2 = 1 - w0 - w1;
                if (w0 < -1e-4f || w1 < -1e-4f || w2 < -1e-4f) continue;
                const float q0 = w0 * iz[0], q1 = w1 * iz[1], q2 = w2 * iz[2], q = q0 + q1 + q2;
                const float z = 1 / q;
                const int i = y * W + x;
                if (z >= zb[i]) continue;
                zb[i] = z;
                uo[i] = (q0 * u[0] + q1 * u[1] + q2 * u[2]) / q;
                vo[i] = (q0 * v[0] + q1 * v[1] + q2 * v[2]) / q;
                so[i] = (q0 * s[0] + q1 * s[1] + q2 * s[2]) / q;
            }
    };
    for (int j = 0; j + 1 < gh; ++j)
        for (int i = 0; i + 1 < gw; ++i) {
            const int a = j * gw + i, b = a + 1, c = a + gw, d = c + 1;
            tri(a, b, d);
            tri(a, d, c);
        }
}
