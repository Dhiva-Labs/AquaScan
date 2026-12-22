// AquaScan core: small baseline JPEG encoder.
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstddef>
#include <cstdint>
#include <functional>

#include "aquascan/image.h"

namespace aq {

// Receives encoded bytes as they are produced. Return false to abort.
using ByteSink = std::function<bool(const uint8_t* data, size_t len)>;

// Encodes a 1-channel (grayscale) or 3-channel (RGB, stored as YCbCr 4:2:0)
// baseline JPEG. quality is 1..100 (IJG scale). Bands of the page are encoded on several cores and streamed through
// `sink` in order, from the calling thread; working memory is a few bands.
// No JFIF/EXIF metadata is written.
bool encode_jpeg(const ImageView& img, int quality, const ByteSink& sink);

}  // namespace aq
