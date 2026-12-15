#include "pnm.h"

#include <cctype>
#include <cstdio>

namespace aqtool {

namespace {
// Reads the next header integer, skipping whitespace and # comments.
bool next_int(std::FILE* f, int* v) {
    int c;
    for (;;) {
        c = std::fgetc(f);
        if (c == '#') {
            while (c != '\n' && c != EOF) c = std::fgetc(f);
        } else if (!std::isspace(c)) {
            break;
        }
    }
    if (c == EOF || !std::isdigit(c)) return false;
    long long n = 0;
    while (c != EOF && std::isdigit(c)) {
        n = n * 10 + (c - '0');
        if (n > 1 << 20) return false;
        c = std::fgetc(f);
    }
    *v = static_cast<int>(n);
    return true;  // the single whitespace after the last value is consumed
}
}  // namespace

bool read_pnm(const std::string& path, aq::Image* out, std::string* err) {
    std::FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) { *err = "cannot open " + path; return false; }
    char magic[2];
    int w, h, maxv;
    if (std::fread(magic, 1, 2, f) != 2 || magic[0] != 'P' || (magic[1] != '5' && magic[1] != '6') ||
        !next_int(f, &w) || !next_int(f, &h) || !next_int(f, &maxv) || maxv != 255 || w <= 0 || h <= 0) {
        std::fclose(f);
        *err = "only 8-bit binary PGM (P5) or PPM (P6) is supported";
        return false;
    }
    *out = aq::Image(w, h, magic[1] == '6' ? 3 : 1);
    const bool ok = std::fread(out->data.data(), 1, out->data.size(), f) == out->data.size();
    std::fclose(f);
    if (!ok) *err = "file is truncated";
    return ok;
}

bool write_pnm(const std::string& path, const aq::Image& img) {
    std::FILE* f = std::fopen(path.c_str(), "wb");
    if (!f) return false;
    std::fprintf(f, "P%c\n%d %d\n255\n", img.channels == 3 ? '6' : '5', img.width, img.height);
    const bool ok = std::fwrite(img.data.data(), 1, img.data.size(), f) == img.data.size();
    return std::fclose(f) == 0 && ok;
}

}  // namespace aqtool
