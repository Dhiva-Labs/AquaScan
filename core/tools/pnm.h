// Tiny PGM/PPM (P5/P6) reader and writer so the CLI needs no image library.
#pragma once

#include <string>

#include "aquascan/image.h"

namespace aqtool {
bool read_pnm(const std::string& path, aq::Image* out, std::string* err);
bool write_pnm(const std::string& path, const aq::Image& img);
}  // namespace aqtool
