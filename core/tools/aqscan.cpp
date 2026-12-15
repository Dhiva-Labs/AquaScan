// aqscan: command line front end to the AquaScan core.
//
//   aqscan [options] -o out.pdf photo1.ppm [photo2.ppm ...]
//
// Each photo is processed one at a time (detect, flatten, filter, append),
// so memory use stays at about one page whatever the page count.
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

#include "aquascan/detect.h"
#include "aquascan/geometry.h"
#include "aquascan/imgproc.h"
#include "aquascan/pdf.h"
#include "pnm.h"

namespace {

void usage() {
    std::fprintf(stderr,
                 "usage: aqscan [-f original|gray|bw|enhance|lighten] [-p a4|letter|auto] [-t title]\n"
                 "              [-q jpeg_quality 1..100, 0 = lossless]\n"
                 "              [--debug-dir DIR] -o out.pdf input.ppm|pgm ...\n");
}

bool parse_filter(const char* s, aq::Filter* f) {
    const struct { const char* name; aq::Filter f; } table[] = {
        {"original", aq::Filter::Original}, {"gray", aq::Filter::Grayscale}, {"bw", aq::Filter::BlackWhite},
        {"enhance", aq::Filter::Enhance},   {"lighten", aq::Filter::Lighten},
    };
    for (const auto& e : table)
        if (std::strcmp(s, e.name) == 0) { *f = e.f; return true; }
    return false;
}

}  // namespace

int main(int argc, char** argv) {
    aq::Filter filter = aq::Filter::Enhance;
    aq::PageSize page = aq::PageSize::A4();
    std::string out, title, debug_dir;
    int jpeg_quality = 80;
    std::vector<std::string> inputs;
    for (int i = 1; i < argc; ++i) {
        const std::string a = argv[i];
        auto need = [&](const char* what) -> const char* {
            if (i + 1 >= argc) { std::fprintf(stderr, "missing value for %s\n", what); std::exit(2); }
            return argv[++i];
        };
        if (a == "-o") out = need("-o");
        else if (a == "-t") title = need("-t");
        else if (a == "--debug-dir") debug_dir = need("--debug-dir");
        else if (a == "-q") jpeg_quality = std::atoi(need("-q"));
        else if (a == "-f") {
            if (!parse_filter(need("-f"), &filter)) { usage(); return 2; }
        } else if (a == "-p") {
            const std::string p = need("-p");
            if (p == "a4") page = aq::PageSize::A4();
            else if (p == "letter") page = aq::PageSize::Letter();
            else if (p == "auto") page = {};
            else { usage(); return 2; }
        } else if (a == "-h" || a == "--help") { usage(); return 0; }
        else inputs.push_back(a);
    }
    if (out.empty() || inputs.empty()) { usage(); return 2; }

    aq::PdfWriter pdf;
    aq::PdfOptions popt;
    popt.title = title;
    popt.jpeg_quality = jpeg_quality;
    if (!pdf.open(out, popt)) {
        std::fprintf(stderr, "error: %s\n", pdf.error().c_str());
        return 1;
    }
    int index = 0;
    for (const std::string& in : inputs) {
        ++index;
        aq::Image photo;
        std::string err;
        if (!aqtool::read_pnm(in, &photo, &err)) {
            std::fprintf(stderr, "%s: %s\n", in.c_str(), err.c_str());
            return 1;
        }
        const aq::DetectResult det = aq::detect_document(photo);
        aq::Image flat;
        if (det.found) {
            int w, h;
            aq::quad_output_size(det.quad, &w, &h);
            flat = aq::warp_perspective(photo, det.quad, w, h);
            std::fprintf(stderr, "%s: page found (confidence %.2f), %dx%d\n", in.c_str(), det.confidence, w, h);
        } else {
            flat = std::move(photo);
            std::fprintf(stderr, "%s: no outline found, using the full photo\n", in.c_str());
        }
        photo = aq::Image();  // free before filtering
        const aq::Image done = aq::apply_filter(flat, filter);
        flat = aq::Image();
        if (!debug_dir.empty())
            aqtool::write_pnm(debug_dir + "/page" + std::to_string(index) + (done.channels == 3 ? ".ppm" : ".pgm"),
                              done);
        if (!pdf.add_page(done, page)) {
            std::fprintf(stderr, "error: %s\n", pdf.error().c_str());
            return 1;
        }
    }
    if (!pdf.close()) {
        std::fprintf(stderr, "error: %s\n", pdf.error().c_str());
        return 1;
    }
    std::fprintf(stderr, "wrote %s (%d pages)\n", out.c_str(), pdf.page_count());
    return 0;
}
